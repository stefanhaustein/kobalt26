package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.kobalt26.transpiler.ir.OpenModeIr
import org.kobjects.kobalt26.transpiler.ir.StatementIr

internal class FileIoParser(
    private val proc: ProcedureDivisionParser,
) {
    private val scanner get() = proc.scanner
    private val expr get() = proc.expr

    fun parseOpen(): StatementIr.Open {
        scanner.consume("OPEN")
        val entries = proc.parseOperandList {
            val mode = when {
                scanner.tryConsume("INPUT") -> OpenModeIr.INPUT
                scanner.tryConsume("OUTPUT") -> OpenModeIr.OUTPUT
                scanner.tryConsume("EXTEND") -> OpenModeIr.EXTEND
                else -> throw scanner.exception("Expected INPUT, OUTPUT, or EXTEND in OPEN")
            }
            val names = proc.parseOperandList("INPUT", "OUTPUT", "EXTEND") {
                scanner.consume(CobolTokenType.WORD).text
            }
            mode to names
        }
        return StatementIr.Open(entries)
    }

    fun parseRead(): StatementIr.Read {
        scanner.consume("READ")
        val fileName = scanner.consume(CobolTokenType.WORD).text
        scanner.tryConsume("NEXT")
        scanner.tryConsume("RECORD")
        val into = if (scanner.tryConsume("INTO")) expr.parseFieldRef() else null
        val atEnd = proc.parseConditionalPair("AT", "END", "END-READ")
        scanner.tryConsume("END-READ")
        return StatementIr.Read(fileName, into, atEnd)
    }

    fun parseWrite(): StatementIr.Write {
        scanner.consume("WRITE")
        val record = expr.parseFieldRef()
        val from = if (scanner.tryConsume("FROM")) expr.parseAtomExpr() else null
        if (scanner.tryConsume("BEFORE") || scanner.tryConsume("AFTER")) {
            scanner.tryConsume("ADVANCING")
            if (!scanner.tryConsume("PAGE")) {
                expr.parseAtomExpr()
                scanner.tryConsume("LINE") || scanner.tryConsume("LINES")
            }
        }
        return StatementIr.Write(record, from)
    }

    fun parseClose(): StatementIr.Close {
        scanner.consume("CLOSE")
        val names = proc.parseOperandList { scanner.consume(CobolTokenType.WORD).text }
        return StatementIr.Close(names)
    }
}
