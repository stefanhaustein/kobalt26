package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.parsek.tokenizer.Lexer
import org.kobjects.parsek.tokenizer.Scanner

enum class CobolTokenType {
    WHITESPACE,
    STRING,
    NUMBER,
    WORD,
    SYMBOL,
    EOF,
}

object CobolLexer {
    fun preprocessFixedFormat(source: String): String {
        val logicalLines = mutableListOf<StringBuilder>()
        for (rawLine in source.lines()) {
            if (rawLine.length < 7) {
                logicalLines.add(StringBuilder())
                continue
            }
            val indicator = rawLine[6]
            if (indicator == '*' || indicator == '/') {
                logicalLines.add(StringBuilder())
                continue
            }
            val codeArea = rawLine.substring(7, minOf(rawLine.length, 72))
            if (indicator == '-') {
                val prev = logicalLines.lastOrNull { it.isNotEmpty() }
                if (prev != null) {
                    val openQuote = findUnclosedQuote(prev)
                    val trimmed = codeArea.trimStart()
                    if (openQuote != null && trimmed.startsWith(openQuote)) {
                        // Pad previous code area to 65 columns before appending continued string
                        while (prev.length % 65 != 0 && prev.length < 65) {
                            prev.append(' ')
                        }
                        prev.append(trimmed.substring(1))
                    } else {
                        prev.append(trimmed)
                    }
                    logicalLines.add(StringBuilder())
                    continue
                }
            }
            logicalLines.add(StringBuilder(codeArea))
        }
        return logicalLines.joinToString("\n") { it.toString() }
    }

    private fun findUnclosedQuote(sb: CharSequence): Char? {
        var inQuote: Char? = null
        var i = 0
        while (i < sb.length) {
            val ch = sb[i]
            if (inQuote == null) {
                if (ch == '"' || ch == '\'') inQuote = ch
            } else if (ch == inQuote) {
                if (i + 1 < sb.length && sb[i + 1] == inQuote) {
                    i++ // escaped doubled quote
                } else {
                    inQuote = null
                }
            }
            i++
        }
        return inQuote
    }

    fun scanner(source: String, fixedFormat: Boolean = true): Scanner<CobolTokenType> {
        val text = if (fixedFormat) preprocessFixedFormat(source) else source
        val lexer = Lexer(
            text,
            Regex("\\s+") to CobolTokenType.WHITESPACE,
            Regex("[,;](?=\\s|$)") to CobolTokenType.WHITESPACE,
            Regex("\"([^\"]|\"\")*\"|'([^']|'')*'") to CobolTokenType.STRING,
            Regex("\\d+\\.\\d+|\\.\\d+") to CobolTokenType.NUMBER,
            Regex("[A-Za-z0-9_]+(?:-+[A-Za-z0-9_]+)*") to CobolTokenType.WORD,
            Regex("<=|>=|<>|\\*\\*") to CobolTokenType.SYMBOL,
            Regex("[.()+\\-*/=<>,;$:]") to CobolTokenType.SYMBOL,
        )
        val tokens = lexer.asSequence()
            .filter { it.type != CobolTokenType.WHITESPACE }
            .map { tok ->
                if (tok.type == CobolTokenType.WORD) tok.copy(text = tok.text.uppercase()) else tok
            }
            .iterator()
        return Scanner(tokens, CobolTokenType.EOF)
    }
}
