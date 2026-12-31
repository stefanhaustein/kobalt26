package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.kobalt26.transpiler.ir.AcceptSourceIr
import org.kobjects.kobalt26.transpiler.ir.EvalBranchIr
import org.kobjects.kobalt26.transpiler.ir.EvalObjectIr
import org.kobjects.kobalt26.transpiler.ir.EvalSubjectIr
import org.kobjects.kobalt26.transpiler.ir.ExprIr
import org.kobjects.kobalt26.transpiler.ir.FieldRefIr
import org.kobjects.kobalt26.transpiler.ir.HandlerPairIr
import org.kobjects.kobalt26.transpiler.ir.InitializeCategoryIr
import org.kobjects.kobalt26.transpiler.ir.ParaRefIr
import org.kobjects.kobalt26.transpiler.ir.ParagraphIr
import org.kobjects.kobalt26.transpiler.ir.PerformControlIr
import org.kobjects.kobalt26.transpiler.ir.SentenceScope
import org.kobjects.kobalt26.transpiler.ir.SetIndexModeIr
import org.kobjects.kobalt26.transpiler.ir.StatementIr
import org.kobjects.kobalt26.transpiler.ir.VaryingIr
import org.kobjects.kobalt26.transpiler.ir.WhenBranchIr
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

    private fun isStatementBoundary(): Boolean = scanner.isWordIn(BOUNDARY_KEYWORDS)

    internal fun isAtOperandEnd(vararg stopWords: String): Boolean {
        if (scanner.eof || scanner.isSymbol(".") || isStatementBoundary()) return true
        return stopWords.isNotEmpty() && scanner.isWordIn(*stopWords)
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
    ): HandlerPairIr {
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
        return HandlerPairIr(positive, negative)
    }

    internal fun parseStatementsUntil(vararg terminators: String): List<StatementIr> {
        val stmts = mutableListOf<StatementIr>()
        while (!scanner.eof && !scanner.isSymbol(".")
            && !isSectionHeader() && !isParagraphHeader()
        ) {
            if (scanner.isWordIn(*terminators)) break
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
            "ACCEPT" -> parseAccept()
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
        if (scanner.tryConsumeAny("CORRESPONDING", "CORR")) {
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
        val targets = parseOperandList("REPLACING", atLeastOne = true) { expr.parseFieldRef() }
        val replacing = mutableListOf<Pair<InitializeCategoryIr, ExprIr>>()
        if (scanner.tryConsume("REPLACING")) {
            while (!isAtOperandEnd()) {
                val catTok = scanner.consume(CobolTokenType.WORD).text
                val cat = when (catTok) {
                    "ALPHABETIC" -> InitializeCategoryIr.ALPHABETIC
                    "ALPHANUMERIC" -> InitializeCategoryIr.ALPHANUMERIC
                    "NUMERIC" -> InitializeCategoryIr.NUMERIC
                    "ALPHANUMERIC-EDITED" -> InitializeCategoryIr.ALPHANUMERIC_EDITED
                    "NUMERIC-EDITED" -> InitializeCategoryIr.NUMERIC_EDITED
                    else -> throw scanner.exception(
                        "Unsupported INITIALIZE REPLACING category '$catTok'"
                    )
                }
                scanner.tryConsume("DATA")
                scanner.consume("BY")
                replacing.add(cat to expr.parseAtomExpr())
            }
        }
        return StatementIr.Initialize(targets, replacing)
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
            scanner.tryConsume("TO") -> when {
                scanner.tryConsume("TRUE") -> StatementIr.SetTrue(targets)
                scanner.isWordIn("ON", "OFF") -> {
                    val updates = mutableListOf<Pair<String, Boolean>>()
                    val isOn = scanner.consume().text == "ON"
                    for (t in targets) updates.add(t.name to isOn)
                    while (!isAtOperandEnd()) {
                        val moreTargets = mutableListOf<String>()
                        while (!scanner.eof && !scanner.isWord("TO")) {
                            moreTargets.add(scanner.consume(CobolTokenType.WORD).text)
                        }
                        scanner.consume("TO")
                        val nextOn = when {
                            scanner.tryConsume("ON") -> true
                            scanner.tryConsume("OFF") -> false
                            else -> throw scanner.exception("Expected ON or OFF in SET")
                        }
                        for (t in moreTargets) updates.add(t to nextOn)
                    }
                    StatementIr.SetSwitch(updates)
                }
                else -> StatementIr.SetIndex(targets, SetIndexModeIr.TO, expr.parseAtomExpr())
            }
            scanner.tryConsume("UP") -> {
                scanner.consume("BY")
                StatementIr.SetIndex(targets, SetIndexModeIr.UP, expr.parseAtomExpr())
            }
            scanner.tryConsume("DOWN") -> {
                scanner.consume("BY")
                StatementIr.SetIndex(targets, SetIndexModeIr.DOWN, expr.parseAtomExpr())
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
            parseStatementsUntil("ELSE", "END-IF")
        } else {
            emptyList()
        }
        scanner.tryConsume("END-IF")
        return StatementIr.If(cond, thenBranch, elseBranch)
    }

    private fun parseEvaluate(): StatementIr.Evaluate {
        scanner.consume("EVALUATE")
        val subjects = mutableListOf<EvalSubjectIr>()
        do {
            val s = expr.parseExpr()
            subjects.add(EvalSubjectIr(s, expr.isBooleanExpr(s)))
        } while (scanner.tryConsume("ALSO"))

        val branches = mutableListOf<EvalBranchIr>()
        var otherBranch = emptyList<StatementIr>()
        while (scanner.tryConsume("WHEN")) {
            if (scanner.tryConsume("OTHER")) {
                otherBranch = parseStatementsUntil("END-EVALUATE")
                break
            }
            val clauses = mutableListOf(parseEvalObjects(subjects))
            while (scanner.isWord("WHEN") && scanner.lookAhead(1).text != "OTHER") {
                scanner.consume("WHEN")
                clauses.add(parseEvalObjects(subjects))
            }
            val body = parseStatementsUntil("WHEN", "END-EVALUATE")
            branches.add(EvalBranchIr(clauses, body))
        }
        scanner.tryConsume("END-EVALUATE")
        return StatementIr.Evaluate(subjects, branches, otherBranch)
    }

    private fun parseEvalObjects(subjects: List<EvalSubjectIr>): List<EvalObjectIr> {
        val objs = mutableListOf<EvalObjectIr>()
        var idx = 0
        do {
            val subj = subjects.getOrNull(idx)
            objs.add(parseEvalObject(subj))
            idx++
        } while (scanner.tryConsume("ALSO"))
        return objs
    }

    private fun parseEvalObject(subject: EvalSubjectIr?): EvalObjectIr {
        if (scanner.tryConsume("ANY")) return EvalObjectIr.AnyMatch
        if (subject != null && subject.isBoolean) {
            return EvalObjectIr.ValueMatch(expr.parseExpr())
        }
        val negated = scanner.tryConsume("NOT")
        val first = expr.parseExpr()
        val thru = if (scanner.tryConsumeAny("THRU", "THROUGH")) expr.parseExpr() else null
        return EvalObjectIr.ValueMatch(first, thru, negated)
    }

    private fun parseParaRef(): ParaRefIr {
        val name = scanner.consume(CobolTokenType.WORD).text
        val section = if (scanner.tryConsumeAny("OF", "IN")) {
            scanner.consume(CobolTokenType.WORD).text
        } else {
            null
        }
        return ParaRefIr(name, section)
    }

    private fun parsePerformControl(): PerformControlIr {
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
        return PerformControlIr(times, varying, until, testAfter)
    }

    private fun parsePerform(): StatementIr {
        scanner.consume("PERFORM")
        if (scanner.isWordIn("UNTIL", "VARYING", "WITH", "TEST")
            || isTimesAhead() || isStatementBoundary()
        ) {
            val ctrl = parsePerformControl()
            val body = parseStatementsUntil("END-PERFORM")
            scanner.consume("END-PERFORM")
            return StatementIr.InlinePerform(control = ctrl, body = body)
        }
        val target = parseParaRef()
        val thru = if (scanner.tryConsumeAny("THRU", "THROUGH")) {
            parseParaRef()
        } else {
            null
        }
        return StatementIr.Perform(target, thru, parsePerformControl())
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
        val targets = parseOperandList("DEPENDING", atLeastOne = true) { parseParaRef() }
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

    private fun parseAccept(): StatementIr.Accept {
        scanner.consume("ACCEPT")
        val target = expr.parseFieldRef()
        var from: AcceptSourceIr? = null
        if (scanner.tryConsume("FROM")) {
            from = when {
                scanner.tryConsume("DATE") -> {
                    if (scanner.tryConsume("YYYYMMDD")) AcceptSourceIr.DATE_YYYYMMDD
                    else AcceptSourceIr.DATE
                }
                scanner.tryConsume("DAY") -> {
                    if (scanner.tryConsume("YYYYDDD")) AcceptSourceIr.DAY_YYYYDDD
                    else AcceptSourceIr.DAY
                }
                scanner.tryConsume("DAY-OF-WEEK") -> AcceptSourceIr.DAY_OF_WEEK
                scanner.tryConsume("TIME") -> AcceptSourceIr.TIME
                else -> {
                    scanner.consume(CobolTokenType.WORD)
                    null
                }
            }
        }
        scanner.tryConsume("END-ACCEPT")
        return StatementIr.Accept(target, from)
    }

    private fun parseDisplay(): StatementIr.Display {
        scanner.consume("DISPLAY")
        val items = parseOperandList("UPON", "WITH", "NO") { expr.parseAtomExpr() }
        if (scanner.tryConsume("UPON")) {
            scanner.consume(CobolTokenType.WORD)
        }
        if (scanner.isWord("WITH") || scanner.isWord("NO")) {
            scanner.tryConsume("WITH")
            scanner.consume("NO")
            scanner.consume("ADVANCING")
        }
        return StatementIr.Display(items)
    }

    companion object {
        private val STATEMENT_KEYWORDS = setOf(
            "MOVE", "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "INITIALIZE", "COMPUTE", "SET",
            "STRING", "END-STRING", "UNSTRING", "END-UNSTRING", "INSPECT", "SEARCH", "END-SEARCH",
            "IF", "ELSE", "END-IF",
            "EVALUATE", "WHEN", "END-EVALUATE", "PERFORM", "END-PERFORM",
            "OPEN", "READ", "WRITE", "CLOSE", "END-READ",
            "GO", "NEXT", "CONTINUE", "CALL", "END-CALL",
            "ACCEPT", "END-ACCEPT", "DISPLAY", "EXIT", "GOBACK", "STOP",
            "END-ADD", "END-SUBTRACT", "END-MULTIPLY", "END-DIVIDE", "END-COMPUTE",
        )

        private val BOUNDARY_KEYWORDS = STATEMENT_KEYWORDS + setOf("ON", "SIZE", "NOT")
    }
}
