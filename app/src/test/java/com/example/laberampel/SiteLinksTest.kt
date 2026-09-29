package com.example.laberampel

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The link and the sentence around it cannot drift apart (DEVELOPMENT_PLAN.md §43).
 *
 * [SiteLinks] is what the button opens; `strings.xml` is what the app tells people it will open,
 * in two locales, and a missing German key falls back to English silently. So the interesting
 * failure is not a broken URL -- it is copy in one locale that still names an address the code no
 * longer opens, which nobody notices because nothing crashes. Reads the resource files as text
 * rather than through the resource system, so it stays on the JVM tier and runs in CI.
 */
class SiteLinksTest {

    private fun strings(qualifier: String): String {
        val relative = "src/main/res/values$qualifier/strings.xml"
        // Gradle runs unit tests with the module directory as the working directory; the fallback
        // keeps the test runnable from the repo root.
        val file = File(relative).takeIf { it.isFile } ?: File("app/$relative")
        assertTrue("cannot find $relative from ${File(".").absolutePath}", file.isFile)
        return file.readText()
    }

    private fun string(qualifier: String, name: String): String =
        Regex("""<string name="$name">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .find(strings(qualifier))
            ?.groupValues
            ?.get(1)
            ?: throw AssertionError("$name missing from values$qualifier/strings.xml")

    @Test
    fun theAddressesAreHttpsAndOnTheProjectsOwnHost() {
        assertEquals("laberampel.de", SiteLinks.HOST)
        listOf(SiteLinks.WEBSITE, SiteLinks.BROWSER_APP).forEach { url ->
            assertTrue("$url must be https", url.startsWith("https://"))
            assertTrue("$url must be on ${SiteLinks.HOST}", url.startsWith("https://${SiteLinks.HOST}/"))
        }
        assertEquals("https://laberampel.de/app/", SiteLinks.BROWSER_APP)
    }

    /** Both locales name the site, and both name the browser version -- which is the half of the
     * copy that gives someone with a laptop or a beamer a reason to look (§43). */
    @Test
    fun bothLocalesNameTheSiteAndTheBrowserVersion() {
        val browserAppPath = SiteLinks.BROWSER_APP.removePrefix("https://").trimEnd('/')
        for (qualifier in listOf("", "-de")) {
            val hint = string(qualifier, "settings_website_hint")
            assertTrue("values$qualifier: the settings copy must name ${SiteLinks.HOST}", SiteLinks.HOST in hint)
            assertTrue("values$qualifier: the settings copy must name $browserAppPath", browserAppPath in hint)

            val forTheRoom = string(qualifier, "for_the_room_website")
            assertTrue("values$qualifier: the room notice must name ${SiteLinks.HOST}", SiteLinks.HOST in forTheRoom)
        }
    }

    /** The button's label and its content description both belong to the same locale as the copy;
     * a German build showing an English "Open laberampel.de" is the silent-fallback failure. */
    @Test
    fun theButtonsOwnStringsExistInBothLocales() {
        for (qualifier in listOf("", "-de")) {
            listOf("settings_website_label", "settings_open_website", "settings_open_website_description", "website_no_browser")
                .forEach { assertTrue(string(qualifier, it).isNotBlank()) }
        }
        assertTrue(
            "the German label must not be the English one word for word",
            string("-de", "settings_open_website") != string("", "settings_open_website"),
        )
    }
}
