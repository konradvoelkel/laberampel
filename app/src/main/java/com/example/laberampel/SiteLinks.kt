package com.example.laberampel

/**
 * The project's own web addresses (DEVELOPMENT_PLAN.md §43).
 *
 * The app carries no other URLs of its own -- the rest are third-party attribution notices on the
 * licences screen -- and it reaches these the only way an app without the INTERNET permission can:
 * `ACTION_VIEW`, which hands the address to a browser and leaves this process with no network of
 * its own (§31.4).
 *
 * Plain strings, no Android types, so the JVM tier can hold the copy to them: the failure mode
 * here is not a broken link but a sentence in `strings.xml` that still names an address the code
 * no longer opens, in one locale only. [SiteLinksTest] checks both locales against these.
 */
object SiteLinks {

    /** The domain as it is written in the copy of both locales. */
    const val HOST = "laberampel.de"

    /** Where the "Open laberampel.de" button goes: the landing page, which is bilingual. */
    const val WEBSITE = "https://$HOST/"

    /** The browser version, named in the settings copy for people with a laptop or a beamer.
     * Not a button: on the phone it is information about somewhere else to run this. */
    const val BROWSER_APP = "https://$HOST/app/"
}
