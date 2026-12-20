package kobalt26.transpiler.frontend

import kobalt26.transpiler.ir.ArithTargetIr
import kobalt26.transpiler.ir.ExprIr
import kobalt26.transpiler.ir.StatementIr

internal class ArithmeticStatementParser(
    private val proc: ProcedureDivisionParser,
) {
    private val scanner get() = proc.scanner
    private val expr get() = proc.expr
    private var insideSizeErrorClause = false

    private data class ArithTail(
        val inPlaceTargets: List<ArithTargetIr> = emptyList(),
        val givingOperand: ExprIr? = null,
        val givingTargets: List<ArithTargetIr> = emptyList(),
    )

    fun parseAdd(): StatementIr {
        scanner.consume("ADD")
        if (scanner.tryConsume("CORRESPONDING") || scanner.tryConsume("CORR")) {
            val source = expr.parseFieldRef()
            scanner.consume("TO")
            val target = expr.parseFieldRef()
            val rounded = scanner.tryConsume("ROUNDED")
            val (onErr, notOnErr) = parseSizeErrorClauses("END-ADD")
            scanner.tryConsume("END-ADD")
            return StatementIr.AddCorresponding(source, target, rounded, onErr, notOnErr)
        }
        val sources = mutableListOf<ExprIr>()
        while (!scanner.eof && !scanner.isWord("TO") && !scanner.isWord("GIVING")) {
            sources.add(expr.parseAtomExpr())
        }
        val tail = when {
            scanner.tryConsume("TO") ->
                parseGivingOrInPlace("ADD TO", "ON", "SIZE", "NOT", "END-ADD")
            scanner.tryConsume("GIVING") ->
                ArithTail(givingTargets = parseArithTargets("ON", "SIZE", "NOT", "END-ADD"))
            else -> throw scanner.exception("Expected TO or GIVING in ADD")
        }
        val (onErr, notOnErr) = parseSizeErrorClauses("END-ADD")
        scanner.tryConsume("END-ADD")
        return StatementIr.Add(
            sources, tail.inPlaceTargets, tail.givingOperand, tail.givingTargets, onErr, notOnErr,
        )
    }

    fun parseSubtract(): StatementIr {
        scanner.consume("SUBTRACT")
        if (scanner.tryConsume("CORRESPONDING") || scanner.tryConsume("CORR")) {
            val source = expr.parseFieldRef()
            scanner.consume("FROM")
            val target = expr.parseFieldRef()
            val rounded = scanner.tryConsume("ROUNDED")
            val (onErr, notOnErr) = parseSizeErrorClauses("END-SUBTRACT")
            scanner.tryConsume("END-SUBTRACT")
            return StatementIr.SubtractCorresponding(source, target, rounded, onErr, notOnErr)
        }
        val sources = mutableListOf<ExprIr>()
        while (!scanner.eof && !scanner.isWord("FROM")) {
            sources.add(expr.parseAtomExpr())
        }
        scanner.consume("FROM")
        val tail = parseGivingOrInPlace("SUBTRACT FROM", "ON", "SIZE", "NOT", "END-SUBTRACT")
        val (onErr, notOnErr) = parseSizeErrorClauses("END-SUBTRACT")
        scanner.tryConsume("END-SUBTRACT")
        return StatementIr.Subtract(
            sources, tail.inPlaceTargets, tail.givingOperand, tail.givingTargets, onErr, notOnErr,
        )
    }

    fun parseMultiply(): StatementIr.Multiply {
        scanner.consume("MULTIPLY")
        val source = expr.parseAtomExpr()
        scanner.consume("BY")
        val tail = parseGivingOrInPlace("MULTIPLY BY", "ON", "SIZE", "NOT", "END-MULTIPLY")
        val (onErr, notOnErr) = parseSizeErrorClauses("END-MULTIPLY")
        scanner.tryConsume("END-MULTIPLY")
        return StatementIr.Multiply(
            source, tail.inPlaceTargets, tail.givingOperand, tail.givingTargets, onErr, notOnErr,
        )
    }

    fun parseDivide(): StatementIr.Divide {
        scanner.consume("DIVIDE")
        val first = expr.parseAtomExpr()
        val isBy = when {
            scanner.tryConsume("INTO") -> false
            scanner.tryConsume("BY") -> true
            else -> throw scanner.exception("Expected INTO or BY in DIVIDE")
        }
        val tail = parseGivingOrInPlace(
            "DIVIDE INTO", "REMAINDER", "ON", "SIZE", "NOT", "END-DIVIDE",
        )
        val remainder = if (scanner.tryConsume("REMAINDER")) expr.parseFieldRef() else null
        val (onErr, notOnErr) = parseSizeErrorClauses("END-DIVIDE")
        scanner.tryConsume("END-DIVIDE")
        return StatementIr.Divide(
            first = first,
            secondTargets = tail.inPlaceTargets,
            secondOperand = tail.givingOperand,
            isBy = isBy,
            giving = tail.givingTargets,
            remainder = remainder,
            onSizeError = onErr,
            notOnSizeError = notOnErr,
        )
    }

    fun parseCompute(): StatementIr.Compute {
        scanner.consume("COMPUTE")
        val targets = mutableListOf<ArithTargetIr>()
        while (!scanner.eof && !scanner.isSymbol("=")) {
            val ref = expr.parseFieldRef()
            val rounded = scanner.tryConsume("ROUNDED")
            targets.add(ArithTargetIr(ref, rounded))
        }
        scanner.consume("=")
        val expression = expr.parseExpr()
        val (onErr, notOnErr) = parseSizeErrorClauses("END-COMPUTE")
        scanner.tryConsume("END-COMPUTE")
        return StatementIr.Compute(targets, expression, onErr, notOnErr)
    }

    private fun parseArithTargets(vararg stopWords: String): List<ArithTargetIr> =
        proc.parseOperandList(*stopWords) {
            val ref = expr.parseFieldRef()
            ArithTargetIr(ref, scanner.tryConsume("ROUNDED"))
        }

    private fun parseGivingOrInPlace(targetLabel: String, vararg stopWords: String): ArithTail {
        val first = expr.parseAtomExpr()
        val firstRounded = scanner.tryConsume("ROUNDED")
        return if (scanner.tryConsume("GIVING")) {
            ArithTail(givingOperand = first, givingTargets = parseArithTargets(*stopWords))
        } else {
            val firstRef = (first as? ExprIr.Ref)?.ref
                ?: throw scanner.exception("$targetLabel target must be a data item")
            ArithTail(
                inPlaceTargets = listOf(ArithTargetIr(firstRef, firstRounded)) +
                    parseArithTargets(*stopWords),
            )
        }
    }

    private fun parseSizeErrorClauses(
        endKeyword: String,
    ): Pair<List<StatementIr>, List<StatementIr>> {
        var onErr = emptyList<StatementIr>()
        var notOnErr = emptyList<StatementIr>()
        val stopSet = arrayOf(
            endKeyword, "NOT", "ELSE", "WHEN",
            "END-ADD", "END-SUBTRACT", "END-MULTIPLY", "END-DIVIDE", "END-COMPUTE",
            "END-IF", "END-EVALUATE", "END-PERFORM", "END-READ",
            "END-STRING", "END-UNSTRING", "END-SEARCH",
        )
        while (!scanner.eof && !scanner.isSymbol(".")) {
            if (scanner.isWord("ON") || scanner.isWord("SIZE")) {
                scanner.tryConsume("ON")
                if (scanner.tryConsume("SIZE")) {
                    scanner.consume("ERROR")
                    val prev = insideSizeErrorClause
                    insideSizeErrorClause = true
                    onErr = proc.parseStatementsUntil(*stopSet)
                    insideSizeErrorClause = prev
                    continue
                }
            }
            if ((!insideSizeErrorClause || onErr.isNotEmpty())
                && scanner.isWord("NOT")
                && (scanner.lookAhead(1).text == "ON" || scanner.lookAhead(1).text == "SIZE")
            ) {
                scanner.consume("NOT")
                scanner.tryConsume("ON")
                scanner.consume("SIZE")
                scanner.consume("ERROR")
                val prev = insideSizeErrorClause
                insideSizeErrorClause = true
                notOnErr = proc.parseStatementsUntil(*stopSet)
                insideSizeErrorClause = prev
                continue
            }
            break
        }
        return onErr to notOnErr
    }
}
