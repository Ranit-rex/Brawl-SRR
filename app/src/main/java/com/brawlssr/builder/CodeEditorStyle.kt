package com.brawlssr.builder

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight

/**
 * Lightweight syntax coloring for the mobile source editor.
 * Keeps every character and offset unchanged so cursor/selection positions remain valid.
 */
internal class CodeEditorStyle : VisualTransformation {
    private val tokenPattern = Regex(
        "\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|//[^\\n]*|/\\*[\\s\\S]*?\\*/|\\b(?:package|import|class|object|interface|enum|data|sealed|fun|val|var|const|private|internal|public|protected|override|suspend|return|if|else|when|for|while|try|catch|throw|true|false|null|this|super|new|extends|implements|static|final|void|int|long|boolean|String|return|async|await|function|let|const|export|default|from|as)\\b|\\b\\d+(?:\\.\\d+)?\\b"
    )

    override fun filter(text: AnnotatedString): TransformedText {
        val source = text.text
        val result = buildAnnotatedString {
            var cursor = 0
            tokenPattern.findAll(source).forEach { match ->
                append(source.substring(cursor, match.range.first))
                val token = match.value
                val color = when {
                    token.startsWith("//") || token.startsWith("/*") -> Color(0xFF7F9F83)
                    token.startsWith("\"") || token.startsWith("'") -> Color(0xFFCE9178)
                    token.firstOrNull()?.isDigit() == true -> Color(0xFFB5CEA8)
                    token in setOf("true", "false", "null") -> Color(0xFF569CD6)
                    else -> Color(0xFFC586C0)
                }
                pushStyle(SpanStyle(color = color, fontWeight = FontWeight.Medium))
                append(token)
                pop()
                cursor = match.range.last + 1
            }
            append(source.substring(cursor))
        }
        return TransformedText(result, OffsetMapping.Identity)
    }
}
