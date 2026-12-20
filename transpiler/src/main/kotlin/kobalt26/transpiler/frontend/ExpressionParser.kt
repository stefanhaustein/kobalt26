package kobalt26.transpiler.frontend

import kobalt26.transpiler.ir.ExprIr
import kobalt26.transpiler.ir.FieldRefIr
import kobalt26.transpiler.ir.RefModIr
import org.kobjects.parsek.expression.Operator
import org.kobjects.parsek.expression.PrattParser
import org.kobjects.parsek.tokenizer.Scanner

internal class ExpressionParser(
    private val scanner: Scanner<CobolTokenType>,
) {
    private val arithParser = PrattParser<Scanner<CobolTokenType>, Unit, ExprIr>(
        parsePrimary = { s, _ -> parsePrimaryExpr(s) },
        buildUnary = { _, _, op, operand -> ExprIr.Unary(op, operand) },
        buildBinary = { _, _, op, left, right -> ExprIr.Binary(op, left, right) },
        Operator.Infix(1, "+", "-"),
        Operator.Infix(2, "*", "/"),
        Operator.Prefix(3, "+", "-"),
    )

    fun parseExpr(): ExprIr = parseOrExpr()

    private fun parseOrExpr(): ExprIr {
        var left = parseAndExpr()
        while (scanner.tryConsume("OR")) {
            left = ExprIr.Binary("OR", left, parseAndExpr())
        }
        return left
    }

    private fun parseAndExpr(): ExprIr {
        var left = parseNotExpr()
        while (scanner.tryConsume("AND")) {
            left = ExprIr.Binary("AND", left, parseNotExpr())
        }
        return left
    }

    private fun parseNotExpr(): ExprIr {
        if (scanner.tryConsume("NOT")) {
            return ExprIr.Unary("NOT", parseNotExpr())
        }
        return parseComparisonExpr()
    }

    private fun parseComparisonExpr(): ExprIr {
        val left = arithParser.parseExpression(scanner, Unit)
        val op = tryParseRelationalOp() ?: return left
        val right = arithParser.parseExpression(scanner, Unit)
        return ExprIr.Binary(op, left, right)
    }

    private fun tryParseRelationalOp(): String? {
        val hadIs = scanner.tryConsume("IS")
        val negated = if (scanner.isWord("NOT") && looksLikeRelationalAfterNot()) {
            scanner.consume("NOT")
            true
        } else {
            false
        }
        val baseOp = when {
            scanner.tryConsume("=") -> "="
            scanner.tryConsume("<>") -> "<>"
            scanner.tryConsume("<=") -> "<="
            scanner.tryConsume(">=") -> ">="
            scanner.tryConsume("<") -> "<"
            scanner.tryConsume(">") -> ">"
            scanner.tryConsume("EQUAL") -> {
                scanner.tryConsume("TO")
                "="
            }
            scanner.tryConsume("GREATER") -> {
                scanner.tryConsume("THAN")
                if (scanner.tryConsume("OR")) {
                    scanner.consume("EQUAL")
                    scanner.tryConsume("TO")
                    ">="
                } else {
                    ">"
                }
            }
            scanner.tryConsume("LESS") -> {
                scanner.tryConsume("THAN")
                if (scanner.tryConsume("OR")) {
                    scanner.consume("EQUAL")
                    scanner.tryConsume("TO")
                    "<="
                } else {
                    "<"
                }
            }
            else -> {
                if (hadIs) {
                    throw scanner.exception(
                        "Expected relational operator after IS, got '${scanner.current.text}'"
                    )
                }
                return null
            }
        }
        if (!negated) return baseOp
        return when (baseOp) {
            "=" -> "<>"
            "<>" -> "="
            "<" -> ">="
            "<=" -> ">"
            ">" -> "<="
            ">=" -> "<"
            else -> baseOp
        }
    }

    private fun looksLikeRelationalAfterNot(): Boolean {
        val next = scanner.lookAhead(1).text
        return next in setOf("=", "<>", "<", "<=", ">", ">=", "EQUAL", "GREATER", "LESS")
    }

    private fun parsePrimaryExpr(s: Scanner<CobolTokenType>): ExprIr {
        if (s.tryConsume("(")) {
            val inner = parseExpr()
            s.consume(")")
            return inner
        }
        return parseAtomExpr()
    }

    fun parseAtomExpr(): ExprIr {
        val tok = scanner.current
        return when {
            tok.type == CobolTokenType.STRING -> {
                scanner.consume()
                ExprIr.StringLit(unquoteCobol(tok.text))
            }
            tok.type == CobolTokenType.NUMBER -> {
                scanner.consume()
                ExprIr.NumberLit(tok.text)
            }
            tok.text == "+" || tok.text == "-" -> {
                val sign = scanner.consume().text
                val num = scanner.consume().text
                ExprIr.NumberLit(sign + num)
            }
            tok.type == CobolTokenType.WORD && tok.text == "ALL" -> {
                scanner.consume()
                when (val inner = parseAtomExpr()) {
                    is ExprIr.StringLit -> ExprIr.AllLit(inner.text)
                    else -> inner
                }
            }
            tok.type == CobolTokenType.WORD && (tok.text == "QUOTE" || tok.text == "QUOTES") -> {
                scanner.consume()
                ExprIr.Figurative("QUOTES")
            }
            tok.type == CobolTokenType.WORD && tok.text in FIGURATIVE_NAMES -> {
                scanner.consume()
                ExprIr.Figurative(normalizeFigurative(tok.text))
            }
            tok.type == CobolTokenType.WORD && tok.text == "TRUE" -> {
                scanner.consume()
                ExprIr.Figurative("TRUE")
            }
            tok.type == CobolTokenType.WORD && tok.text == "FALSE" -> {
                scanner.consume()
                ExprIr.Figurative("FALSE")
            }
            tok.type == CobolTokenType.WORD && tok.text.all(Char::isDigit) -> {
                scanner.consume()
                ExprIr.NumberLit(tok.text)
            }
            tok.type == CobolTokenType.WORD -> {
                ExprIr.Ref(parseFieldRef())
            }
            else -> throw scanner.exception("Unexpected expression token '${tok.text}'")
        }
    }

    fun parseFieldRef(): FieldRefIr {
        val name = scanner.consume(CobolTokenType.WORD).text
        val qualifiers = mutableListOf<String>()
        while (scanner.tryConsume("OF") || scanner.tryConsume("IN")) {
            qualifiers.add(scanner.consume(CobolTokenType.WORD).text)
        }
        val subscripts = mutableListOf<ExprIr>()
        var refMod: RefModIr? = null
        if (scanner.tryConsume("(")) {
            val first = parseSubscriptExpr()
            if (scanner.tryConsume(":")) {
                val len = if (scanner.isSymbol(")")) {
                    null
                } else {
                    arithParser.parseExpression(scanner, Unit)
                }
                scanner.consume(")")
                refMod = RefModIr(first, len)
            } else {
                subscripts.add(first)
                while (!scanner.eof && !scanner.isSymbol(")")) {
                    scanner.tryConsume(",")
                    subscripts.add(parseSubscriptExpr())
                }
                scanner.consume(")")
                if (scanner.tryConsume("(")) {
                    val start = arithParser.parseExpression(scanner, Unit)
                    scanner.consume(":")
                    val len = if (scanner.isSymbol(")")) {
                        null
                    } else {
                        arithParser.parseExpression(scanner, Unit)
                    }
                    scanner.consume(")")
                    refMod = RefModIr(start, len)
                }
            }
        }
        return FieldRefIr(
            name = name,
            qualifiers = qualifiers,
            subscripts = subscripts,
            refMod = refMod,
        )
    }

    private fun parseSubscriptExpr(): ExprIr {
        val base = parseAtomExpr()
        if (base is ExprIr.Ref && (scanner.isSymbol("+") || scanner.isSymbol("-"))) {
            val opTok = scanner.current
            val nextTok = scanner.lookAhead(1)
            // Relative indexing in COBOL uses a spaced operator (`INDEX1 + 2`);
            // a sign glued to digits (`+3`) is the next space-separated subscript.
            if (nextTok.pos > opTok.pos + 1) {
                val op = scanner.consume().text
                val rhs = parseAtomExpr()
                return ExprIr.Binary(op, base, rhs)
            }
        }
        return base
    }
}

internal fun Scanner<CobolTokenType>.isWord(word: String): Boolean =
    current.type == CobolTokenType.WORD && current.text == word

internal fun Scanner<CobolTokenType>.isSymbol(sym: String): Boolean =
    current.type == CobolTokenType.SYMBOL && current.text == sym

internal fun unquoteCobol(quoted: String): String {
    val quote = quoted.first()
    val inner = quoted.substring(1, quoted.length - 1)
    return inner.replace("$quote$quote", "$quote")
}

internal val FIGURATIVE_NAMES = setOf(
    "SPACE", "SPACES", "ZERO", "ZEROS", "ZEROES",
    "LOW-VALUE", "LOW-VALUES", "HIGH-VALUE", "HIGH-VALUES",
)

internal fun normalizeFigurative(name: String): String = when (name) {
    "SPACE", "SPACES" -> "SPACES"
    "ZERO", "ZEROS", "ZEROES" -> "ZEROS"
    "LOW-VALUE", "LOW-VALUES" -> "LOW-VALUES"
    "HIGH-VALUE", "HIGH-VALUES" -> "HIGH-VALUES"
    else -> name
}
