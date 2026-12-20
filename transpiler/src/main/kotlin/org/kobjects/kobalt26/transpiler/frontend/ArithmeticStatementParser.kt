package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.kobalt26.transpiler.ir.ArithTargetIr
import org.kobjects.kobalt26.transpiler.ir.ArithVerbIr
import org.kobjects.kobalt26.transpiler.ir.ExprIr
import org.kobjects.kobalt26.transpiler.ir.HandlerPairIr
import org.kobjects.kobalt26.transpiler.ir.StatementIr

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
        if (scanner.tryConsumeAny("CORRESPONDING", "CORR")) {
            return parseCorresponding(ArithVerbIr.ADD, "TO", "END-ADD")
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
        val sizeError = parseSizeErrorClauses("END-ADD")
        scanner.tryConsume("END-ADD")
        return StatementIr.Arithmetic(
            verb = ArithVerbIr.ADD,
            sources = sources,
            inPlaceTargets = tail.inPlaceTargets,
            givingOperand = tail.givingOperand,
            givingTargets = tail.givingTargets,
            sizeError = sizeError,
        )
    }

    fun parseSubtract(): StatementIr {
        scanner.consume("SUBTRACT")
        if (scanner.tryConsumeAny("CORRESPONDING", "CORR")) {
            return parseCorresponding(ArithVerbIr.SUBTRACT, "FROM", "END-SUBTRACT")
        }
        val sources = mutableListOf<ExprIr>()
        while (!scanner.eof && !scanner.isWord("FROM")) {
            sources.add(expr.parseAtomExpr())
        }
        scanner.consume("FROM")
        val tail = parseGivingOrInPlace("SUBTRACT FROM", "ON", "SIZE", "NOT", "END-SUBTRACT")
        val sizeError = parseSizeErrorClauses("END-SUBTRACT")
        scanner.tryConsume("END-SUBTRACT")
        return StatementIr.Arithmetic(
            verb = ArithVerbIr.SUBTRACT,
            sources = sources,
            inPlaceTargets = tail.inPlaceTargets,
            givingOperand = tail.givingOperand,
            givingTargets = tail.givingTargets,
            sizeError = sizeError,
        )
    }

    fun parseMultiply(): StatementIr.Arithmetic {
        scanner.consume("MULTIPLY")
        val source = expr.parseAtomExpr()
        scanner.consume("BY")
        val tail = parseGivingOrInPlace("MULTIPLY BY", "ON", "SIZE", "NOT", "END-MULTIPLY")
        val sizeError = parseSizeErrorClauses("END-MULTIPLY")
        scanner.tryConsume("END-MULTIPLY")
        return StatementIr.Arithmetic(
            verb = ArithVerbIr.MULTIPLY,
            sources = listOf(source),
            inPlaceTargets = tail.inPlaceTargets,
            givingOperand = tail.givingOperand,
            givingTargets = tail.givingTargets,
            sizeError = sizeError,
        )
    }

    fun parseDivide(): StatementIr.Arithmetic {
        scanner.consume("DIVIDE")
        val first = expr.parseAtomExpr()
        val verb = when {
            scanner.tryConsume("INTO") -> ArithVerbIr.DIVIDE_INTO
            scanner.tryConsume("BY") -> ArithVerbIr.DIVIDE_BY
            else -> throw scanner.exception("Expected INTO or BY in DIVIDE")
        }
        val tail = parseGivingOrInPlace(
            "DIVIDE INTO", "REMAINDER", "ON", "SIZE", "NOT", "END-DIVIDE",
        )
        val remainder = if (scanner.tryConsume("REMAINDER")) expr.parseFieldRef() else null
        val sizeError = parseSizeErrorClauses("END-DIVIDE")
        scanner.tryConsume("END-DIVIDE")
        return StatementIr.Arithmetic(
            verb = verb,
            sources = listOf(first),
            inPlaceTargets = tail.inPlaceTargets,
            givingOperand = tail.givingOperand,
            givingTargets = tail.givingTargets,
            remainder = remainder,
            sizeError = sizeError,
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
        val sizeError = parseSizeErrorClauses("END-COMPUTE")
        scanner.tryConsume("END-COMPUTE")
        return StatementIr.Compute(targets, expression, sizeError)
    }

    private fun parseCorresponding(
        verb: ArithVerbIr,
        prep: String,
        endKeyword: String,
    ): StatementIr.ArithCorresponding {
        val source = expr.parseFieldRef()
        scanner.consume(prep)
        val target = expr.parseFieldRef()
        val rounded = scanner.tryConsume("ROUNDED")
        val sizeError = parseSizeErrorClauses(endKeyword)
        scanner.tryConsume(endKeyword)
        return StatementIr.ArithCorresponding(verb, source, target, rounded, sizeError)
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

    private fun parseSizeErrorClauses(endKeyword: String): HandlerPairIr {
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
        return HandlerPairIr(onErr, notOnErr)
    }
}
