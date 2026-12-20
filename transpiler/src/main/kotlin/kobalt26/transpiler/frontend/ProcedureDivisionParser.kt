package kobalt26.transpiler.frontend

import kobalt26.transpiler.ir.ExprIr
import kobalt26.transpiler.ir.FieldRefIr
import kobalt26.transpiler.ir.ParagraphIr
import kobalt26.transpiler.ir.SentenceScope
import kobalt26.transpiler.ir.StatementIr
import kobalt26.transpiler.ir.VaryingIr
import kobalt26.transpiler.ir.WhenBranchIr
import org.kobjects.parsek.tokenizer.Scanner

internal class ProcedureDivisionParser(
    internal val scanner: Scanner<CobolTokenType>,
    internal val expr: ExpressionParser,
) {
    private val arith = ArithmeticStatementParser(this)
    private val stringAndTable = StringAndTableParser(this)
    private val fileIo = FileIoParser(this)

    fun parseProcedureDivision(): Pair<List<String>, List<ParagraphIr>> {
        scanner.consume("PROCEDURE")
        scanner.consume("DIVISION")
        val usingParams = mutableListOf<String>()
        if (scanner.tryConsume("USING")) {
            while (!scanner.eof && !scanner.isSymbol(".")) {
                scanner.tryConsume("BY")
                scanner.tryConsume("REFERENCE")
                usingParams.add(scanner.consume(CobolTokenType.WORD).text)
            }
        }
        scanner.consume(".")

        val paragraphs = mutableListOf<ParagraphIr>()
        while (!scanner.eof) {
            if (isSectionHeader()) {
                val secName = scanner.consume(CobolTokenType.WORD).text
                scanner.consume("SECTION")
                if (scanner.current.type == CobolTokenType.WORD
                    && scanner.current.text.all(Char::isDigit)
                ) {
                    scanner.consume()
                }
                scanner.consume(".")
                paragraphs.add(ParagraphIr(secName, parseParagraphBody(), isSection = true))
                continue
            }
            if (!isParagraphHeader()) {
                throw scanner.exception(
                    "Expected paragraph header, got '${scanner.current.text}'"
                )
            }
            val name = scanner.consume(CobolTokenType.WORD).text
            scanner.consume(".")
            paragraphs.add(ParagraphIr(name, parseParagraphBody()))
        }
        return usingParams to paragraphs
    }

    private fun parseParagraphBody(): List<StatementIr> {
        val result = mutableListOf<StatementIr>()
        while (!scanner.eof && !isSectionHeader() && !isParagraphHeader()) {
            if (scanner.tryConsume(".")) continue
            val sentence = mutableListOf<StatementIr>()
            while (!scanner.eof && !scanner.isSymbol(".")
                && !isSectionHeader() && !isParagraphHeader()
            ) {
                sentence.add(parseStatement())
            }
            scanner.tryConsume(".")
            if (sentence.isEmpty()) continue
            result.addAll(SentenceScope.wrapIfNeeded(sentence))
        }
        return result
    }

    private fun isSectionHeader(): Boolean {
        val curr = scanner.current
        if (curr.type != CobolTokenType.WORD) return false
        return scanner.lookAhead(1).text == "SECTION"
    }

    private fun isParagraphHeader(): Boolean {
        val curr = scanner.current
        if (curr.type != CobolTokenType.WORD) return false
        if (curr.text in STATEMENT_KEYWORDS) return false
        return scanner.lookAhead(1).text == "."
    }

    private fun isStatementBoundary(): Boolean {
        val tok = scanner.current
        return tok.type == CobolTokenType.WORD && tok.text in BOUNDARY_KEYWORDS
    }

    internal fun isAtOperandEnd(vararg stopWords: String): Boolean {
        if (scanner.eof || scanner.isSymbol(".") || isStatementBoundary()) return true
        return stopWords.isNotEmpty()
            && scanner.current.type == CobolTokenType.WORD
            && scanner.current.text in stopWords
    }

    internal inline fun <T> parseOperandList(
        vararg stopWords: String,
        atLeastOne: Boolean = false,
        parseElement: () -> T,
    ): List<T> {
        val items = mutableListOf<T>()
        if (atLeastOne) {
            items.add(parseElement())
        }
        while (!isAtOperandEnd(*stopWords)) {
            items.add(parseElement())
        }
        return items
    }

    internal fun parseConditionalPair(
        optionalLead: String,
        keyword: String,
        endKeyword: String,
    ): Pair<List<StatementIr>, List<StatementIr>> {
        var positive = emptyList<StatementIr>()
        var negative = emptyList<StatementIr>()
        while (!scanner.eof && !scanner.isSymbol(".")) {
            if (scanner.isWord(optionalLead) || scanner.isWord(keyword)) {
                if (scanner.isWord(optionalLead) && scanner.lookAhead(1).text != keyword) break
                scanner.tryConsume(optionalLead)
                scanner.consume(keyword)
                positive = parseStatementsUntil("NOT", endKeyword)
                continue
            }
            if (scanner.isWord("NOT")
                && (scanner.lookAhead(1).text == optionalLead
                    || scanner.lookAhead(1).text == keyword)
            ) {
                scanner.consume("NOT")
                scanner.tryConsume(optionalLead)
                scanner.consume(keyword)
                negative = parseStatementsUntil(endKeyword)
                continue
            }
            break
        }
        return positive to negative
    }

    internal fun parseStatementsUntil(vararg terminators: String): List<StatementIr> {
        val stmts = mutableListOf<StatementIr>()
        while (!scanner.eof && !scanner.isSymbol(".")
            && !isSectionHeader() && !isParagraphHeader()
        ) {
            if (scanner.current.type == CobolTokenType.WORD
                && scanner.current.text in terminators
            ) {
                break
            }
            stmts.add(parseStatement())
        }
        return stmts
    }

    private fun parseStatement(): StatementIr {
        val verb = scanner.current.text
        return when (verb) {
            "MOVE" -> parseMove()
            "ADD" -> arith.parseAdd()
            "SUBTRACT" -> arith.parseSubtract()
            "MULTIPLY" -> arith.parseMultiply()
            "DIVIDE" -> arith.parseDivide()
            "COMPUTE" -> arith.parseCompute()
            "INITIALIZE" -> parseInitialize()
            "SET" -> parseSet()
            "STRING" -> stringAndTable.parseString()
            "UNSTRING" -> stringAndTable.parseUnstring()
            "INSPECT" -> stringAndTable.parseInspect()
            "SEARCH" -> stringAndTable.parseSearch()
            "IF" -> parseIf()
            "EVALUATE" -> parseEvaluate()
            "PERFORM" -> parsePerform()
            "OPEN" -> fileIo.parseOpen()
            "READ" -> fileIo.parseRead()
            "WRITE" -> fileIo.parseWrite()
            "CLOSE" -> fileIo.parseClose()
            "GO" -> parseGoTo()
            "NEXT" -> {
                scanner.consume("NEXT")
                scanner.consume("SENTENCE")
                StatementIr.NextSentence
            }
            "CONTINUE" -> {
                scanner.consume("CONTINUE")
                StatementIr.Continue
            }
            "CALL" -> parseCall()
            "DISPLAY" -> parseDisplay()
            "EXIT" -> {
                scanner.consume("EXIT")
                StatementIr.Exit
            }
            "GOBACK" -> {
                scanner.consume("GOBACK")
                StatementIr.GoBack
            }
            "STOP" -> {
                scanner.consume("STOP")
                scanner.consume("RUN")
                StatementIr.StopRun
            }
            else -> throw scanner.exception("Unsupported COBOL statement verb '$verb'")
        }
    }

    private fun parseMove(): StatementIr {
        scanner.consume("MOVE")
        if (scanner.tryConsume("CORRESPONDING") || scanner.tryConsume("CORR")) {
            val source = expr.parseFieldRef()
            scanner.consume("TO")
            val targets = parseOperandList(atLeastOne = true) { expr.parseFieldRef() }
            return StatementIr.MoveCorresponding(source, targets)
        }
        val source = expr.parseAtomExpr()
        scanner.consume("TO")
        val targets = parseOperandList(atLeastOne = true) { expr.parseFieldRef() }
        return StatementIr.Move(source, targets)
    }

    private fun parseInitialize(): StatementIr.Initialize {
        scanner.consume("INITIALIZE")
        return StatementIr.Initialize(parseOperandList(atLeastOne = true) { expr.parseFieldRef() })
    }

    private fun parseSet(): StatementIr {
        scanner.consume("SET")
        val targets = mutableListOf<FieldRefIr>()
        while (!scanner.eof && !scanner.isWord("TO")
            && !scanner.isWord("UP") && !scanner.isWord("DOWN")
        ) {
            targets.add(expr.parseFieldRef())
        }
        return when {
            scanner.tryConsume("TO") -> {
                if (scanner.tryConsume("TRUE")) {
                    StatementIr.SetTrue(targets)
                } else {
                    StatementIr.SetIndex(targets, "TO", expr.parseAtomExpr())
                }
            }
            scanner.tryConsume("UP") -> {
                scanner.consume("BY")
                StatementIr.SetIndex(targets, "UP", expr.parseAtomExpr())
            }
            scanner.tryConsume("DOWN") -> {
                scanner.consume("BY")
                StatementIr.SetIndex(targets, "DOWN", expr.parseAtomExpr())
            }
            else -> throw scanner.exception("Expected TO, UP BY, or DOWN BY in SET")
        }
    }

    private fun parseIf(): StatementIr.If {
        scanner.consume("IF")
        val cond = expr.parseExpr()
        scanner.tryConsume("THEN")
        val thenBranch = parseStatementsUntil("ELSE", "END-IF")
        val elseBranch = if (scanner.tryConsume("ELSE")) {
            parseStatementsUntil("END-IF")
        } else {
            emptyList()
        }
        scanner.tryConsume("END-IF")
        return StatementIr.If(cond, thenBranch, elseBranch)
    }

    private fun parseEvaluate(): StatementIr.Evaluate {
        scanner.consume("EVALUATE")
        val subject = expr.parseExpr()
        val branches = mutableListOf<WhenBranchIr>()
        var otherBranch = emptyList<StatementIr>()
        while (scanner.tryConsume("WHEN")) {
            if (scanner.tryConsume("OTHER")) {
                otherBranch = parseStatementsUntil("END-EVALUATE")
            } else {
                val match = expr.parseExpr()
                val body = parseStatementsUntil("WHEN", "END-EVALUATE")
                branches.add(WhenBranchIr(match, body))
            }
        }
        scanner.tryConsume("END-EVALUATE")
        return StatementIr.Evaluate(subject, branches, otherBranch)
    }

    private data class PerformControl(
        val testAfter: Boolean = false,
        val times: ExprIr? = null,
        val varying: List<VaryingIr> = emptyList(),
        val until: ExprIr? = null,
    )

    private fun parsePerformControl(): PerformControl {
        val testAfter = parseTestClause()
        var times: ExprIr? = null
        var varying: List<VaryingIr> = emptyList()
        var until: ExprIr? = null
        when {
            scanner.tryConsume("VARYING") -> varying = parseVaryingClauses()
            scanner.tryConsume("UNTIL") -> until = expr.parseExpr()
            !isAtOperandEnd() && isTimesAhead() -> {
                times = expr.parseAtomExpr()
                scanner.consume("TIMES")
            }
        }
        return PerformControl(testAfter, times, varying, until)
    }

    private fun parsePerform(): StatementIr {
        scanner.consume("PERFORM")
        if (scanner.isWord("UNTIL") || scanner.isWord("VARYING")
            || scanner.isWord("WITH") || scanner.isWord("TEST")
            || isTimesAhead() || isStatementBoundary()
        ) {
            val ctrl = parsePerformControl()
            val body = parseStatementsUntil("END-PERFORM")
            scanner.consume("END-PERFORM")
            return StatementIr.InlinePerform(
                times = ctrl.times,
                varying = ctrl.varying,
                until = ctrl.until,
                testAfter = ctrl.testAfter,
                body = body,
            )
        }
        val target = scanner.consume(CobolTokenType.WORD).text
        val thru = if (scanner.tryConsume("THRU") || scanner.tryConsume("THROUGH")) {
            scanner.consume(CobolTokenType.WORD).text
        } else {
            null
        }
        val ctrl = parsePerformControl()
        return StatementIr.Perform(
            target, thru, ctrl.times, ctrl.varying, ctrl.until, ctrl.testAfter,
        )
    }

    private fun parseTestClause(): Boolean {
        if (!scanner.isWord("WITH") && !scanner.isWord("TEST")) return false
        scanner.tryConsume("WITH")
        scanner.consume("TEST")
        return if (scanner.tryConsume("AFTER")) {
            true
        } else {
            scanner.consume("BEFORE")
            false
        }
    }

    private fun isTimesAhead(): Boolean {
        if (scanner.eof) return false
        var offset = 0
        if (scanner.isSymbol("+") || scanner.isSymbol("-")) {
            offset = 1
        }
        val next = scanner.lookAhead(offset + 1)
        if (next.type == CobolTokenType.WORD && next.text == "TIMES") return true
        if (next.type == CobolTokenType.SYMBOL && next.text == "(") {
            var depth = 0
            var k = offset + 1
            while (true) {
                val tok = scanner.lookAhead(k)
                if (tok.type == CobolTokenType.EOF) return false
                if (tok.type == CobolTokenType.SYMBOL && tok.text == "(") depth++
                else if (tok.type == CobolTokenType.SYMBOL && tok.text == ")") {
                    depth--
                    if (depth == 0) {
                        val after = scanner.lookAhead(k + 1)
                        return after.type == CobolTokenType.WORD && after.text == "TIMES"
                    }
                }
                k++
            }
        }
        return false
    }

    private fun parseVaryingClauses(): List<VaryingIr> {
        val clauses = mutableListOf(parseVaryingClause())
        while (scanner.tryConsume("AFTER")) {
            clauses.add(parseVaryingClause())
        }
        return clauses
    }

    private fun parseVaryingClause(): VaryingIr {
        val variable = expr.parseFieldRef()
        scanner.consume("FROM")
        val from = expr.parseAtomExpr()
        scanner.consume("BY")
        val by = expr.parseAtomExpr()
        scanner.consume("UNTIL")
        val cond = expr.parseExpr()
        return VaryingIr(variable, from, by, cond)
    }

    private fun parseGoTo(): StatementIr {
        scanner.consume("GO")
        scanner.tryConsume("TO")
        val targets = parseOperandList("DEPENDING", atLeastOne = true) {
            scanner.consume(CobolTokenType.WORD).text
        }
        if (scanner.tryConsume("DEPENDING")) {
            scanner.tryConsume("ON")
            return StatementIr.GoToDepending(targets, expr.parseFieldRef())
        }
        return StatementIr.GoTo(targets.single())
    }

    private fun parseCall(): StatementIr.Call {
        scanner.consume("CALL")
        val progTok = scanner.consume(CobolTokenType.STRING)
        val progName = unquoteCobol(progTok.text).uppercase()
        val usingArgs = if (scanner.tryConsume("USING")) {
            parseOperandList {
                scanner.tryConsume("BY")
                scanner.tryConsume("REFERENCE")
                expr.parseFieldRef()
            }
        } else {
            emptyList()
        }
        scanner.tryConsume("END-CALL")
        return StatementIr.Call(progName, usingArgs)
    }

    private fun parseDisplay(): StatementIr.Display {
        scanner.consume("DISPLAY")
        return StatementIr.Display(parseOperandList { expr.parseAtomExpr() })
    }

    companion object {
        private val STATEMENT_KEYWORDS = setOf(
            "MOVE", "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "INITIALIZE", "COMPUTE", "SET",
            "STRING", "END-STRING", "UNSTRING", "END-UNSTRING", "INSPECT", "SEARCH", "END-SEARCH",
            "IF", "ELSE", "END-IF",
            "EVALUATE", "WHEN", "END-EVALUATE", "PERFORM", "END-PERFORM",
            "OPEN", "READ", "WRITE", "CLOSE", "END-READ",
            "GO", "NEXT", "CONTINUE", "CALL", "END-CALL",
            "DISPLAY", "EXIT", "GOBACK", "STOP",
            "END-ADD", "END-SUBTRACT", "END-MULTIPLY", "END-DIVIDE", "END-COMPUTE",
        )

        private val BOUNDARY_KEYWORDS = STATEMENT_KEYWORDS + setOf("ON", "SIZE", "NOT")
    }
}
