package com.example.laberampel

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The parity checker over two `strings.xml` files (DEVELOPMENT_PLAN.md §51; playbook §3.7). Pure
 * Kotlin over the XML text, so [StringResourceParityTest] runs it on the real files and on
 * hand-made bad pairs alike -- a checker with a "nothing found" path needs a case it must reject.
 *
 * What counts as a problem: a key, plural or array in one locale and not the other; a plural
 * without the same quantities; an array of another length; a placeholder set that differs
 * (`%1$d` in one language, `%1$s` or nothing in the other -- the crash AK shipped); and copy that
 * is byte-for-byte the same in both languages, unless the key is on the allowlist of words that
 * are the same in German ("Start", "Name", "OK", the app's name).
 */
object StringResourceParity {

    data class Resources(
        val strings: Map<String, String>,
        val plurals: Map<String, Map<String, String>>,
        val arrays: Map<String, List<String>>,
    )

    private val PLACEHOLDER = Regex("""%(\d+\$)?[sdfx%]""")

    fun parse(xml: String): Resources {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        val strings = mutableMapOf<String, String>()
        val plurals = mutableMapOf<String, Map<String, String>>()
        val arrays = mutableMapOf<String, List<String>>()
        val root = doc.documentElement
        for (i in 0 until root.childNodes.length) {
            val el = root.childNodes.item(i) as? Element ?: continue
            when (el.tagName) {
                "string" -> strings[el.getAttribute("name")] = el.textContent
                "plurals" -> plurals[el.getAttribute("name")] = el.children("item").associate { it.getAttribute("quantity") to it.textContent }
                "string-array" -> arrays[el.getAttribute("name")] = el.children("item").map { it.textContent }
            }
        }
        return Resources(strings, plurals, arrays)
    }

    private fun Element.children(tag: String): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == tag }

    /** Every problem between the default locale and a translation, as one sentence each. */
    fun problems(default: Resources, translation: Resources, identicalAllowed: Set<String>): List<String> {
        val out = mutableListOf<String>()
        fun <T> keys(what: String, a: Map<String, T>, b: Map<String, T>) {
            (a.keys - b.keys).sorted().forEach { out += "$what '$it' exists in the default locale only" }
            (b.keys - a.keys).sorted().forEach { out += "$what '$it' exists in the translation only" }
        }
        keys("string", default.strings, translation.strings)
        keys("plurals", default.plurals, translation.plurals)
        keys("string-array", default.arrays, translation.arrays)

        for ((key, en) in default.strings) {
            val de = translation.strings[key] ?: continue
            if (placeholders(en) != placeholders(de)) out += "string '$key' has placeholders ${placeholders(en)} in the default locale but ${placeholders(de)} in the translation"
            if (en == de && key !in identicalAllowed) out += "string '$key' reads the same in both locales: \"$en\""
        }
        for ((key, en) in default.plurals) {
            val de = translation.plurals[key] ?: continue
            if (en.keys != de.keys) out += "plurals '$key' has quantities ${en.keys.sorted()} in the default locale but ${de.keys.sorted()} in the translation"
            for ((quantity, text) in en) {
                val other = de[quantity] ?: continue
                if (placeholders(text) != placeholders(other)) out += "plurals '$key' [$quantity] has placeholders ${placeholders(text)} in the default locale but ${placeholders(other)} in the translation"
                if (text == other) out += "plurals '$key' [$quantity] reads the same in both locales"
            }
        }
        for ((key, en) in default.arrays) {
            val de = translation.arrays[key] ?: continue
            if (en.size != de.size) out += "string-array '$key' has ${en.size} items in the default locale but ${de.size} in the translation"
        }
        return out
    }

    private fun placeholders(text: String): List<String> = PLACEHOLDER.findAll(text).map { it.value }.filter { it != "%%" }.sorted().toList()

    /** The module's resources whether the JVM runs the tests from `app/` (Gradle) or the repo root. */
    fun resDir(): File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
}
