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

    private val libraryImport = Regex("""^import \Q$library\E(\w+)""")
    private val testThreadCall = Regex("""\b(fetchSemanticsNode|assertExists|assertIsDeactivated|printToString|printToLog)\(""")
    private val member = Regex("""\.(config|children)\b(?!\()""")
    private val bareMember = Regex("""(?<![\w."])(config|children)\b(?!\()""")
    private val call = Regex("""\.(\w+)\s*[({]""")
    private val libraryName = Regex("(perform|assert)[A-Z].*|requestFocus|get.*Bounds.*InRoot")
    private val readOnlyOnFailure = setOf("assertDoesNotExist", "assertCountEquals")

    /**
     * What in [line] reads a node on the test's thread; null when nothing does. A bare `config` or `children` counts as the node's,
     * read inside a function of the node, so no variable in the device tests has these names.
     */
    private fun pastInOneTurn(line: String): String? {
        val code = line.substringBefore("//").trim()
        fun first(pattern: Regex) = pattern.find(code)?.groupValues?.get(1)
        return when {
            code.startsWith("*") || code.startsWith("/*") -> null
            code.startsWith("import ") -> first(libraryImport)?.takeIf { it in replaced || isLibraryCall(it) }
            else -> first(testThreadCall)
                ?: first(member)?.takeUnless { "ViewGroup" in code }
                ?: first(bareMember)
                ?: call.findAll(code).map { it.groupValues[1] }.firstOrNull(::isLibraryCall)
        }
    }

    /** An action or assertion of the library without a counterpart here. The two exceptions read a node only once they have failed. */
    private fun isLibraryCall(name: String) = libraryName.matches(name) && name !in declared && name !in readOnlyOnFailure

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
            "node.performImeAction()" to "performImeAction"
        )
        assertEquals(past, past.keys.associateWith(::pastInOneTurn))
        val fine =
            listOf("import ${library}onNodeWithTag", "nodes.fetchSemanticsNodes().size", "node.performClick()", "node.fetchNode().size")
        assertEquals(fine.map { null }, fine.map(::pastInOneTurn))
    }
}
