import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.FramesComputationMode
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
}

/**
 * Release signing key. It lives in keys/, which git ignores and must never be pushed;
 * set BABA_TTS_KEYSTORE_PROPERTIES to use another file. Without it, release builds come out
 * unsigned. A relative storeFile is read from the same folder as the properties file.
 */
val releaseSigningFile = System.getenv("BABA_TTS_KEYSTORE_PROPERTIES")?.let { File(it) }
    ?: rootProject.file("keys/keystore.properties")
val releaseSigning = Properties()
releaseSigningFile.takeIf { it.isFile }?.inputStream()?.use { releaseSigning.load(it) }

android {
    namespace = "com.babatts.overlay"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.babatts.overlay"
        minSdk = 26
        targetSdk = 36
        versionCode = 13
        versionName = "0.0.13-beta"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    signingConfigs {
        if (releaseSigning.isNotEmpty()) {
            create("release") {
                storeFile = File(releaseSigning.getProperty("storeFile")).let {
                    if (it.isAbsolute) it else File(releaseSigningFile.absoluteFile.parentFile, it.path)
                }
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    buildFeatures {
        viewBinding = true
    }
    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")
    implementation("com.google.android.play:app-update-ktx:2.1.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

/**
 * RootEncoder logs every RTMP command, and the publish command holds the YouTube stream key.
 * Removes its verbose, debug and info logging from debug and release builds.
 */
abstract class StripRootEncoderLogs : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className.startsWith("com.pedro.")

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        Strip(instrumentationContext.apiVersion.get(), nextClassVisitor)

    class Strip(private val asmApi: Int, next: ClassVisitor) : ClassVisitor(asmApi, next) {
        override fun visitMethod(
            access: Int, name: String?, descriptor: String?, signature: String?, exceptions: Array<out String>?
        ): MethodVisitor = StripMethod(asmApi, super.visitMethod(access, name, descriptor, signature, exceptions))
    }

    class StripMethod(asmApi: Int, next: MethodVisitor) : MethodVisitor(asmApi, next) {
        override fun visitMethodInsn(
            opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean
        ) {
            if (owner == "android/util/Log" && name in setOf("v", "d", "i")) {
                when (descriptor) {
                    "(Ljava/lang/String;Ljava/lang/String;)I" -> visitInsn(Opcodes.POP2)
                    "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I" -> {
                        visitInsn(Opcodes.POP2)
                        visitInsn(Opcodes.POP)
                    }
                    else -> return super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                }
                visitInsn(Opcodes.ICONST_0)
                return
            }
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.instrumentation.transformClassesWith(
            StripRootEncoderLogs::class.java, InstrumentationScope.ALL
        ) {}
        variant.instrumentation.setAsmFramesComputationMode(FramesComputationMode.COPY_FRAMES)
    }
}

/**
 * Fails when res/raw/credits.json and the release dependencies drift apart: every module in
 * releaseRuntimeClasspath must be credited, and every credited module pattern must still match one.
 * Patterns: "group:artifact", "group:*", or "prefix.*:*" (any group starting with "prefix.").
 */
val verifyCredits by tasks.registering {
    group = "verification"
    description = "Checks that res/raw/credits.json covers exactly the release runtime dependencies."
    val creditsFile = file("src/main/res/raw/credits.json")
    inputs.file(creditsFile)
    doLast {
        val modules = configurations.getByName("releaseRuntimeClasspath").incoming.resolutionResult.allComponents
            .mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
            .map { "${it.group}:${it.module}" }
            .toSortedSet()
        @Suppress("UNCHECKED_CAST")
        val credits = (groovy.json.JsonSlurper().parse(creditsFile) as Map<String, Any?>)["credits"] as List<Map<String, Any?>>
        val patterns = credits.flatMap { (it["modules"] as? List<*>).orEmpty().filterIsInstance<String>() }
        fun matches(pattern: String, module: String): Boolean {
            val (pg, pa) = pattern.split(":", limit = 2)
            val (mg, ma) = module.split(":", limit = 2)
            val groupOk = if (pg.endsWith(".*")) mg.startsWith(pg.dropLast(1)) else mg == pg
            return groupOk && (pa == "*" || pa == ma)
        }
        val uncredited = modules.filter { m -> patterns.none { matches(it, m) } }
        val stale = patterns.filter { p -> modules.none { matches(p, it) } }
        if (uncredited.isNotEmpty() || stale.isNotEmpty()) {
            val message = buildString {
                if (uncredited.isNotEmpty()) appendLine("Not credited in res/raw/credits.json:\n  " + uncredited.joinToString("\n  "))
                if (stale.isNotEmpty()) appendLine("Credited but not in the release build:\n  " + stale.joinToString("\n  "))
            }
            throw GradleException(message)
        }
    }
}

tasks.named("check") { dependsOn(verifyCredits) }
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyCredits) }
