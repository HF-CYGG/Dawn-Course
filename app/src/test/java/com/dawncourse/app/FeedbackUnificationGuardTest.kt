package com.dawncourse.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 防止生产 Kotlin 页面绕过 Dawn 反馈组件直接调用平台反馈。 */
class FeedbackUnificationGuardTest {
    @Test
    fun productionFeedbackUsesDawnComponents() {
        val root = generateSequence(File(".").canonicalFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile && File(it, "feature").isDirectory }
        val features = checkNotNull(File(root, "feature").listFiles()).filter(File::isDirectory)
        val sourceRoots = (listOf(File(root, "app"), File(root, "core/ui")) + features)
            .map { File(it, "src/main") }
        val violations = sourceRoots.asSequence()
            .flatMap { it.walkTopDown() }
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                val path = file.relativeTo(root).invariantSeparatorsPath
                findDirectFeedback(file.readText()).map { "$path:${it.line}: ${it.api}" }.asSequence()
            }
            .sorted()
            .toList()

        // Dawn 窗壳与 NotificationManager 不属于被禁止的反馈入口。
        assertTrue("请使用 Dawn 反馈组件：\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun reportsCallsAndAliasesAtTheirUseSites() {
        val source = """
            import android.widget.Toast as SystemToast
            import android.widget.Toast.makeText as makeToast
            import androidx.compose.material3.AlertDialog as RawDialog
            import androidx.compose.material.SnackbarHostState as RawState
            SystemToast /* 注释 */ .makeText()
            makeToast()
            android.widget.Toast.makeText()
            androidx.appcompat.app.AlertDialog.Builder(context)
            RawDialog { }
            val state: RawState
            state.showSnackbar("提示")
            val action = state::showSnackbar
        """.trimIndent()

        assertEquals(
            listOf(
                DirectFeedback(5, "Toast.makeText"),
                DirectFeedback(6, "Toast.makeText"),
                DirectFeedback(7, "Toast.makeText"),
                DirectFeedback(8, "AlertDialog.Builder"),
                DirectFeedback(9, "AlertDialog"),
                DirectFeedback(10, "SnackbarHostState"),
                DirectFeedback(11, "showSnackbar"),
                DirectFeedback(12, "showSnackbar"),
            ),
            findDirectFeedback(source),
        )
    }

    @Test
    fun reportsPlatformToastConstructorsAtTheirUseSites() {
        val source = """
            import android.widget.Toast
            import android.widget.Toast as PlatformToast
            import com.example.Toast as CustomToast
            Toast(context).show()
            android.widget.Toast(context)
            PlatformToast(context)
            CustomToast(context)
            com.example.Toast(context)
            Toast.LENGTH_SHORT
        """.trimIndent()

        assertEquals(
            listOf(DirectFeedback(4, "Toast"), DirectFeedback(5, "Toast"), DirectFeedback(6, "Toast")),
            findDirectFeedback(source),
        )
    }

    @Test
    fun ignoresCommentsLiteralsDawnShellsAndNotifications() {
        val rawQuote = "\"\"\""
        val source = """
            // Toast.makeText()
            /* AlertDialog( /* SnackbarHostState() */ ) */
            val quoted = "声明：\"${'$'}{format("Toast.makeText()")}\""
            val raw = ${rawQuote}AlertDialog(
                SnackbarHostState())${rawQuote}
            DawnActionDialog(onDismissRequest)
            notificationManager.notify(id, notification)
            Toast.LENGTH_SHORT
            showSnackbar("真正的调用")
            val template = "${'$'}{Toast.makeText()}"
        """.trimIndent()

        assertEquals(
            listOf(DirectFeedback(9, "showSnackbar"), DirectFeedback(10, "Toast.makeText")),
            findDirectFeedback(source),
        )
    }

    private data class DirectFeedback(val line: Int, val api: String)
    private data class Token(val text: String, val line: Int) {
        val identifier: String get() = text.removeSurrounding("`")
    }

    private fun findDirectFeedback(source: String): List<DirectFeedback> = buildList {
        val tokens = KotlinTokens(source).read()
        val imports = mutableMapOf<String, String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (token.text == "import") {
                val start = ++index
                while (tokens.getOrNull(index + 1)?.text == ".") index += 2
                val path = tokens.subList(start, index + 1).joinToString("") { it.identifier }
                val name = if (tokens.getOrNull(index + 1)?.text == "as") {
                    index += 2
                    tokens[index].identifier
                } else {
                    tokens[index].identifier
                }
                if (name == "*") {
                    val owner = path.removeSuffix("*")
                    feedbackPaths.keys.filter { it.substringBeforeLast('.', "") + "." == owner }
                        .forEach { imports.putIfAbsent(it.substringAfterLast('.'), it) }
                } else {
                    imports[name] = path
                }
            } else {
                val api = feedbackApi(tokens, index, imports)
                if (api != null) add(DirectFeedback(token.line, api))
            }
            index++
        }
    }

    private fun feedbackApi(tokens: List<Token>, index: Int, imports: Map<String, String>): String? {
        val name = tokens[index].identifier
        val next = tokens.getOrNull(index + 1)?.text
        val isReference = tokens.getOrNull(index - 1)?.text == "::"
        val startsCall = next == "(" || next == "{" || isReference
        if (name == "showSnackbar" && startsCall) return name
        if (name !in feedbackNames && name !in imports) return null

        var start = index
        while (start >= 2 && (tokens[start - 1].text == "." || tokens[start - 1].text == "::")) start -= 2
        val head = tokens[start].identifier
        val path = (imports[head] ?: head) +
            tokens.subList(start + 1, index + 1).joinToString("") { if (it.text == "::") "." else it.identifier }
        val api = feedbackPaths[path] ?: imports[name]?.takeIf { isReference }?.let(feedbackPaths::get)
            ?: return null
        return api.takeIf { startsCall || it == "SnackbarHostState" }
    }

    /** 仅提取标识符与分隔符，保留诊断所需的行号。 */
    private class KotlinTokens(private val source: String) {
        private var offset = 0
        private var line = 1

        fun read(): List<Token> = buildList {
            while (offset < source.length) readNext(this)
        }

        private fun readNext(tokens: MutableList<Token>) {
            if (skipTrivia(tokens)) return
            val match = tokenPattern.matchAt(source, offset)
            if (match == null) {
                advance(offset + 1)
            } else {
                tokens.add(Token(match.value, line))
                advance(match.range.last + 1)
            }
        }

        private fun skipTrivia(tokens: MutableList<Token>): Boolean {
            when {
                startsWith("//") -> advance(source.indexOf('\n', offset).takeUnless { it < 0 } ?: source.length)
                startsWith("/*") -> skipBlockComment()
                startsWith("\"\"\"") -> skipQuoted("\"\"\"", tokens)
                startsWith("\"") -> skipQuoted("\"", tokens)
                startsWith("'") -> skipQuoted("'", tokens)
                else -> return false
            }
            return true
        }

        private fun skipBlockComment() {
            advance(offset + 2)
            var depth = 1
            while (depth > 0 && offset < source.length) {
                when {
                    startsWith("/*") -> {
                        depth++
                        advance(offset + 2)
                    }
                    startsWith("*/") -> {
                        depth--
                        advance(offset + 2)
                    }
                    else -> advance(offset + 1)
                }
            }
        }

        private fun skipQuoted(delimiter: String, tokens: MutableList<Token>) {
            advance(offset + delimiter.length)
            while (offset < source.length) {
                when {
                    startsWith(delimiter) -> {
                        advance(offset + delimiter.length)
                        // 原始字符串结尾的连续引号也属于同一个字面量。
                        while (delimiter.length == 3 && startsWith("\"")) advance(offset + 1)
                        return
                    }
                    delimiter.length == 1 && startsWith("\\") -> advance(minOf(offset + 2, source.length))
                    delimiter != "'" && startsWith("${'$'}{") -> readInterpolation(tokens)
                    else -> advance(offset + 1)
                }
            }
        }

        private fun readInterpolation(tokens: MutableList<Token>) {
            // 插值中的 Kotlin 会执行，只有模板的字面文本应当跳过。
            tokens.add(Token("{", line))
            advance(offset + 2)
            var depth = 1
            while (depth > 0 && offset < source.length) {
                when (source[offset]) {
                    '{' -> depth++
                    '}' -> depth--
                }
                readNext(tokens)
            }
        }

        private fun startsWith(text: String): Boolean = source.startsWith(text, offset)

        private fun advance(until: Int) {
            while (offset < until) {
                if (source[offset++] == '\n') line++
            }
        }
    }

    private companion object {
        val tokenPattern = Regex("""[`][^`\r\n]+[`]|[\p{L}_][\p{L}\p{Nd}_]*|::|[^\s]""")

        val feedbackPaths = buildMap {
            put("Toast", "Toast")
            put("android.widget.Toast", "Toast")
            put("Toast.makeText", "Toast.makeText")
            put("android.widget.Toast.makeText", "Toast.makeText")
            for (api in listOf("AlertDialog", "BasicAlertDialog", "Snackbar", "SnackbarHost", "SnackbarHostState")) {
                put(api, api)
                put("androidx.compose.material.$api", api)
                put("androidx.compose.material3.$api", api)
            }
            for (api in listOf("AlertDialog", "AlertDialog.Builder")) {
                put(api, api)
                put("android.app.$api", api)
                put("androidx.appcompat.app.$api", api)
            }
            put("MaterialAlertDialogBuilder", "MaterialAlertDialogBuilder")
            put("com.google.android.material.dialog.MaterialAlertDialogBuilder", "MaterialAlertDialogBuilder")
            put("Snackbar.make", "Snackbar.make")
            put("com.google.android.material.snackbar.Snackbar.make", "Snackbar.make")
        }
        val feedbackNames = feedbackPaths.keys.map { it.substringAfterLast('.') }.toSet()
    }
}
