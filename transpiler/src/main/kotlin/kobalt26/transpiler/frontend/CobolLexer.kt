package kobalt26.transpiler.frontend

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
    fun preprocessFixedFormat(source: String): String =
        source.lines().joinToString("\n") { line ->
            when {
                line.length < 7 -> ""
                line[6] == '*' || line[6] == '/' -> ""
                else -> line.substring(7, minOf(line.length, 72))
            }
        }

    fun scanner(source: String, fixedFormat: Boolean = true): Scanner<CobolTokenType> {
        val text = if (fixedFormat) preprocessFixedFormat(source) else source
        val lexer = Lexer(
            text,
            Regex("\\s+") to CobolTokenType.WHITESPACE,
            Regex("\"([^\"]|\"\")*\"|'([^']|'')*'") to CobolTokenType.STRING,
            Regex("\\d+\\.\\d+") to CobolTokenType.NUMBER,
            Regex("[A-Za-z0-9_]+(?:-[A-Za-z0-9_]+)*") to CobolTokenType.WORD,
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
