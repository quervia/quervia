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

    /**
     * What in [line] reads a node on the test's thread; null when nothing does. [variables] are the names the file gives its own
     * variables: elsewhere a bare `config` or `children` is the node's, inside a function of the node.
     */
    private fun pastInOneTurn(line: String, variables: Set<String> = emptySet()): String? {
        val code = line.substringBefore("//").trim()
        fun first(pattern: String) = Regex(pattern).find(code)?.groupValues?.get(1)
        return when {
            code.startsWith("*") || code.startsWith("/*") -> null
            code.startsWith("import ") -> first("""^import \Q$library\E(\w+)""")?.takeIf { it in replaced || isLibraryCall(it) }
            else -> first("""\b(fetchSemanticsNode|assertExists|assertIsDeactivated|printToString|printToLog)\(""")
                ?: first("""\.(config|children)\b(?!\()""")?.takeUnless { "ViewGroup" in code }
                ?: first("""(?<![\w."])(config|children)\b(?!\()""")?.takeUnless { it in variables }
                ?: Regex("""\.(\w+)\s*[({]""").findAll(code).map { it.groupValues[1] }.firstOrNull(::isLibraryCall)
        }
    }

    /** An action or assertion of the library without a counterpart here. The two exceptions read a node only once they have failed. */
    private fun isLibraryCall(name: String) = Regex("(perform|assert)[A-Z].*|requestFocus|get.*Bounds.*InRoot").matches(name) &&
        name !in declared &&
        name !in setOf("assertDoesNotExist", "assertCountEquals")

    @Test fun deviceTestsReadTheScreenInOneTurnOfTheMainThread() {
        val found = sources.flatMap { file ->
            val lines = file.readLines()
            val variables = setOf("config", "children").filter { name -> lines.any { "val $name =" in it } }.toSet()
            lines.mapIndexedNotNull { at, line -> pastInOneTurn(line, variables)?.let { "${file.name}:${at + 1}: $it" } }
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
            "node.performImeAction()" to "performImeAction"
        )
        assertEquals(past, past.keys.associateWith(::pastInOneTurn))
        val fine =
            listOf("import ${library}onNodeWithTag", "nodes.fetchSemanticsNodes().size", "node.performClick()", "node.fetchNode().size")
        assertEquals(fine.map { null }, fine.map(::pastInOneTurn))
    }
}
