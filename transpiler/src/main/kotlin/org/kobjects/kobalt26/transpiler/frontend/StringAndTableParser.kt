package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.kobalt26.transpiler.ir.ExprIr
import org.kobjects.kobalt26.transpiler.ir.FieldRefIr
import org.kobjects.kobalt26.transpiler.ir.InspectConvertIr
import org.kobjects.kobalt26.transpiler.ir.InspectModeIr
import org.kobjects.kobalt26.transpiler.ir.InspectReplaceIr
import org.kobjects.kobalt26.transpiler.ir.InspectTallyIr
import org.kobjects.kobalt26.transpiler.ir.StatementIr
import org.kobjects.kobalt26.transpiler.ir.StringPartIr
import org.kobjects.kobalt26.transpiler.ir.UnstringDelimIr
import org.kobjects.kobalt26.transpiler.ir.WhenBranchIr

internal class StringAndTableParser(
    private val proc: ProcedureDivisionParser,
) {
    private val scanner get() = proc.scanner
    private val expr get() = proc.expr

    fun parseString(): StatementIr.StringStmt {
        scanner.consume("STRING")
        val parts = mutableListOf<StringPartIr>()
        while (!scanner.eof && !scanner.isWord("INTO")) {
            val values = mutableListOf<ExprIr>()
            while (!scanner.eof && !scanner.isWord("DELIMITED") && !scanner.isWord("INTO")) {
                values.add(expr.parseAtomExpr())
            }
            var delim: ExprIr? = null
            if (scanner.tryConsume("DELIMITED")) {
                scanner.tryConsume("BY")
                delim = if (scanner.tryConsume("SIZE")) null else expr.parseAtomExpr()
            }
            for (v in values) {
                parts.add(StringPartIr(v, delim))
            }
        }
        scanner.consume("INTO")
        val into = expr.parseFieldRef()
        val pointer = if (scanner.tryConsume("WITH") || scanner.isWord("POINTER")) {
            scanner.consume("POINTER")
            expr.parseFieldRef()
        } else {
            null
        }
        val overflow = proc.parseConditionalPair("ON", "OVERFLOW", "END-STRING")
        scanner.tryConsume("END-STRING")
        return StatementIr.StringStmt(parts, into, pointer, overflow)
    }

    fun parseUnstring(): StatementIr.UnstringStmt {
        scanner.consume("UNSTRING")
        val source = expr.parseAtomExpr()
        val delimiters = mutableListOf<UnstringDelimIr>()
        if (scanner.tryConsume("DELIMITED")) {
            scanner.tryConsume("BY")
            do {
                val all = scanner.tryConsume("ALL")
                val delimVal = expr.parseAtomExpr()
                delimiters.add(UnstringDelimIr(delimVal, all))
            } while (scanner.tryConsume("OR"))
        }
        scanner.consume("INTO")
        val into = proc.parseOperandList("WITH", "POINTER", "TALLYING", "ON", "OVERFLOW", "NOT") {
            expr.parseFieldRef()
        }
        var pointer: FieldRefIr? = null
        var tallying: FieldRefIr? = null
        while (!scanner.eof && !scanner.isSymbol(".")) {
            when {
                scanner.tryConsume("WITH") || scanner.isWord("POINTER") -> {
                    scanner.consume("POINTER")
                    pointer = expr.parseFieldRef()
                }
                scanner.tryConsume("TALLYING") -> {
                    scanner.tryConsume("IN")
                    tallying = expr.parseFieldRef()
                }
                else -> break
            }
        }
        val overflow = proc.parseConditionalPair("ON", "OVERFLOW", "END-UNSTRING")
        scanner.tryConsume("END-UNSTRING")
        return StatementIr.UnstringStmt(source, delimiters, into, pointer, tallying, overflow)
    }

    fun parseInspect(): StatementIr.InspectStmt {
        scanner.consume("INSPECT")
        val target = expr.parseFieldRef()
        val tallying = mutableListOf<InspectTallyIr>()
        val replacing = mutableListOf<InspectReplaceIr>()
        var converting: InspectConvertIr? = null

        fun parseBeforeAfter(): Pair<ExprIr?, ExprIr?> {
            var before: ExprIr? = null
            var after: ExprIr? = null
            while (scanner.isWord("BEFORE") || scanner.isWord("AFTER")) {
                if (scanner.tryConsume("BEFORE")) {
                    scanner.tryConsume("INITIAL")
                    before = expr.parseAtomExpr()
                } else if (scanner.tryConsume("AFTER")) {
                    scanner.tryConsume("INITIAL")
                    after = expr.parseAtomExpr()
                }
            }
            return before to after
        }

        if (scanner.tryConsume("TALLYING")) {
            while (!proc.isAtOperandEnd("REPLACING", "CONVERTING")) {
                val counter = expr.parseFieldRef()
                scanner.consume("FOR")
                while (!proc.isAtOperandEnd("REPLACING", "CONVERTING")
                    && peekInspectMode() != null
                ) {
                    val mode = parseInspectMode()
                    val pattern =
                        if (mode == InspectModeIr.CHARACTERS) null else expr.parseAtomExpr()
                    val (before, after) = parseBeforeAfter()
                    tallying.add(InspectTallyIr(counter, mode, pattern, before, after))
                }
            }
        }
        if (scanner.tryConsume("REPLACING")) {
            while (!proc.isAtOperandEnd() && peekInspectMode() != null) {
                val mode = parseInspectMode()
                val pattern = if (mode == InspectModeIr.CHARACTERS) null else expr.parseAtomExpr()
                scanner.consume("BY")
                val by = expr.parseAtomExpr()
                val (before, after) = parseBeforeAfter()
                replacing.add(InspectReplaceIr(mode, pattern, by, before, after))
            }
        }
        if (scanner.tryConsume("CONVERTING")) {
            val from = expr.parseAtomExpr()
            scanner.consume("TO")
            val to = expr.parseAtomExpr()
            val (before, after) = parseBeforeAfter()
            converting = InspectConvertIr(from, to, before, after)
        }
        return StatementIr.InspectStmt(target, tallying, replacing, converting)
    }

    fun parseSearch(): StatementIr.Search {
        scanner.consume("SEARCH")
        val table = expr.parseFieldRef()
        val varying = if (scanner.tryConsume("VARYING")) expr.parseFieldRef() else null
        var atEnd = emptyList<StatementIr>()
        if (scanner.isWord("AT") || scanner.isWord("END")) {
            scanner.tryConsume("AT")
            if (scanner.tryConsume("END")) {
                atEnd = proc.parseStatementsUntil("WHEN", "END-SEARCH")
            }
        }
        val branches = mutableListOf<WhenBranchIr>()
        while (scanner.tryConsume("WHEN")) {
            val cond = expr.parseExpr()
            val body = proc.parseStatementsUntil("WHEN", "END-SEARCH")
            branches.add(WhenBranchIr(cond, body))
        }
        scanner.tryConsume("END-SEARCH")
        return StatementIr.Search(
            table = table,
            varying = varying,
            atEnd = atEnd,
            whenBranches = branches,
        )
    }

    private fun peekInspectMode(): InspectModeIr? {
        if (scanner.current.type != CobolTokenType.WORD) return null
        return when (scanner.current.text) {
            "CHARACTERS" -> InspectModeIr.CHARACTERS
            "ALL" -> InspectModeIr.ALL
            "LEADING" -> InspectModeIr.LEADING
            "FIRST" -> InspectModeIr.FIRST
            else -> null
        }
    }

    private fun parseInspectMode(): InspectModeIr {
        val mode = requireNotNull(peekInspectMode())
        scanner.consume()
        return mode
    }
}
