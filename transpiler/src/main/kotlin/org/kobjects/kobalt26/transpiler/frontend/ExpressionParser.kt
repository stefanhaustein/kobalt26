package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.kobalt26.transpiler.ir.BinaryOpIr
import org.kobjects.kobalt26.transpiler.ir.BuiltinClassIr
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
    private data class RelationContext(
        val subject: ExprIr,
        val op: BinaryOpIr,
    )

    private var conditionNames: Set<String> = emptySet()
    private var classNames: Set<String> = emptySet()
    private var decimalPointIsComma: Boolean = false
    private var lastRel: RelationContext? = null

    fun configure(
        conditionNames: Set<String>,
        classNames: Set<String>,
        decimalPointIsComma: Boolean = false,
    ) {
        this.conditionNames = conditionNames
        this.classNames = classNames
        this.decimalPointIsComma = decimalPointIsComma
    }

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
                "**" -> BinaryOpIr.POW
                else -> error("Unexpected arithmetic operator '$op'")
            }
            ExprIr.Binary(binOp, left, right)
        },
        Operator.Infix(1, "+", "-"),
        Operator.Infix(2, "*", "/"),
        Operator.Infix(3, "**"),
        Operator.Prefix(4, "+", "-"),
    )

    fun parseExpr(): ExprIr {
        val saved = lastRel
        lastRel = null
        return try {
            parseOrExpr(inParens = false)
        } finally {
            lastRel = saved
        }
    }

    private fun parseParenExpr(): ExprIr {
        val saved = lastRel
        val inner = parseOrExpr(inParens = true)
        if (!isBooleanExpr(inner)) {
            lastRel = saved
        }
        return inner
    }

    private fun parseOrExpr(inParens: Boolean): ExprIr {
        var left = parseAndExpr(inParens)
        if (scanner.isWord("OR")) {
            left = expandIfAbbrevObject(left)
            while (scanner.tryConsume("OR")) {
                left = ExprIr.Binary(BinaryOpIr.OR, left, parseAndExpr(inParens = false))
            }
        }
        return left
    }

    private fun parseAndExpr(inParens: Boolean): ExprIr {
        var left = parseNotExpr(inParens)
        if (scanner.isWord("AND")) {
            left = expandIfAbbrevObject(left)
            while (scanner.tryConsume("AND")) {
                left = ExprIr.Binary(BinaryOpIr.AND, left, parseNotExpr(inParens = false))
            }
        }
        return left
    }

    private fun parseNotExpr(inParens: Boolean): ExprIr {
        val rel = lastRel
        if (rel != null) {
            val abbrevOp = tryParseLeadingRelationalOp()
            if (abbrevOp != null) {
                val right = arithParser.parseExpression(scanner, Unit)
                lastRel = RelationContext(rel.subject, abbrevOp)
                return ExprIr.Binary(abbrevOp, rel.subject, right)
            }
        }
        if (scanner.tryConsume("NOT")) {
            return ExprIr.Unary(UnaryOpIr.NOT, parseNotExpr(inParens = false))
        }
        return parseComparisonExpr(inParens)
    }

    private fun parseComparisonExpr(inParens: Boolean): ExprIr {
        val left = arithParser.parseExpression(scanner, Unit)
        tryParsePostfixCondition(left)?.let { return it }
        if (isBooleanExpr(left)) {
            if (left is ExprIr.Ref || left is ExprIr.BoolLit) {
                lastRel = null
            }
            return left
        }
        return if (inParens) left else expandIfAbbrevObject(left)
    }

    private fun expandIfAbbrevObject(expr: ExprIr): ExprIr {
        val rel = lastRel ?: return expr
        if (isBooleanExpr(expr)) return expr
        return ExprIr.Binary(rel.op, rel.subject, expr)
    }

    internal fun isBooleanExpr(expr: ExprIr): Boolean = when (expr) {
        is ExprIr.BoolLit,
        is ExprIr.ClassTest,
        is ExprIr.UserClassTest,
        -> true
        is ExprIr.Unary -> expr.op == UnaryOpIr.NOT
        is ExprIr.Binary -> expr.op.isComparison
            || expr.op == BinaryOpIr.AND
            || expr.op == BinaryOpIr.OR
        is ExprIr.Ref -> expr.ref.name in conditionNames
        is LiteralIr -> false
    }

    private fun tryParseLeadingRelationalOp(): BinaryOpIr? {
        if (scanner.isWord("IS")) {
            scanner.consume("IS")
            val negated = scanner.tryConsume("NOT")
            val base = tryParseBaseRelationalOp()
                ?: throw scanner.exception(
                    "Expected relational operator after IS, got '${scanner.current.text}'"
                )
            return if (negated) negateRelationalOp(base) else base
        }
        if (scanner.isWord("NOT") && looksLikeRelationalAfterNot()) {
            scanner.consume("NOT")
            val base = requireNotNull(tryParseBaseRelationalOp())
            return negateRelationalOp(base)
        }
        return tryParseBaseRelationalOp()
    }

    private fun tryParsePostfixCondition(left: ExprIr): ExprIr? {
        val hadIs = scanner.tryConsume("IS")
        val negated = if (scanner.isWord("NOT") && (hadIs || looksLikeConditionAfterNot())) {
            scanner.consume("NOT")
            true
        } else {
            false
        }
        tryParseBaseRelationalOp()?.let { baseOp ->
            val op = if (negated) negateRelationalOp(baseOp) else baseOp
            val right = arithParser.parseExpression(scanner, Unit)
            lastRel = RelationContext(left, op)
            return ExprIr.Binary(op, left, right)
        }
        tryParseSignOp(negated)?.let { op ->
            lastRel = null
            return ExprIr.Binary(op, left, LiteralIr.NumberLit("0"))
        }
        tryParseBuiltinClass()?.let { kind ->
            lastRel = null
            val test: ExprIr = ExprIr.ClassTest(left, kind)
            return if (negated) ExprIr.Unary(UnaryOpIr.NOT, test) else test
        }
        if (scanner.current.type == CobolTokenType.WORD && scanner.current.text in classNames) {
            val clsName = scanner.consume().text
            lastRel = null
            val test: ExprIr = ExprIr.UserClassTest(left, clsName)
            return if (negated) ExprIr.Unary(UnaryOpIr.NOT, test) else test
        }
        if (hadIs) {
            throw scanner.exception(
                "Expected condition after IS, got '${scanner.current.text}'"
            )
        }
        return null
    }

    private fun tryParseBaseRelationalOp(): BinaryOpIr? = when {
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
        else -> null
    }

    private fun negateRelationalOp(op: BinaryOpIr): BinaryOpIr = when (op) {
        BinaryOpIr.EQ -> BinaryOpIr.NEQ
        BinaryOpIr.NEQ -> BinaryOpIr.EQ
        BinaryOpIr.LT -> BinaryOpIr.GE
        BinaryOpIr.LE -> BinaryOpIr.GT
        BinaryOpIr.GT -> BinaryOpIr.LE
        BinaryOpIr.GE -> BinaryOpIr.LT
        else -> op
    }

    private fun tryParseSignOp(negated: Boolean): BinaryOpIr? = when {
        scanner.tryConsume("POSITIVE") -> if (negated) BinaryOpIr.LE else BinaryOpIr.GT
        scanner.tryConsume("NEGATIVE") -> if (negated) BinaryOpIr.GE else BinaryOpIr.LT
        scanner.tryConsumeAny("ZERO", "ZEROS", "ZEROES") ->
            if (negated) BinaryOpIr.NEQ else BinaryOpIr.EQ
        else -> null
    }

    private fun tryParseBuiltinClass(): BuiltinClassIr? = when {
        scanner.tryConsume("NUMERIC") -> BuiltinClassIr.NUMERIC
        scanner.tryConsume("ALPHABETIC") -> BuiltinClassIr.ALPHABETIC
        scanner.tryConsume("ALPHABETIC-LOWER") -> BuiltinClassIr.ALPHABETIC_LOWER
        scanner.tryConsume("ALPHABETIC-UPPER") -> BuiltinClassIr.ALPHABETIC_UPPER
        else -> null
    }

    private fun looksLikeRelationalAfterNot(): Boolean =
        scanner.lookAhead(1).text in RELATIONAL_LEADERS

    private fun looksLikeConditionAfterNot(): Boolean {
        val next = scanner.lookAhead(1)
        val text = next.text
        if (text in RELATIONAL_LEADERS) return true
        return next.type == CobolTokenType.WORD
            && (text in SIGN_KEYWORDS || text in BUILTIN_CLASS_KEYWORDS || text in classNames)
    }

    private fun parsePrimaryExpr(s: Scanner<CobolTokenType>): ExprIr {
        if (s.tryConsume("(")) {
            val inner = parseParenExpr()
            s.consume(")")
            return inner
        }
        return parseAtomExpr()
    }

    fun parseAtomExpr(): ExprIr {
        tryParseLiteral(scanner, decimalPointIsComma)?.let { return it }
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
            if (hasColonAtTopLevel()) {
                val start = arithParser.parseExpression(scanner, Unit)
                scanner.consume(":")
                refMod = parseRefModTail(start)
            } else {
                subscripts.add(parseSubscriptExpr())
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

    private fun hasColonAtTopLevel(): Boolean {
        var depth = 0
        var k = 0
        while (true) {
            val tok = scanner.lookAhead(k)
            if (tok.type == CobolTokenType.EOF) return false
            if (tok.type == CobolTokenType.SYMBOL) {
                when (tok.text) {
                    "(" -> depth++
                    ")" -> if (depth == 0) return false else depth--
                    ":" -> if (depth == 0) return true
                }
            }
            k++
        }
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

    companion object {
        private val RELATIONAL_LEADERS = setOf(
            "=", "<>", "<", "<=", ">", ">=", "EQUAL", "GREATER", "LESS",
        )
        private val SIGN_KEYWORDS = setOf("POSITIVE", "NEGATIVE", "ZERO", "ZEROS", "ZEROES")
        private val BUILTIN_CLASS_KEYWORDS = setOf(
            "NUMERIC", "ALPHABETIC", "ALPHABETIC-LOWER", "ALPHABETIC-UPPER",
        )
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

internal fun tryParseLiteral(
    scanner: Scanner<CobolTokenType>,
    decimalPointIsComma: Boolean = false,
): LiteralIr? {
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
        decimalPointIsComma && isLeadingCommaDecimal(scanner) -> {
            LiteralIr.NumberLit(parseUnsignedNumericLiteral(scanner, decimalPointIsComma))
        }
        tok.text == "+" || tok.text == "-" -> {
            val sign = scanner.consume().text
            val unsigned = parseUnsignedNumericLiteral(scanner, decimalPointIsComma)
            LiteralIr.NumberLit(sign + unsigned)
        }
        tok.type == CobolTokenType.WORD && tok.text == "ALL" -> {
            scanner.consume()
            when (val inner = tryParseLiteral(scanner, decimalPointIsComma)) {
                is LiteralIr.StringLit -> LiteralIr.AllLit(inner.text)
                else -> inner ?: throw scanner.exception("Expected literal after ALL")
            }
        }
        tok.type == CobolTokenType.WORD && parseFigurative(tok.text) != null -> {
            scanner.consume()
            LiteralIr.Figurative(requireNotNull(parseFigurative(tok.text)))
        }
        tok.type == CobolTokenType.WORD && tok.text.all(Char::isDigit) -> {
            LiteralIr.NumberLit(parseUnsignedNumericLiteral(scanner, decimalPointIsComma))
        }
        else -> null
    }
}

private fun isLeadingCommaDecimal(scanner: Scanner<CobolTokenType>): Boolean {
    val tok = scanner.current
    if (tok.type != CobolTokenType.SYMBOL || tok.text != ",") return false
    val next = scanner.lookAhead(1)
    return next.pos == tok.pos + 1
        && next.type == CobolTokenType.WORD
        && next.text.all(Char::isDigit)
}

private fun parseUnsignedNumericLiteral(
    scanner: Scanner<CobolTokenType>,
    decimalPointIsComma: Boolean,
): String {
    if (decimalPointIsComma && isLeadingCommaDecimal(scanner)) {
        scanner.consume()
        return ".${scanner.consume().text}"
    }
    val num = scanner.consume()
    if (decimalPointIsComma && num.type == CobolTokenType.WORD && num.text.all(Char::isDigit)) {
        val comma = scanner.current
        if (comma.type == CobolTokenType.SYMBOL && comma.text == ","
            && comma.pos == num.pos + num.text.length
        ) {
            val frac = scanner.lookAhead(1)
            if (frac.pos == comma.pos + 1
                && frac.type == CobolTokenType.WORD
                && frac.text.all(Char::isDigit)
            ) {
                scanner.consume()
                scanner.consume()
                return "${num.text}.${frac.text}"
            }
        }
    }
    return num.text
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
