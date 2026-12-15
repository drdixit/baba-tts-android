# Open-source Licences & Terms Accuracy Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Credit every third-party component in the release APK accurately, show it in a per-library licences screen, fail the build when the credits drift from the real dependencies, and confirm the in-app Terms & privacy summary is true.

**Architecture:** A hand-checked `res/raw/credits.json` plus a small pure-Kotlin catalogue (`Credits.kt`) that maps licence keys to bundled texts or terms URLs. A new `LicencesDialog.kt` renders it. A Gradle task in `app/build.gradle.kts` compares `credits.json` against `releaseRuntimeClasspath`.

**Tech Stack:** Kotlin, Android views + `MaterialAlertDialogBuilder`, `org.json` (Android at runtime, `org.json:json` in unit tests), Gradle Kotlin DSL with `groovy.json.JsonSlurper`.

**Spec:** `docs/superpowers/specs/2026-12-15-licences-credits-design.md`

## Global Constraints

- No new runtime dependency.
- Only components in `releaseRuntimeClasspath` or bundled in `app/src/main` (RNNoise, fonts, icons) are listed; test-only deps (JUnit, MockWebServer, org.json) never appear.
- Every copyright line is copied from the component's own LICENSE/NOTICE/POM/font metadata — never invented. If none can be found, use "<Project> authors" and say so in the commit message.
- Full text bundled for: Apache 2.0, RNNoise BSD-3, SLF4J MIT, Bouncy Castle Licence, SIL OFL 1.1. Google SDK terms are linked, not bundled.
- No website edits, no version bump, no release.
- Never touch `keys/`, `*.jks`, `*.keystore`, `keystore.properties`, `local.properties`.
- Verification per AGENTS.md: `./gradlew test`, `./gradlew lint`, `./gradlew assembleRelease`.

## Review Focus

1. Release build shrinking (`isShrinkResources = true`, R8) drops or renames a raw resource that is only reached at runtime → Task 5 checks the APK's resource table for every `raw/licence_*` and `raw/credits`.
2. Dark theme: list/detail text must use `baba_text_primary` / `baba_text_muted` (both have `values-night` overrides) — never hard-coded colours → Task 3 test asserts both colours exist in `values-night/colors.xml`.
3. A dependency bump adds or removes a module → `verifyCredits` must fail naming the exact `group:artifact` → Task 2 manual red/green check.
4. A licence entry whose terms are a URL and the device has no browser → reuse `MainActivity.openExternalUrl` (toasts `yt_error_no_browser`) → Task 3 wiring.
5. An Apache 2.0 library that ships a `NOTICE` file → its notice text must travel with it (Apache §4(d)) → Task 1 scan step fills `notice`, Task 1 test asserts the field type, Task 3 shows it in the detail view.

---

### Task 1: Credits data, licence texts and catalogue

**Files:**
- Create: `app/src/main/java/com/babatts/overlay/ui/Credits.kt`
- Create: `app/src/main/res/raw/credits.json`
- Create: `app/src/main/res/raw/licence_mit_slf4j.txt`, `licence_bouncy_castle.txt`, `licence_ofl_1_1.txt`
- Rename (git mv): `res/raw/apache_license.txt` → `licence_apache_2_0.txt`; `res/raw/rnnoise_license.txt` → `licence_bsd_3_clause_rnnoise.txt`
- Delete: `res/raw/mit_licenses.txt` (in Task 3, once nothing references it)
- Test: `app/src/test/java/com/babatts/overlay/CreditsTest.kt`

**Interfaces:**
- Produces:
  - `data class Credit(val name: String, val copyright: String, val licence: String, val url: String, val modules: List<String>, val notice: String)`
  - `data class Licence(val key: String, val title: String, @RawRes val textRes: Int?, val termsUrl: String?)`
  - `object Credits { val LICENCES: List<Licence>; fun licence(key: String): Licence?; fun parse(json: String): List<Credit>; fun grouped(credits: List<Credit>): List<Pair<Licence, List<Credit>>> }`
  - `credits.json` shape: `{"credits":[{"name","copyright","licence","url","modules":[...],"notice"?}]}`. `notice` optional, defaults to `""`.
  - Module pattern grammar (used by Task 2): `group:artifact`, `group:*`, or `prefix.*:*` (any group starting with `prefix.`).

`LICENCES` order and values (this is also display order):

| key | title | textRes | termsUrl |
|---|---|---|---|
| `apache_2_0` | Apache License 2.0 | `R.raw.licence_apache_2_0` | — |
| `bsd_3_clause_rnnoise` | BSD 3-Clause License | `R.raw.licence_bsd_3_clause_rnnoise` | — |
| `mit_slf4j` | MIT License | `R.raw.licence_mit_slf4j` | — |
| `bouncy_castle` | Bouncy Castle Licence | `R.raw.licence_bouncy_castle` | — |
| `ofl_1_1` | SIL Open Font License 1.1 | `R.raw.licence_ofl_1_1` | — |
| `play_core_sdk_terms` | Play Core Software Development Kit Terms of Service | — | `https://developer.android.com/guide/playcore/license` |
| `android_sdk_license` | Android Software Development Kit License | — | `https://developer.android.com/studio/terms` |

Entries in `credits.json` (name → licence → modules). Copyright for the fonts is fixed below (read from the font files' name table, ID 0); all others are sourced in Step 3.

| name | licence | modules |
|---|---|---|
| AndroidX | apache_2_0 | `androidx.*:*` |
| Material Components for Android | apache_2_0 | `com.google.android.material:*` |
| Material Icons | apache_2_0 | — |
| Kotlin Standard Library | apache_2_0 | `org.jetbrains.kotlin:*` |
| kotlinx.coroutines | apache_2_0 | `org.jetbrains.kotlinx:kotlinx-coroutines-android`, `-bom`, `-core`, `-core-jvm` |
| kotlinx-io | apache_2_0 | `org.jetbrains.kotlinx:kotlinx-io-core`, `-core-jvm`, `-bytestring`, `-bytestring-jvm` |
| kotlinx.serialization | apache_2_0 | `org.jetbrains.kotlinx:kotlinx-serialization-core`, `-core-jvm`, `-bom` |
| JetBrains Java Annotations | apache_2_0 | `org.jetbrains:annotations` |
| Ktor | apache_2_0 | `io.ktor:*` |
| OkHttp | apache_2_0 | `com.squareup.okhttp3:*` |
| Okio | apache_2_0 | `com.squareup.okio:*` |
| RootEncoder | apache_2_0 | `com.github.pedroSG94.RootEncoder:*` |
| Error Prone Annotations | apache_2_0 | `com.google.errorprone:*` |
| Guava ListenableFuture | apache_2_0 | `com.google.guava:listenablefuture` |
| RNNoise | bsd_3_clause_rnnoise | — (copyright = the five lines of `app/src/main/cpp/rnnoise/COPYING`) |
| SLF4J API | mit_slf4j | `org.slf4j:*` |
| Bouncy Castle | bouncy_castle | `org.bouncycastle:*` |
| DM Sans | ofl_1_1 | — · `Copyright 2014 The DM Sans Project Authors (https://github.com/googlefonts/dm-fonts)` |
| Inter | ofl_1_1 | — · `Copyright 2016 The Inter Project Authors (https://github.com/rsms/inter)` |
| JetBrains Mono | ofl_1_1 | — · `Copyright 2020 The JetBrains Mono Project Authors (https://github.com/JetBrains/JetBrainsMono)` |
| Nunito | ofl_1_1 | — · `Copyright 2014 The Nunito Project Authors (https://github.com/googlefonts/nunito)` |
| Plus Jakarta Sans | ofl_1_1 | — · `Copyright 2020 The Plus Jakarta Sans Project Authors (https://github.com/tokotype/PlusJakartaSans)` |
| Space Grotesk | ofl_1_1 | — · `Copyright 2020 The Space Grotesk Project Authors (https://github.com/floriankarsten/space-grotesk)` |
| Google Play In-App Updates | play_core_sdk_terms | `com.google.android.play:*` |
| Google Play services (Basement, Tasks) | android_sdk_license | `com.google.android.gms:*` |

- [ ] **Step 1: Write the failing test** `CreditsTest` reading `File("src/main/res/raw/credits.json").readText()`:
  - `parsesAllEntries`: `Credits.parse(json).size == 25`.
  - `everyEntryHasKnownLicence`: every `credit.licence` resolves via `Credits.licence(...)`.
  - `everyLicenceHasTextXorUrl`: for each of `LICENCES`, exactly one of `textRes`/`termsUrl` is non-null; for `textRes`, `File("src/main/res/raw/licence_${key}.txt")` exists and is non-blank.
  - `noBlankFields`: `name`, `copyright` non-blank; `url` starts with `https://`.
  - `modulePatternsAreValid`: each module matches `^[A-Za-z0-9_.-]+(\.\*)?:([A-Za-z0-9_.-]+|\*)$`.
  - `fontsCreditedFromMetadata`: the six font entries' `copyright` equal the strings in the table above.
  - `testOnlyDepsAbsent`: no module starts with `junit:`, `com.squareup.okhttp3:mockwebserver`, `org.json:`.
  - `groupedFollowsCatalogueOrder`: `Credits.grouped(parsed).map { it.first.key }` equals `LICENCES.map { it.key }` filtered to keys in use; names inside each group sorted case-insensitively.
  - `parseRejectsUnknownShape`: `Credits.parse("""{"credits":[{"name":"x"}]}""")` throws `IllegalArgumentException`.

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests com.babatts.overlay.CreditsTest` — Expected: FAIL (unresolved `Credits`).

- [ ] **Step 3: Source the facts.** For each non-font entry, take the copyright line from, in order: the artifact's `META-INF/LICENSE*`/`NOTICE*` in the Gradle cache (`~/.gradle/caches/modules-2/files-2.1`), the POM `<developers>`/`<organization>`, then the project's LICENSE on GitHub at the matching version. Scan every release jar/aar for `META-INF/NOTICE*` (`unzip -l`); copy any notice text verbatim into that entry's `notice`. `licence_mit_slf4j.txt` = `META-INF/LICENSE.txt` from `slf4j-api-2.0.18.jar`. `licence_bouncy_castle.txt` = text at `https://www.bouncycastle.org/licence.html` (cross-check with `org/bouncycastle/LICENSE` in `bcprov-jdk15to18-1.84.jar`). `licence_ofl_1_1.txt` = SIL OFL 1.1 text from `https://openfontlicense.org` without a copyright header (copyrights live in the entries).

- [ ] **Step 4: Implement** `Credits.kt` and write `credits.json`. `parse` uses `org.json.JSONObject`; missing `name`/`copyright`/`licence`/`url` throws `IllegalArgumentException`; `modules` missing → empty list.

- [ ] **Step 5: Run** the Step 2 command — Expected: PASS.

- [ ] **Step 6: Commit** `feat(licences): hand-checked credits catalogue and licence texts` (list in the body every copyright line whose source wasn't the artifact itself).

### Task 2: `verifyCredits` build guard

**Files:**
- Modify: `app/build.gradle.kts` (append after `androidComponents { … }`)

**Interfaces:**
- Consumes: `credits.json` shape and module pattern grammar from Task 1.
- Produces: Gradle task `:app:verifyCredits`; `check` and `preReleaseBuild` depend on it.

- [ ] **Step 1: Implement** `val verifyCredits by tasks.registering` that: collects `group:artifact` for every `ModuleComponentIdentifier` in `configurations.getByName("releaseRuntimeClasspath").incoming.resolutionResult.allComponents` (resolve in `doLast`); parses `credits.json` with `groovy.json.JsonSlurper`; fails with `GradleException` listing (a) modules no pattern covers, under `Not credited in res/raw/credits.json:`, and (b) patterns that match no module, under `Credited but not in the release build:`. Declare `credits.json` as a task input. Wire `tasks.named("check") { dependsOn(verifyCredits) }` and `tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyCredits) }`.

- [ ] **Step 2: Run** `./gradlew :app:verifyCredits` — Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 3: Red check.** Temporarily delete the `Ktor` entry; run `./gradlew :app:verifyCredits` — Expected: FAIL listing `io.ktor:ktor-http` … under `Not credited`. Temporarily add module `com.example:gone`; Expected: FAIL listing it under `Credited but not in the release build`. Restore the file (`git diff` shows no change to `credits.json`).

- [ ] **Step 4: Commit** `build: fail release builds when credits.json misses a dependency`.

### Task 3: Licences screen

**Files:**
- Create: `app/src/main/java/com/babatts/overlay/ui/LicencesDialog.kt`
- Modify: `app/src/main/java/com/babatts/overlay/ui/MainActivity.kt:4150-4168` (`showLicences`)
- Modify: `app/src/main/res/values/strings.xml:168-170`
- Delete: `app/src/main/res/raw/mit_licenses.txt`
- Test: `app/src/test/java/com/babatts/overlay/CreditsTest.kt` (add one test)

**Interfaces:**
- Consumes: `Credits.parse`, `Credits.grouped`, `Licence`, `Credit` (Task 1); `MainActivity.openExternalUrl(url: String)` (existing, private → keep private, pass as lambda).
- Produces: `object LicencesDialog { fun show(context: Context, onOpenUrl: (String) -> Unit, onShown: (AlertDialog) -> Unit) }`

- [ ] **Step 1: Write the failing test** `nightThemeDefinesDialogColours`: `File("src/main/res/values-night/colors.xml").readText()` contains `name="baba_text_primary"` and `name="baba_text_muted"`; and `File("src/main/res/raw/mit_licenses.txt").exists() == false`.

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests com.babatts.overlay.CreditsTest` — Expected: FAIL (`mit_licenses.txt` still exists).

- [ ] **Step 3: Implement `LicencesDialog.show`.** List dialog (title `R.string.licences_title`) in a `ScrollView`: one intro line (`R.string.licences_intro` = "Baba TTS is built with these open-source and third-party components. Tap one to read its licence."), then per group a header (licence title, `font_baba_display`, `baba_text_primary`) and per credit a 48dp-min tappable row: name (`baba_text_primary`, 14sp) over copyright (`baba_text_muted`, 12sp). Tapping a credit: if its licence has `termsUrl` → detail dialog with name, copyright, licence title, and a positive button `R.string.licences_view_terms` ("View terms") calling `onOpenUrl(termsUrl)`; else detail dialog message = copyright + `notice` (if non-blank) + project URL + full text from `textRes`. Every dialog passes through `onShown`. Read `R.raw.credits` once per `show`.

- [ ] **Step 4: Wire it.** `showLicences()` keeps its `isFinishing || isDestroyed` guard and `openDialog?.dismiss()`, then calls `LicencesDialog.show(this, ::openExternalUrl) { openDialog = it }`. Remove strings `licences_rnnoise_intro`, `licences_mit_intro`, `licences_apache_intro`; add `licences_intro`, `licences_view_terms`. `git rm` `mit_licenses.txt`.

- [ ] **Step 5: Run** the Step 2 command, then `./gradlew lint` — Expected: PASS, no new lint warnings in touched files.

- [ ] **Step 6: Commit** `feat(licences): per-library licences screen`.

### Task 4: Terms & privacy accuracy pass

**Files:**
- Modify (only if a claim is wrong): `app/src/main/res/values/strings.xml:162` (`terms_privacy_body`)

- [ ] **Step 1: Verify each claim against code** and note `file:line` evidence:
  1. YouTube API Services used to connect the account, manage live broadcasts, read live chat (`YouTubeLiveApi.kt`, `YouTubeChatPoller.kt`).
  2. OAuth refresh token and stream key encrypted with Android Keystore (`StreamKeyStore`, `YouTubeAuthHelper.kt`).
  3. Temporary speech audio deleted after playback; with an Azure key, author names and message text go to Azure Speech (`tts/`).
  4. Revocation via *Clear YouTube login* (`MainActivity.clearYouTubeLogin`) and Google Account permissions.
  5. Every link in `showTermsAndPrivacy` resolves to the stated page (`https://babatts.pages.dev/privacy`, `/terms` exist in `baba-tts-website/`).
- [ ] **Step 2: Fix** any claim the code contradicts, smallest wording change. If all hold, change nothing.
- [ ] **Step 3: Commit** only if Step 2 changed something: `fix(terms): correct in-app privacy summary` with the evidence in the body.

### Task 5: Release verification

- [ ] **Step 1: Run** `./gradlew test lint assembleRelease` — Expected: `BUILD SUCCESSFUL` (`verifyCredits` runs before release).
- [ ] **Step 2: Check shrinking kept the texts.** `"$LOCALAPPDATA/Android/Sdk/build-tools/37.0.0/aapt2" dump resources app/build/outputs/apk/release/*.apk | grep -E 'raw/(credits|licence_)'` — Expected: `credits` and all five `licence_*` entries.
- [ ] **Step 3: Check nothing native or bundled is uncredited.** `unzip -l` the release APK: `lib/*/` contains only `libbabanoise.so` (RNNoise, credited) plus any `.so` that a credited library ships; `res/font` assets are the six credited families. Any other third-party file → add a credit and rerun Step 1.
- [ ] **Step 4: Commit** the spec and plan docs if not yet committed: `docs: licences credits design and plan`.
