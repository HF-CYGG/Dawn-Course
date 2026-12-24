package com.dawncourse.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 在实际动画调用处检查共享规格与减弱动画分支，报告原始行号。 */
class MotionUnificationGuardTest {
    @Test
    fun productionMotionUsesSharedSpecs() {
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
                findMotionViolations(path, file.readText()).asSequence().map { "$path:$it" }
            }
            .sorted()
            .toList()

        assertTrue("请检查动效调用：\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun reportsEachCallEvenWhenTheFileAlreadyReadsThePreference() {
        val source = """
            import androidx.compose.animation.animateContentSize as resize
            import androidx.compose.animation.core.animateFloatAsState
            import androidx.compose.animation.core.tween
            fun mixed() {
                val reduced = LocalReducedMotion.current
                Modifier.resize( /* 默认规格 */ )
                DawnMotionTokens.horizontalStepTransform(true, reduced)
                fadeOut(tween<Float>(durationMillis = 0, easing = LinearEasing))
                animateFloatAsState(target, animationSpec = tween(200))
                animateDpAsState(width)
                animateColorAsState(color, if (reduced) snap() else tween(200))
            }
        """.trimIndent()

        assertEquals(
            listOf(
                "6: animateContentSize 缺少尺寸规格",
                "7: horizontalStepTransform 已由 cardStepTransform 取代",
                "8: tween(0) 使用显式 snap 或无过渡",
                "9: animateFloatAsState 缺少减弱动画分支",
                "10: animateDpAsState 缺少减弱动画分支",
            ),
            findMotionViolations("feature/foo/src/main/Example.kt", source),
        )
    }

    @Test
    fun ignoresTriviaAndRecognizesLocalSpecsAndBranches() {
        val source = """
            fun compliant() {
                // Modifier.animateContentSize()
                /* 外部注释 /* tween(0) */ expandVertically() */
                val message = "animateFloatAsState(value)"
                val reduced = LocalReducedMotion.current
                val spec = DawnMotionTokens.quickFloatTween(reduced)
                Modifier.animateContentSize(DawnMotionTokens.cardSizeSpec(reduced))
                animateFloatAsState(target, animationSpec = spec)
                val tint = if (reduced) color else animateColorAsState(color, tween(120)).value
                if (!reduced) {
                    val width by animateDpAsState(targetWidth)
                }
                infiniteRepeatable(tween(1100), RepeatMode.Reverse)
            }
        """.trimIndent()

        assertTrue(findMotionViolations("feature/alarm/src/main/AlarmRingingActivity.kt", source).isEmpty())
    }

    @Test
    fun checksNamedParametersAndTheResultOfTheReducedBranch() {
        val source = """
            fun motion() {
                Modifier.animateContentSize(finishedListener = onFinished)
                Modifier.animateContentSize(finishedListener = onFinished, animationSpec = sizeSpec)
                fadeOut(tween(easing = EaseOut, durationMillis = 0))
                fadeOut(tween(easing = EaseOut, delayMillis = 0, durationMillis = 200))
                animateFloatAsState(target, if (reducedMotion) tween(600) else tween(200))
                animateFloatAsState(target, if (reducedMotion) tween(600) else snap())
                animateFloatAsState(target, if (!reducedMotion) tween(200) else snap())
                val spec = when (motionPreference) {
                    MotionPreference.Reduced -> snap()
                    else -> tween(200)
                }
                animateFloatAsState(target, animationSpec = spec)
                animateFloatAsState(target, when { reducedMotion -> snap(); else -> tween(200) })
                animateFloatAsState(target, when { reducedMotion -> tween(600); else -> snap() })
            }
        """.trimIndent()

        assertEquals(
            listOf(
                "2: animateContentSize 缺少尺寸规格",
                "4: tween(0) 使用显式 snap 或无过渡",
                "6: animateFloatAsState 缺少减弱动画分支",
                "7: animateFloatAsState 缺少减弱动画分支",
                "15: animateFloatAsState 缺少减弱动画分支",
            ),
            findMotionViolations("feature/settings/src/main/Example.kt", source),
        )
    }

    @Test
    fun exemptsOnlyTheSharedPrimitiveCall() {
        val source = """
            fun cardExpandEnter(reducedMotion: Boolean, animationSpec: FiniteAnimationSpec<IntSize>? = null) =
                expandVertically(animationSpec ?: unfoldSpring(), expandFrom = Alignment.Top)
            fun cardExpandExit(reducedMotion: Boolean, animationSpec: FiniteAnimationSpec<IntSize>? = null) =
                shrinkVertically(animationSpec ?: unfoldSpring(), shrinkTowards = Alignment.Top)
            fun misuse() = expandVertically(animationSpec ?: unfoldSpring(), expandFrom = Alignment.Top)
        """.trimIndent()

        assertEquals(listOf("5: expandVertically 请使用 cardExpandEnter"), findMotionViolations(tokensPath, source))
        assertEquals(
            listOf(
                "2: expandVertically 请使用 cardExpandEnter",
                "4: shrinkVertically 请使用 cardExpandExit",
                "5: expandVertically 请使用 cardExpandEnter",
            ),
            findMotionViolations("feature/settings/src/main/SettingsSheetsAndDialogs.kt", source),
        )
    }

    @Test
    fun rejectsChangedDefaultsOrAnchorsInSharedExpansion() {
        val source = """
            fun cardExpandEnter(reducedMotion: Boolean, animationSpec: FiniteAnimationSpec<IntSize>? = null) =
                expandVertically(animationSpec ?: spring(), expandFrom = Alignment.Top)
            fun cardExpandExit(reducedMotion: Boolean, animationSpec: FiniteAnimationSpec<IntSize>? = null) =
                shrinkVertically(animationSpec ?: unfoldSpring(), shrinkTowards = Alignment.Bottom)
        """.trimIndent()

        assertEquals(
            listOf("2: expandVertically 请使用 cardExpandEnter", "4: shrinkVertically 请使用 cardExpandExit"),
            findMotionViolations(tokensPath, source),
        )
    }

    private fun findMotionViolations(path: String, source: String): List<String> {
        val code = maskTrivia(source)
        val aliases = animationAlias.findAll(code).filter { it.groupValues[1] in motionApis }
            .associate { it.groupValues[2] to it.groupValues[1] }
        val names = (motionApis + aliases.keys).joinToString("|", transform = Regex::escape)
        val calls = Regex("""\b($names)\s*(?:<[^<>\n]+>\s*)?\(""")
        val functions = functionHeader.findAll(code).toList()
        return calls.findAll(code).mapNotNull { call ->
            val index = call.range.first
            val name = call.groupValues[1].let { aliases[it] ?: it }
            val function = functions.lastOrNull { it.range.first < index }
            val functionName = function?.groupValues?.get(1)
            val preceding = code.substring(function?.range?.first ?: 0, index)
            if (function?.range?.contains(index) == true) return@mapNotNull null
            val arguments = argumentsAt(code, call.range.last)
            val violation = when (name) {
                "animateContentSize" -> if (argument(arguments, "animationSpec", 0) == null) "缺少尺寸规格" else null
                "horizontalStepTransform" -> "已由 cardStepTransform 取代"
                "tween" -> if (zeroDuration.matches(argument(arguments, "durationMillis", 0).orEmpty())) {
                    "(0) 使用显式 snap 或无过渡"
                } else null
                "expandVertically", "shrinkVertically" -> {
                    if (isSharedExpansion(path, functionName, name, arguments)) null
                    else if (name == "expandVertically") "请使用 cardExpandEnter" else "请使用 cardExpandExit"
                }
                else -> if (hasReducedMotion(arguments, preceding)) null else "缺少减弱动画分支"
            } ?: return@mapNotNull null
            val line = 1 + source.take(index).count { it == '\n' }
            val separator = if (name == "tween") "" else " "
            "$line: $name$separator$violation"
        }.toList()
    }

    private fun argument(arguments: List<String>, name: String, position: Int): String? =
        arguments.firstOrNull { namedArgument.find(it)?.groupValues?.get(1) == name }
            ?.substringAfter('=')?.trim()
            ?: arguments.getOrNull(position)?.takeUnless { namedArgument.containsMatchIn(it) }

    private fun hasReducedMotion(arguments: List<String>, preceding: String): Boolean {
        val spec = argument(arguments, "animationSpec", 1)
        val specExpression = if (spec != null && identifier.matches(spec)) {
            val declaration = Regex("""\bval\s+${Regex.escape(spec)}\s*=\s*""").findAll(preceding).lastOrNull()
            val initializer = declaration?.let { preceding.substring(it.range.last + 1) }.orEmpty()
            whenSpec.find(initializer)?.value ?: initializer.substringBefore('\n').substringBefore(';').trim()
        } else spec.orEmpty()
        if (isReducedSpec(specExpression)) return true

        if (motionEarlyReturn.containsMatchIn(preceding)) return true
        val branch = preferredBranch.find(preceding) ?: return false
        val condition = branch.groupValues[1].trim()
        val isElse = branch.groupValues[2].isNotEmpty()
        return motionPreference.matches(condition.removePrefix("!").trim()) &&
            isElse != condition.startsWith("!")
    }

    /** 只识别局部规格表达式，检查减弱档位实际返回的规格。 */
    private fun isReducedSpec(spec: String): Boolean {
        if (snapSpec.matches(spec) || quickSpec.matches(spec)) return true
        whenSpec.matchEntire(spec)?.destructured?.let { (subject, branches) ->
            val label = when {
                subject.isBlank() -> motionPreference.pattern
                motionPreference.matches(subject.trim()) -> "true"
                else -> """(?:\w+\.)*Reduced"""
            }
            return Regex("""(?:^|[;\n])\s*$label\s*->\s*(?:$snapCall|\{\s*$snapCall\s*\})[^\S\r\n]*(?=;|\r?\n|$)""")
                .containsMatchIn(branches)
        }
        val branches = conditionalSpec.matchEntire(spec) ?: return false
        val (condition, whenTrue, whenFalse) = branches.destructured
        val reduced = condition.trim().removePrefix("!").trim()
        if (!motionPreference.matches(reduced)) return false
        val reducedResult = if (condition.trim().startsWith("!")) whenFalse else whenTrue
        return snapSpec.matches(reducedResult.trim().removeSurrounding("{", "}").trim())
    }

    /** 保留共享原语和错误详情抽屉内的专用展开，豁免只匹配其参数。 */
    private fun isSharedExpansion(path: String, function: String?, api: String, arguments: List<String>): Boolean {
        val enters = api == "expandVertically"
        val compact = arguments.joinToString(",").filterNot(Char::isWhitespace)
        return when (path) {
            tokensPath -> function == (if (enters) "cardExpandEnter" else "cardExpandExit") &&
                compact == (if (enters) "animationSpec?:unfoldSpring(),expandFrom=Alignment.Top" else
                    "animationSpec?:unfoldSpring(),shrinkTowards=Alignment.Top")
            feedbackPath -> function == "DawnErrorDetailSheet" &&
                compact == "animationSpec=DawnMotionTokens.unfoldSpring()"
            else -> false
        }
    }

    private fun argumentsAt(code: String, opening: Int): List<String> = buildList {
        var depth = 0
        var start = opening + 1
        for (index in start until code.length) {
            when (code[index]) {
                '(', '[', '{' -> depth++
                ')' -> {
                    if (depth == 0) {
                        code.substring(start, index).trim().takeIf(String::isNotEmpty)?.let(::add)
                        break
                    }
                    depth--
                }
                ']', '}' -> depth--
                ',' -> if (depth == 0) {
                    add(code.substring(start, index).trim())
                    start = index + 1
                }
            }
        }
    }

    /** 去掉注释与字面量内容，保留换行，以及字面量作为实参时的位置。 */
    private fun maskTrivia(source: String): String {
        val masked = source.toCharArray()
        var cursor = 0
        while (true) {
            val marker = trivia.find(source, cursor) ?: break
            val start = marker.range.first
            cursor = marker.range.last + 1
            when (marker.value) {
                "//" -> cursor = source.indexOf('\n', cursor).let { if (it < 0) source.length else it }
                "/*" -> {
                    var depth = 1
                    while (cursor < source.length && depth > 0) {
                        when {
                            source.startsWith("/*", cursor) -> { depth++; cursor += 2 }
                            source.startsWith("*/", cursor) -> { depth--; cursor += 2 }
                            else -> cursor++
                        }
                    }
                }
                "\"\"\"" -> cursor = source.indexOf("\"\"\"", cursor).let { if (it < 0) source.length else it + 3 }
                else -> while (cursor < source.length) {
                    val char = source[cursor++]
                    if (char == '\\' && cursor < source.length) cursor++
                    else if (char.toString() == marker.value) break
                }
            }
            for (index in start until cursor) if (!masked[index].isWhitespace()) masked[index] = ' '
            if (!marker.value.startsWith('/')) masked[start] = '@'
        }
        return masked.concatToString()
    }

    private companion object {
        const val tokensPath = "core/ui/src/main/java/com/dawncourse/core/ui/theme/DawnMotionTokens.kt"
        const val feedbackPath = "core/ui/src/main/java/com/dawncourse/core/ui/feedback/DawnFeedbackDialogs.kt"
        val motionApis = setOf(
            "animateContentSize", "horizontalStepTransform", "expandVertically", "shrinkVertically",
            "tween", "animateDpAsState", "animateFloatAsState", "animateColorAsState",
        )
        val animationAlias = Regex(
            """^\s*import\s+androidx\.compose\.animation(?:\.core)?\.(\w+)\s+as\s+(\w+)""",
            RegexOption.MULTILINE,
        )
        val functionHeader = Regex("""\bfun\s+(?:<[^>\n]+>\s*)?(?:\w+\.)?(\w+)\s*\(""")
        val namedArgument = Regex("""^(\w+)\s*=(?!=)""")
        val identifier = Regex("""[A-Za-z_]\w*""")
        val zeroDuration = Regex("""0(?:[uU])?""")
        const val snapCall = """snap\s*(?:<[^>]+>)?\s*\(\s*\)"""
        val snapSpec = Regex(snapCall)
        val motionPreference = Regex("""\b(?:reduced(?:Motion)?|reduceMotion|LocalReducedMotion\.current)\b""")
        val quickSpec = Regex(
            """DawnMotionTokens\.(?:quickColorTween|quickFloatTween)\s*\(\s*(?:\w+\s*\|\|\s*)?${motionPreference.pattern}\s*\)""",
        )
        val conditionalSpec = Regex("""if\s*\(([^()]+)\)\s*(.+?)\belse\s+(.+)""", RegexOption.DOT_MATCHES_ALL)
        val whenSpec = Regex("""^when\s*(?:\(([^()]*)\)\s*)?\{((?:[^{}]|\{[^{}]*\})*)\}""")
        val motionEarlyReturn = Regex("""\bif\s*\([^\n]*\bLocalReducedMotion\.current\b[^\n]*\)\s*return@composed\b""")
        val preferredBranch = Regex(
            """\bif\s*\(([^()]+)\)\s*([^\n{};]*?\belse\s*)?(?:\{\s*)?(?:val\s+\w+\s*(?:by|=)\s*)?$""",
        )
        val trivia = Regex("//|/\\*|\"\"\"|\"|'")
    }
}
