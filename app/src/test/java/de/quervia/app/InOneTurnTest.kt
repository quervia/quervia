package de.quervia.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device tests read the screen only through InOneTurn.kt. A test that takes the library's way passes too, and fails only now
 * and then, when the main thread changes the screen at that moment.
 */
class InOneTurnTest {
    private val library = "androidx.compose.ui.test."

    // Unit tests run in the module directory.
    private val sources = File("src/androidTest").walkTopDown().filter { it.extension == "kt" && it.name != "InOneTurn.kt" }.toList()
    private val replaced = functionsIn(File("src/androidTest/shared/de/quervia/app/InOneTurn.kt").readText())
    private val declared = replaced + sources.flatMap { functionsIn(it.readText()) }

    private fun functionsIn(source: String) = Regex(
        """^\s*(?:\w+ )*fun (?:<.+?> )?(?:[\w.]+\.)?(\w+)\(""",
        RegexOption.MULTILINE
    ).findAll(source).map { it.groupValues[1] }.toSet()

    private val literal = Regex(""""(?:\\.|[^"\\])*"""")
    private val libraryImport = Regex("""^import \Q$library\E(\w+)""")
    private val member = Regex("""\b(fetchSemanticsNode|assertExists|printToString|printToLog)\(""")
    private val property = Regex("""(?<!\w)(config|children)\b(?!\()""")
    private val call = Regex("""\b(\w+)\s*[({]""")

    /** The library's functions that read a node on the test's thread, by how their names begin; JUnit's do not begin so. */
    private val reading = Regex(
        "perform(Click|Custom|FirstLink|Gesture|Ime|Indirect|Key|Mouse|MultiModal|Rotary|Scroll|Semantics|Text|Touch|Trackpad).*|" +
            "assert(All|Any|ContentDescription|Has|Height|Is|LeftPosition|PositionInRoot|RangeInfo|Text|TopPosition|Touch|Value|Width).*|" +
            "is(Not)?Displayed|requestFocus|get(.*BoundsInRoot|AlignmentLinePosition|FirstLinkBounds)"
    )

    /**
     * What in [line] reads a node on the test's thread; null when nothing does. It goes by names, line by line, so it misses what
     * is written unusually (a reference `::performImeAction`, a name on the line before its bracket) and takes every `config` or
     * `children` for the node's.
     */
    private fun pastInOneTurn(line: String): String? {
        // A text with a template stays, since that may read a node.
        val code = literal.replace(line) { if ("\${" in it.value) it.value else "" }.substringBefore("//").trim()
        fun first(pattern: Regex) = pattern.find(code)?.groupValues?.get(1)
        return when {
            code.startsWith("*") || code.startsWith("/*") -> null
            code.startsWith("import ") -> first(libraryImport)?.takeIf { it in replaced || reading.matches(it) }
            else -> first(member)
                ?: first(property)?.takeUnless { "ViewGroup" in code }
                ?: call.findAll(code).map { it.groupValues[1] }.firstOrNull { reading.matches(it) && it !in declared }
        }
    }

    @Test fun deviceTestsReadTheScreenInOneTurnOfTheMainThread() {
        val found = sources.flatMap { file ->
            file.readLines().mapIndexedNotNull { at, line -> pastInOneTurn(line)?.let { "${file.name}:${at + 1}: $it" } }
        }
        assertTrue("no device tests found", sources.size > 10)
        assertTrue("Past InOneTurn.kt, use or add a function there:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test fun theLibrarysWaysAreFound() {
        val past = mapOf(
            "import ${library}performClick" to "performClick",
            "import ${library}performClick as tap" to "performClick",
            "import ${library}performKeyInput" to "performKeyInput",
            "node.fetchSemanticsNode().size" to "fetchSemanticsNode",
            "with(node) { fetchSemanticsNode() }" to "fetchSemanticsNode",
            "node.assertExists()" to "assertExists",
            "node.config[Text]" to "config",
            "node?.children" to "children",
            "fun SemanticsNode.first() = children.first()" to "children",
            "fun SemanticsNode.says() = config[Text]" to "config",
            "node.performKeyInput { pressKey(Key.A) }" to "performKeyInput",
            "node.performImeAction()" to "performImeAction",
            "with(node) { performImeAction() }" to "performImeAction",
            "import ${library}isNotDisplayed" to "isNotDisplayed",
            "if (node.isNotDisplayed()) return" to "isNotDisplayed",
            "\"says \${node.config[Text]}\"" to "config"
        )
        assertEquals(past, past.keys.associateWith(::pastInOneTurn))
        val fine = listOf(
            "import ${library}onNodeWithTag",
            "import ${library}assertCountEquals",
            "nodes.fetchSemanticsNodes().size",
            "node.performClick()",
            "node.fetchNode().size",
            "org.junit.Assert.assertEquals(1, count)",
            "assertTrue(\"node.config missing\", found)"
        )
        assertEquals(fine.map { null }, fine.map(::pastInOneTurn))
    }
}
