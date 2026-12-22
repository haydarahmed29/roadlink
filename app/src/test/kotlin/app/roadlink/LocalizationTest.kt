package app.roadlink

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** The automated part of docs/LOCALIZATION.md. */
class LocalizationTest {
    private fun load(folder: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings.xml")).documentElement
        val out = LinkedHashMap<String, String>()
        for (i in 0 until root.childNodes.length) {
            val e = root.childNodes.item(i) as? Element ?: continue
            if (e.getAttribute("translatable") == "false") continue
            out[e.getAttribute("name")] = e.textContent.trim()
        }
        return out
    }

    private val english = load("values")
    private val indonesian = load("values-in")

    @Test fun `both languages have exactly the same keys`() = assertEquals(english.keys, indonesian.keys)

    @Test fun `no text is empty`() {
        assertEquals(emptyList<String>(), (english.entries + indonesian.entries).filter { it.value.isBlank() }.map { it.key })
    }

    @Test fun `placeholders match`() {
        val pattern = Regex("%(\\d+\\$)?[sd]")
        // Plurals are checked by lint; their languages have a different number of forms.
        for ((key, text) in english) if (key != "people_connected") {
            assertEquals(key, pattern.findAll(text).map { it.value }.sorted().toList(), pattern.findAll(indonesian.getValue(key)).map { it.value }.sorted().toList())
        }
    }

    /** Short technical terms and names are legitimately identical; whole sentences never are. */
    @Test fun `sentences are translated`() {
        val same = english.filter { (k, v) -> v == indonesian[k] && v.count { it == ' ' } >= 3 }
        assertEquals(emptyMap<String, String>(), same)
    }

    @Test fun `every text is used and none is hardcoded`() {
        val sources = File("src/main").walk().filter { it.extension == "kt" || (it.extension == "xml" && it.name != "strings.xml") }.toList()
        val all = sources.joinToString("\n") { it.readText() }
        val unused = english.keys.filter { !Regex("(R\\.(string|plurals)\\.|@string/)$it\\b").containsMatchIn(all) }
        assertEquals("unused", emptyList<String>(), unused)

        val literal = Regex("(Text|SectionTitle|ActionRow|SwitchRow|PrimaryButton|SecondaryButton|EmptyNote|ValueRow)\\(\\s*\"[^\"$]*[A-Za-z]{2}|contentDescription = \"")
        val hardcoded = sources.filter { it.extension == "kt" }.flatMap { f -> literal.findAll(f.readText()).map { "${f.name}: ${it.value}" } }
        assertTrue(hardcoded.toString(), hardcoded.isEmpty())
    }
}
