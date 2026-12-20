package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.kobalt26.transpiler.ir.BinaryOpIr
import org.kobjects.kobalt26.transpiler.ir.ExprIr
import org.kobjects.kobalt26.transpiler.ir.FieldRefIr
import org.kobjects.kobalt26.transpiler.ir.FigurativeIr
import org.kobjects.kobalt26.transpiler.ir.LiteralIr
import org.kobjects.kobalt26.transpiler.ir.RefModIr
import org.kobjects.kobalt26.transpiler.ir.UnaryOpIr
import org.kobjects.parsek.expression.Operator
import org.kobjects.parsek.expression.PrattParser
import org.kobjects.parsek.tokenizer.Scanner

internal class ExpressionParser(
    private val scanner: Scanner<CobolTokenType>,
) {
    private val arithParser = PrattParser<Scanner<CobolTokenType>, Unit, ExprIr>(
        parsePrimary = { s, _ -> parsePrimaryExpr(s) },
        buildUnary = { _, _, op, operand ->
            ExprIr.Unary(if (op == "-") UnaryOpIr.MINUS else UnaryOpIr.PLUS, operand)
        },
        buildBinary = { _, _, op, left, right ->
            val binOp = when (op) {
                "+" -> BinaryOpIr.ADD
                "-" -> BinaryOpIr.SUB
                "*" -> BinaryOpIr.MUL
                "/" -> BinaryOpIr.DIV
                else -> error("Unexpected arithmetic operator '$op'")
            }
            ExprIr.Binary(binOp, left, right)
        },
        Operator.Infix(1, "+", "-"),
        Operator.Infix(2, "*", "/"),
        Operator.Prefix(3, "+", "-"),
    )

    fun parseExpr(): ExprIr = parseOrExpr()

    private fun parseOrExpr(): ExprIr {
        var left = parseAndExpr()
        while (scanner.tryConsume("OR")) {
            left = ExprIr.Binary(BinaryOpIr.OR, left, parseAndExpr())
        }
        return left
    }

    private fun parseAndExpr(): ExprIr {
        var left = parseNotExpr()
        while (scanner.tryConsume("AND")) {
            left = ExprIr.Binary(BinaryOpIr.AND, left, parseNotExpr())
        }
        return left
    }

    private fun parseNotExpr(): ExprIr {
        if (scanner.tryConsume("NOT")) {
            return ExprIr.Unary(UnaryOpIr.NOT, parseNotExpr())
        }
        return parseComparisonExpr()
    }

    private fun parseComparisonExpr(): ExprIr {
        val left = arithParser.parseExpression(scanner, Unit)
        val op = tryParseRelationalOp() ?: return left
        val right = arithParser.parseExpression(scanner, Unit)
        return ExprIr.Binary(op, left, right)
    }

    private fun tryParseRelationalOp(): BinaryOpIr? {
        val hadIs = scanner.tryConsume("IS")
        val negated = if (scanner.isWord("NOT") && looksLikeRelationalAfterNot()) {
            scanner.consume("NOT")
            true
        } else {
            false
        }
        val baseOp = when {
            scanner.tryConsume("=") -> BinaryOpIr.EQ
            scanner.tryConsume("<>") -> BinaryOpIr.NEQ
            scanner.tryConsume("<=") -> BinaryOpIr.LE
            scanner.tryConsume(">=") -> BinaryOpIr.GE
            scanner.tryConsume("<") -> BinaryOpIr.LT
            scanner.tryConsume(">") -> BinaryOpIr.GT
            scanner.tryConsume("EQUAL") -> {
                scanner.tryConsume("TO")
                BinaryOpIr.EQ
            }
            scanner.tryConsume("GREATER") -> {
                scanner.tryConsume("THAN")
                if (scanner.tryConsume("OR")) {
                    scanner.consume("EQUAL")
                    scanner.tryConsume("TO")
                    BinaryOpIr.GE
                } else {
                    BinaryOpIr.GT
                }
            }
            scanner.tryConsume("LESS") -> {
                scanner.tryConsume("THAN")
                if (scanner.tryConsume("OR")) {
                    scanner.consume("EQUAL")
                    scanner.tryConsume("TO")
                    BinaryOpIr.LE
                } else {
                    BinaryOpIr.LT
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
            BinaryOpIr.EQ -> BinaryOpIr.NEQ
            BinaryOpIr.NEQ -> BinaryOpIr.EQ
            BinaryOpIr.LT -> BinaryOpIr.GE
            BinaryOpIr.LE -> BinaryOpIr.GT
            BinaryOpIr.GT -> BinaryOpIr.LE
            BinaryOpIr.GE -> BinaryOpIr.LT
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
        tryParseLiteral(scanner)?.let { return it }
        val tok = scanner.current
        return when {
            tok.type == CobolTokenType.WORD && tok.text == "TRUE" -> {
                scanner.consume()
                ExprIr.BoolLit(true)
            }
            tok.type == CobolTokenType.WORD && tok.text == "FALSE" -> {
                scanner.consume()
                ExprIr.BoolLit(false)
            }
            tok.type == CobolTokenType.WORD -> ExprIr.Ref(parseFieldRef())
            else -> throw scanner.exception("Unexpected expression token '${tok.text}'")
        }
    }

    fun parseFieldRef(): FieldRefIr {
        val name = scanner.consume(CobolTokenType.WORD).text
        val qualifiers = mutableListOf<String>()
        while (scanner.tryConsumeAny("OF", "IN")) {
            qualifiers.add(scanner.consume(CobolTokenType.WORD).text)
        }
        val subscripts = mutableListOf<ExprIr>()
        var refMod: RefModIr? = null
        if (scanner.tryConsume("(")) {
            val first = parseSubscriptExpr()
            if (scanner.tryConsume(":")) {
                refMod = parseRefModTail(first)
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
                    refMod = parseRefModTail(start)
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

    private fun parseRefModTail(start: ExprIr): RefModIr {
        val len = if (scanner.isSymbol(")")) null else arithParser.parseExpression(scanner, Unit)
        scanner.consume(")")
        return RefModIr(start, len)
    }

    private fun parseSubscriptExpr(): ExprIr {
        val base = parseAtomExpr()
        if (base is ExprIr.Ref && (scanner.isSymbol("+") || scanner.isSymbol("-"))) {
            val opTok = scanner.current
            val nextTok = scanner.lookAhead(1)
            // Relative indexing in COBOL uses a spaced operator (`INDEX1 + 2`);
            // a sign glued to digits (`+3`) is the next space-separated subscript.
            if (nextTok.pos > opTok.pos + 1) {
                val op = if (scanner.consume().text == "-") BinaryOpIr.SUB else BinaryOpIr.ADD
                val rhs = parseAtomExpr()
                return ExprIr.Binary(op, base, rhs)
            }
        }
        return base
    }
}

internal fun Scanner<CobolTokenType>.isWord(word: String): Boolean =
    current.type == CobolTokenType.WORD && current.text == word

internal fun Scanner<CobolTokenType>.isWordIn(words: Set<String>): Boolean =
    current.type == CobolTokenType.WORD && current.text in words

internal fun Scanner<CobolTokenType>.isWordIn(vararg words: String): Boolean =
    current.type == CobolTokenType.WORD && current.text in words

internal fun Scanner<CobolTokenType>.tryConsumeAny(vararg words: String): Boolean {
    for (w in words) {
        if (tryConsume(w)) return true
    }
    return false
}

internal fun Scanner<CobolTokenType>.isSymbol(sym: String): Boolean =
    current.type == CobolTokenType.SYMBOL && current.text == sym

internal fun tryParseLiteral(scanner: Scanner<CobolTokenType>): LiteralIr? {
    val tok = scanner.current
    return when {
        tok.type == CobolTokenType.STRING -> {
            scanner.consume()
            LiteralIr.StringLit(unquoteCobol(tok.text))
        }
        tok.type == CobolTokenType.NUMBER -> {
            scanner.consume()
            LiteralIr.NumberLit(tok.text)
        }
        tok.text == "+" || tok.text == "-" -> {
            val sign = scanner.consume().text
            val num = scanner.consume().text
            LiteralIr.NumberLit(sign + num)
        }
        tok.type == CobolTokenType.WORD && tok.text == "ALL" -> {
            scanner.consume()
            when (val inner = tryParseLiteral(scanner)) {
                is LiteralIr.StringLit -> LiteralIr.AllLit(inner.text)
                else -> inner ?: throw scanner.exception("Expected literal after ALL")
            }
        }
        tok.type == CobolTokenType.WORD && parseFigurative(tok.text) != null -> {
            scanner.consume()
            LiteralIr.Figurative(requireNotNull(parseFigurative(tok.text)))
        }
        tok.type == CobolTokenType.WORD && tok.text.all(Char::isDigit) -> {
            scanner.consume()
            LiteralIr.NumberLit(tok.text)
        }
        else -> null
    }
}

internal fun unquoteCobol(quoted: String): String {
    val quote = quoted.first()
    val inner = quoted.substring(1, quoted.length - 1)
    return inner.replace("$quote$quote", "$quote")
}

internal fun parseFigurative(name: String): FigurativeIr? = when (name) {
    "SPACE", "SPACES" -> FigurativeIr.SPACES
    "ZERO", "ZEROS", "ZEROES" -> FigurativeIr.ZEROS
    "QUOTE", "QUOTES" -> FigurativeIr.QUOTES
    "LOW-VALUE", "LOW-VALUES" -> FigurativeIr.LOW_VALUES
    "HIGH-VALUE", "HIGH-VALUES" -> FigurativeIr.HIGH_VALUES
    else -> null
}
