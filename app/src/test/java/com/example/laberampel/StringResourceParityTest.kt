package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * English and German in step (DEVELOPMENT_PLAN.md §51): the checker over the real files, then
 * over pairs it must reject, so the "no problems" answer is known to be able to say otherwise.
 * `app/build.gradle.kts` declares `src/main/res` as an input of the test tasks, so an edited string
 * re-runs this (a test that reads source off disk is invisible to Gradle's up-to-date check
 * otherwise -- playbook §3.7).
 */
class StringResourceParityTest {

    private val res = StringResourceParity.resDir()

    @Test
    fun englishAndGermanHaveTheSameKeysPlaceholdersAndQuantities() {
        val en = StringResourceParity.parse(File(res, "values/strings.xml").readText())
        val de = StringResourceParity.parse(File(res, "values-de/strings.xml").readText())

        val problems = StringResourceParity.problems(en, de, IDENTICAL_IN_BOTH_LANGUAGES)

        assertEquals("strings.xml and values-de/strings.xml disagree:\n" + problems.joinToString("\n"), emptyList<String>(), problems)
        assertTrue("the default locale should carry the app's strings", en.strings.size > 100)
    }

    /** The default locale is the English one; a `values-en` folder would shadow it (AK's lesson). */
    @Test
    fun thereIsNoValuesEnFolderAndNoOtherTranslation() {
        val locales = res.listFiles { f -> f.isDirectory && f.name.startsWith("values-") && File(f, "strings.xml").exists() }!!.map { it.name }
        assertFalse(locales.contains("values-en"))
        assertEquals(listOf("values-de"), locales)
    }

    @Test
    fun theCheckerRejectsAMissingKeyADifferentPlaceholderAnIdenticalCopyAndAMissingQuantity() {
        val en = StringResourceParity.parse(
            """<resources>
                <string name="a">Hello %1${'$'}s</string>
                <string name="b">%1${'$'}d people</string>
                <string name="c">Same words</string>
                <string name="only_en">Lonely</string>
                <plurals name="p"><item quantity="one">%1${'$'}d turn</item><item quantity="other">%1${'$'}d turns</item></plurals>
                <string-array name="arr"><item>x</item><item>y</item></string-array>
            </resources>""",
        )
        val de = StringResourceParity.parse(
            """<resources>
                <string name="a">Hallo %1${'$'}d</string>
                <string name="b">Leute</string>
                <string name="c">Same words</string>
                <string name="only_de">Einsam</string>
                <plurals name="p"><item quantity="other">%1${'$'}d Beiträge</item></plurals>
                <string-array name="arr"><item>x</item></string-array>
            </resources>""",
        )

        val problems = StringResourceParity.problems(en, de, identicalAllowed = emptySet())

        assertTrue(problems.any { "'only_en'" in it && "default locale only" in it })
        assertTrue(problems.any { "'only_de'" in it && "translation only" in it })
        assertTrue(problems.any { "'a'" in it && "placeholders" in it })
        assertTrue(problems.any { "'b'" in it && "placeholders" in it })
        assertTrue(problems.any { "'c'" in it && "reads the same" in it })
        assertTrue(problems.any { "'p'" in it && "quantities" in it })
        assertTrue(problems.any { "'arr'" in it && "items" in it })
        assertEquals(7, problems.size)
    }

    @Test
    fun theAllowlistSilencesOnlyTheNamedIdenticalStrings() {
        val en = StringResourceParity.parse("""<resources><string name="ok">OK</string><string name="x">Same</string></resources>""")
        val de = StringResourceParity.parse("""<resources><string name="ok">OK</string><string name="x">Same</string></resources>""")
        assertEquals(listOf("string 'x' reads the same in both locales: \"Same\""), StringResourceParity.problems(en, de, setOf("ok")))
    }

    private companion object {
        /** Words that are the same word in German: the app's name, "Start", "Name", "OK". */
        val IDENTICAL_IN_BOTH_LANGUAGES = setOf("app_name", "record", "ok", "speaker_rename_hint", "enrolment_name_hint")
    }
}
