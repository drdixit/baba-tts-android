package com.babatts.overlay

import com.babatts.overlay.ui.Credits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CreditsTest {

    private val json = File("src/main/res/raw/credits.json").readText()
    private val credits = Credits.parse(json)

    @Test
    fun parsesAllEntries() {
        assertEquals(26, credits.size)
    }

    @Test
    fun everyEntryHasKnownLicence() {
        for (credit in credits) {
            assertNotNull("${credit.name}: unknown licence ${credit.licence}", Credits.licence(credit.licence))
        }
    }

    @Test
    fun everyLicenceHasTextXorUrl() {
        for (licence in Credits.LICENCES) {
            assertTrue(licence.key, (licence.textRes != null) != (licence.termsUrl != null))
            if (licence.textRes != null) {
                val file = File("src/main/res/raw/licence_${licence.key}.txt")
                assertTrue("${file.path} missing", file.isFile)
                assertTrue("${file.path} blank", file.readText().isNotBlank())
            }
        }
    }

    @Test
    fun noBlankFields() {
        for (credit in credits) {
            assertTrue(credit.name.isNotBlank())
            assertTrue(credit.name, credit.copyright.isNotBlank())
            assertTrue(credit.name, credit.url.startsWith("https://"))
        }
    }

    @Test
    fun modulePatternsAreValid() {
        val pattern = Regex("""^[A-Za-z0-9_.-]+(\.\*)?:([A-Za-z0-9_.-]+|\*)$""")
        for (module in credits.flatMap { it.modules }) {
            assertTrue(module, pattern.matches(module))
        }
    }

    @Test
    fun fontsCreditedFromMetadata() {
        val expected = mapOf(
            "DM Sans" to "Copyright 2014 The DM Sans Project Authors (https://github.com/googlefonts/dm-fonts)",
            "Inter" to "Copyright 2016 The Inter Project Authors (https://github.com/rsms/inter)",
            "JetBrains Mono" to "Copyright 2020 The JetBrains Mono Project Authors (https://github.com/JetBrains/JetBrainsMono)",
            "Nunito" to "Copyright 2014 The Nunito Project Authors (https://github.com/googlefonts/nunito)",
            "Plus Jakarta Sans" to "Copyright 2020 The Plus Jakarta Sans Project Authors (https://github.com/tokotype/PlusJakartaSans)",
            "Space Grotesk" to "Copyright 2020 The Space Grotesk Project Authors (https://github.com/floriankarsten/space-grotesk)"
        )
        for ((name, copyright) in expected) {
            val credit = credits.single { it.name == name }
            assertEquals(name, copyright, credit.copyright)
            assertEquals(name, "ofl_1_1", credit.licence)
        }
    }

    @Test
    fun testOnlyDepsAbsent() {
        for (module in credits.flatMap { it.modules }) {
            assertFalse(module, module.startsWith("junit:"))
            assertFalse(module, module.startsWith("com.squareup.okhttp3:mockwebserver"))
            assertFalse(module, module.startsWith("org.json:"))
        }
    }

    @Test
    fun groupedFollowsCatalogueOrder() {
        val grouped = Credits.grouped(credits)
        val used = credits.map { it.licence }.toSet()
        assertEquals(Credits.LICENCES.map { it.key }.filter { it in used }, grouped.map { it.first.key })
        for ((_, group) in grouped) {
            assertEquals(group.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER), group.map { it.name })
        }
    }

    @Test
    fun nightThemeDefinesDialogColours() {
        val night = File("src/main/res/values-night/colors.xml").readText()
        assertTrue(night.contains("name=\"baba_text_primary\""))
        assertTrue(night.contains("name=\"baba_text_muted\""))
        assertFalse("old combined MIT file should be gone", File("src/main/res/raw/mit_licenses.txt").exists())
    }

    @Test(expected = IllegalArgumentException::class)
    fun parseRejectsUnknownShape() {
        Credits.parse("""{"credits":[{"name":"x"}]}""")
    }
}
