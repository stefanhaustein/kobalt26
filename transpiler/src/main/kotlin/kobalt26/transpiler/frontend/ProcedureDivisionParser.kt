package kobalt26.transpiler.frontend

import kobalt26.transpiler.ir.ArithTargetIr
import kobalt26.transpiler.ir.ExprIr
import kobalt26.transpiler.ir.FieldRefIr
import kobalt26.transpiler.ir.InspectConvertIr
import kobalt26.transpiler.ir.InspectReplaceIr
import kobalt26.transpiler.ir.InspectTallyIr
import kobalt26.transpiler.ir.OpenModeIr
import kobalt26.transpiler.ir.ParagraphIr
import kobalt26.transpiler.ir.StatementIr
import kobalt26.transpiler.ir.StringPartIr
import kobalt26.transpiler.ir.UnstringDelimIr
import kobalt26.transpiler.ir.VaryingIr
import kobalt26.transpiler.ir.WhenBranchIr
import org.kobjects.parsek.tokenizer.Scanner

internal class ProcedureDivisionParser(
    private val scanner: Scanner<CobolTokenType>,
    private val expr: ExpressionParser,
) {
    private var insideSizeErrorClause = false

    fun parseProcedureDivision(): Pair<List<String>, List<ParagraphIr>> {
        scanner.consume("PROCEDURE")
        scanner.consume("DIVISION")
        val usingParams = mutableListOf<String>()
        if (scanner.tryConsume("USING")) {
            while (!scanner.eof && !scanner.isSymbol(".")) {
                scanner.tryConsume("BY")
                scanner.tryConsume("REFERENCE")
                usingParams.add(scanner.consume(CobolTokenType.WORD).text)
                scanner.tryConsume(",")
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
                paragraphs.add(ParagraphIr(secName, parseParagraphBody()))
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
            if (skipSeparators()) continue
            val sentence = mutableListOf<StatementIr>()
            while (!scanner.eof && !scanner.isSymbol(".")
                && !isSectionHeader() && !isParagraphHeader()
            ) {
                if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
                sentence.add(parseStatement())
            }
            scanner.tryConsume(".")
            if (sentence.isEmpty()) continue
            if (needsSentenceBlock(sentence)) {
                result.add(StatementIr.SentenceBlock(sentence))
            } else {
                result.addAll(sentence)
            }
        }
        return result
    }

    private fun needsSentenceBlock(sentence: List<StatementIr>): Boolean {
        if (sentence.none(::containsNextSentence)) return false
        if (sentence.dropLast(1).any(::containsNextSentence)) return true
        return !isTailNextSentenceOnly(sentence.last())
    }

    private fun isTailNextSentenceOnly(stmt: StatementIr): Boolean = when (stmt) {
        is StatementIr.NextSentence -> true
        is StatementIr.If ->
            stmt.thenBranch.dropLast(1).none(::containsNextSentence)
                && (stmt.thenBranch.isEmpty() || isTailNextSentenceOnly(stmt.thenBranch.last()))
                && stmt.elseBranch.dropLast(1).none(::containsNextSentence)
                && (stmt.elseBranch.isEmpty() || isTailNextSentenceOnly(stmt.elseBranch.last()))
        is StatementIr.Search ->
            stmt.atEnd.dropLast(1).none(::containsNextSentence)
                && (stmt.atEnd.isEmpty() || isTailNextSentenceOnly(stmt.atEnd.last()))
                && stmt.whenBranches.all { b ->
                    b.body.dropLast(1).none(::containsNextSentence)
                        && (b.body.isEmpty() || isTailNextSentenceOnly(b.body.last()))
                }
        else -> !containsNextSentence(stmt)
    }

    private fun containsNextSentence(stmt: StatementIr): Boolean = when (stmt) {
        is StatementIr.NextSentence -> true
        is StatementIr.SentenceBlock -> stmt.statements.any(::containsNextSentence)
        is StatementIr.If ->
            stmt.thenBranch.any(::containsNextSentence)
                || stmt.elseBranch.any(::containsNextSentence)
        is StatementIr.Evaluate ->
            stmt.branches.any { it.body.any(::containsNextSentence) }
                || stmt.otherBranch.any(::containsNextSentence)
        is StatementIr.InlinePerform -> stmt.body.any(::containsNextSentence)
        is StatementIr.Search ->
            stmt.atEnd.any(::containsNextSentence)
                || stmt.whenBranches.any { it.body.any(::containsNextSentence) }
        is StatementIr.Read ->
            stmt.atEnd.any(::containsNextSentence) || stmt.notAtEnd.any(::containsNextSentence)
        is StatementIr.Add ->
            stmt.onSizeError.any(::containsNextSentence)
                || stmt.notOnSizeError.any(::containsNextSentence)
        is StatementIr.AddCorresponding ->
            stmt.onSizeError.any(::containsNextSentence)
                || stmt.notOnSizeError.any(::containsNextSentence)
        is StatementIr.Subtract ->
            stmt.onSizeError.any(::containsNextSentence)
                || stmt.notOnSizeError.any(::containsNextSentence)
        is StatementIr.SubtractCorresponding ->
            stmt.onSizeError.any(::containsNextSentence)
                || stmt.notOnSizeError.any(::containsNextSentence)
        is StatementIr.Multiply ->
            stmt.onSizeError.any(::containsNextSentence)
                || stmt.notOnSizeError.any(::containsNextSentence)
        is StatementIr.Divide ->
            stmt.onSizeError.any(::containsNextSentence)
                || stmt.notOnSizeError.any(::containsNextSentence)
        is StatementIr.Compute ->
            stmt.onSizeError.any(::containsNextSentence)
                || stmt.notOnSizeError.any(::containsNextSentence)
        is StatementIr.StringStmt ->
            stmt.onOverflow.any(::containsNextSentence)
                || stmt.notOnOverflow.any(::containsNextSentence)
        is StatementIr.UnstringStmt ->
            stmt.onOverflow.any(::containsNextSentence)
                || stmt.notOnOverflow.any(::containsNextSentence)
        else -> false
    }

    private fun skipSeparators(): Boolean =
        scanner.tryConsume(".") || scanner.tryConsume(",") || scanner.tryConsume(";")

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

    private fun parseStatementsUntil(vararg terminators: String): List<StatementIr> {
        val stmts = mutableListOf<StatementIr>()
        while (!scanner.eof && !scanner.isSymbol(".")
            && !isSectionHeader() && !isParagraphHeader()
        ) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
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
            "ADD" -> parseAdd()
            "SUBTRACT" -> parseSubtract()
            "MULTIPLY" -> parseMultiply()
            "DIVIDE" -> parseDivide()
            "INITIALIZE" -> parseInitialize()
            "COMPUTE" -> parseCompute()
            "SET" -> parseSet()
            "STRING" -> parseString()
            "UNSTRING" -> parseUnstring()
            "INSPECT" -> parseInspect()
            "SEARCH" -> parseSearch()
            "IF" -> parseIf()
            "EVALUATE" -> parseEvaluate()
            "PERFORM" -> parsePerform()
            "OPEN" -> parseOpen()
            "READ" -> parseRead()
            "WRITE" -> parseWrite()
            "CLOSE" -> parseClose()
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
            val targets = mutableListOf<FieldRefIr>()
            targets.add(expr.parseFieldRef())
            while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()) {
                if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
                targets.add(expr.parseFieldRef())
            }
            return StatementIr.MoveCorresponding(source, targets)
        }
        val source = expr.parseAtomExpr()
        scanner.consume("TO")
        val targets = mutableListOf<FieldRefIr>()
        targets.add(expr.parseFieldRef())
        while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            targets.add(expr.parseFieldRef())
        }
        return StatementIr.Move(source, targets)
    }

    private fun parseArithTargets(vararg stopWords: String): List<ArithTargetIr> {
        val targets = mutableListOf<ArithTargetIr>()
        while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            if (scanner.current.type == CobolTokenType.WORD
                && scanner.current.text in stopWords
            ) {
                break
            }
            val ref = expr.parseFieldRef()
            val rounded = scanner.tryConsume("ROUNDED")
            targets.add(ArithTargetIr(ref, rounded))
        }
        return targets
    }

    private fun parseAdd(): StatementIr {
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
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            sources.add(expr.parseAtomExpr())
        }
        var toTargets = emptyList<ArithTargetIr>()
        var toOperand: ExprIr? = null
        var giving = emptyList<ArithTargetIr>()

        if (scanner.tryConsume("TO")) {
            val firstTo = expr.parseAtomExpr()
            val firstRounded = scanner.tryConsume("ROUNDED")
            if (scanner.tryConsume("GIVING")) {
                toOperand = firstTo
                giving = parseArithTargets("ON", "SIZE", "NOT", "END-ADD")
            } else {
                val firstRef = (firstTo as? ExprIr.Ref)?.ref
                    ?: throw scanner.exception("ADD TO target must be a data item")
                toTargets = listOf(ArithTargetIr(firstRef, firstRounded)) +
                    parseArithTargets("ON", "SIZE", "NOT", "END-ADD")
            }
        } else if (scanner.tryConsume("GIVING")) {
            giving = parseArithTargets("ON", "SIZE", "NOT", "END-ADD")
        } else {
            throw scanner.exception("Expected TO or GIVING in ADD")
        }

        val (onErr, notOnErr) = parseSizeErrorClauses("END-ADD")
        scanner.tryConsume("END-ADD")
        return StatementIr.Add(sources, toTargets, toOperand, giving, onErr, notOnErr)
    }

    private fun parseSubtract(): StatementIr {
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
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            sources.add(expr.parseAtomExpr())
        }
        scanner.consume("FROM")
        val firstFrom = expr.parseAtomExpr()
        val firstRounded = scanner.tryConsume("ROUNDED")

        var fromTargets = emptyList<ArithTargetIr>()
        var fromOperand: ExprIr? = null
        var giving = emptyList<ArithTargetIr>()

        if (scanner.tryConsume("GIVING")) {
            fromOperand = firstFrom
            giving = parseArithTargets("ON", "SIZE", "NOT", "END-SUBTRACT")
        } else {
            val firstRef = (firstFrom as? ExprIr.Ref)?.ref
                ?: throw scanner.exception("SUBTRACT FROM target must be a data item")
            fromTargets = listOf(ArithTargetIr(firstRef, firstRounded)) +
                parseArithTargets("ON", "SIZE", "NOT", "END-SUBTRACT")
        }

        val (onErr, notOnErr) = parseSizeErrorClauses("END-SUBTRACT")
        scanner.tryConsume("END-SUBTRACT")
        return StatementIr.Subtract(sources, fromTargets, fromOperand, giving, onErr, notOnErr)
    }

    private fun parseMultiply(): StatementIr.Multiply {
        scanner.consume("MULTIPLY")
        val source = expr.parseAtomExpr()
        scanner.consume("BY")
        val firstBy = expr.parseAtomExpr()
        val firstRounded = scanner.tryConsume("ROUNDED")

        var byTargets = emptyList<ArithTargetIr>()
        var byOperand: ExprIr? = null
        var giving = emptyList<ArithTargetIr>()

        if (scanner.tryConsume("GIVING")) {
            byOperand = firstBy
            giving = parseArithTargets("ON", "SIZE", "NOT", "END-MULTIPLY")
        } else {
            val firstRef = (firstBy as? ExprIr.Ref)?.ref
                ?: throw scanner.exception("MULTIPLY BY target must be a data item")
            byTargets = listOf(ArithTargetIr(firstRef, firstRounded)) +
                parseArithTargets("ON", "SIZE", "NOT", "END-MULTIPLY")
        }

        val (onErr, notOnErr) = parseSizeErrorClauses("END-MULTIPLY")
        scanner.tryConsume("END-MULTIPLY")
        return StatementIr.Multiply(source, byTargets, byOperand, giving, onErr, notOnErr)
    }

    private fun parseDivide(): StatementIr.Divide {
        scanner.consume("DIVIDE")
        val first = expr.parseAtomExpr()
        val isBy = when {
            scanner.tryConsume("INTO") -> false
            scanner.tryConsume("BY") -> true
            else -> throw scanner.exception("Expected INTO or BY in DIVIDE")
        }
        val firstSecond = expr.parseAtomExpr()
        val firstRounded = scanner.tryConsume("ROUNDED")

        var secondTargets = emptyList<ArithTargetIr>()
        var secondOperand: ExprIr? = null
        var giving = emptyList<ArithTargetIr>()

        if (scanner.tryConsume("GIVING")) {
            secondOperand = firstSecond
            giving = parseArithTargets("REMAINDER", "ON", "SIZE", "NOT", "END-DIVIDE")
        } else {
            val firstRef = (firstSecond as? ExprIr.Ref)?.ref
                ?: throw scanner.exception("DIVIDE INTO target must be a data item")
            secondTargets = listOf(ArithTargetIr(firstRef, firstRounded)) +
                parseArithTargets("REMAINDER", "ON", "SIZE", "NOT", "END-DIVIDE")
        }

        val remainder = if (scanner.tryConsume("REMAINDER")) expr.parseFieldRef() else null
        val (onErr, notOnErr) = parseSizeErrorClauses("END-DIVIDE")
        scanner.tryConsume("END-DIVIDE")
        return StatementIr.Divide(
            first = first,
            secondTargets = secondTargets,
            secondOperand = secondOperand,
            isBy = isBy,
            giving = giving,
            remainder = remainder,
            onSizeError = onErr,
            notOnSizeError = notOnErr,
        )
    }

    private fun parseInitialize(): StatementIr.Initialize {
        scanner.consume("INITIALIZE")
        val targets = mutableListOf<FieldRefIr>()
        targets.add(expr.parseFieldRef())
        while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            targets.add(expr.parseFieldRef())
        }
        return StatementIr.Initialize(targets)
    }

    private fun parseCompute(): StatementIr.Compute {
        scanner.consume("COMPUTE")
        val targets = mutableListOf<ArithTargetIr>()
        while (!scanner.eof && !scanner.isSymbol("=")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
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
                    onErr = parseStatementsUntil(*stopSet)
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
                notOnErr = parseStatementsUntil(*stopSet)
                insideSizeErrorClause = prev
                continue
            }
            break
        }
        return onErr to notOnErr
    }

    private fun parseSet(): StatementIr {
        scanner.consume("SET")
        val targets = mutableListOf<FieldRefIr>()
        while (!scanner.eof && !scanner.isWord("TO")
            && !scanner.isWord("UP") && !scanner.isWord("DOWN")
        ) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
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

    private fun parseString(): StatementIr.StringStmt {
        scanner.consume("STRING")
        val parts = mutableListOf<StringPartIr>()
        while (!scanner.eof && !scanner.isWord("INTO")) {
            val values = mutableListOf<ExprIr>()
            while (!scanner.eof && !scanner.isWord("DELIMITED") && !scanner.isWord("INTO")) {
                values.add(expr.parseAtomExpr())
                scanner.tryConsume(",")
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
        var pointer: FieldRefIr? = null
        var onOverflow = emptyList<StatementIr>()
        var notOnOverflow = emptyList<StatementIr>()

        while (!scanner.eof && !scanner.isSymbol(".")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            when {
                scanner.tryConsume("WITH") || scanner.isWord("POINTER") -> {
                    scanner.consume("POINTER")
                    pointer = expr.parseFieldRef()
                }
                scanner.tryConsume("ON") || scanner.isWord("OVERFLOW") -> {
                    scanner.consume("OVERFLOW")
                    onOverflow = parseStatementsUntil("NOT", "END-STRING")
                }
                scanner.isWord("NOT") -> {
                    scanner.consume("NOT")
                    scanner.tryConsume("ON")
                    scanner.consume("OVERFLOW")
                    notOnOverflow = parseStatementsUntil("END-STRING")
                }
                else -> break
            }
        }
        scanner.tryConsume("END-STRING")
        return StatementIr.StringStmt(parts, into, pointer, onOverflow, notOnOverflow)
    }

    private fun parseUnstring(): StatementIr.UnstringStmt {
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
        val into = mutableListOf<FieldRefIr>()
        while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()
            && !scanner.isWord("WITH") && !scanner.isWord("POINTER")
            && !scanner.isWord("TALLYING") && !scanner.isWord("ON")
            && !scanner.isWord("OVERFLOW") && !scanner.isWord("NOT")
        ) {
            into.add(expr.parseFieldRef())
            scanner.tryConsume(",")
        }
        var pointer: FieldRefIr? = null
        var tallying: FieldRefIr? = null
        var onOverflow = emptyList<StatementIr>()
        var notOnOverflow = emptyList<StatementIr>()

        while (!scanner.eof && !scanner.isSymbol(".")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            when {
                scanner.tryConsume("WITH") || scanner.isWord("POINTER") -> {
                    scanner.consume("POINTER")
                    pointer = expr.parseFieldRef()
                }
                scanner.tryConsume("TALLYING") -> {
                    scanner.tryConsume("IN")
                    tallying = expr.parseFieldRef()
                }
                scanner.tryConsume("ON") || scanner.isWord("OVERFLOW") -> {
                    scanner.consume("OVERFLOW")
                    onOverflow = parseStatementsUntil("NOT", "END-UNSTRING")
                }
                scanner.isWord("NOT") -> {
                    scanner.consume("NOT")
                    scanner.tryConsume("ON")
                    scanner.consume("OVERFLOW")
                    notOnOverflow = parseStatementsUntil("END-UNSTRING")
                }
                else -> break
            }
        }
        scanner.tryConsume("END-UNSTRING")
        return StatementIr.UnstringStmt(
            source, delimiters, into, pointer, tallying, onOverflow, notOnOverflow,
        )
    }

    private fun parseInspect(): StatementIr.InspectStmt {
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
            while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()
                && !scanner.isWord("REPLACING") && !scanner.isWord("CONVERTING")
            ) {
                val counter = expr.parseFieldRef()
                scanner.consume("FOR")
                while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()
                    && !scanner.isWord("REPLACING") && !scanner.isWord("CONVERTING")
                    && isInspectModeWord()
                ) {
                    val mode = scanner.consume(CobolTokenType.WORD).text
                    val pattern = if (mode == "CHARACTERS") null else expr.parseAtomExpr()
                    val (before, after) = parseBeforeAfter()
                    tallying.add(InspectTallyIr(counter, mode, pattern, before, after))
                }
            }
        }
        if (scanner.tryConsume("REPLACING")) {
            while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()
                && isInspectModeWord()
            ) {
                val mode = scanner.consume(CobolTokenType.WORD).text
                val pattern = if (mode == "CHARACTERS") null else expr.parseAtomExpr()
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

    private fun isInspectModeWord(): Boolean =
        scanner.isWord("CHARACTERS") || scanner.isWord("ALL")
            || scanner.isWord("LEADING") || scanner.isWord("FIRST")

    private fun parseSearch(): StatementIr.Search {
        scanner.consume("SEARCH")
        val table = expr.parseFieldRef()
        val varying = if (scanner.tryConsume("VARYING")) expr.parseFieldRef() else null
        var atEnd = emptyList<StatementIr>()
        if (scanner.isWord("AT") || scanner.isWord("END")) {
            scanner.tryConsume("AT")
            if (scanner.tryConsume("END")) {
                atEnd = parseStatementsUntil("WHEN", "END-SEARCH")
            }
        }
        val branches = mutableListOf<WhenBranchIr>()
        while (scanner.tryConsume("WHEN")) {
            val cond = expr.parseExpr()
            val body = parseStatementsUntil("WHEN", "END-SEARCH")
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

    private fun parsePerform(): StatementIr {
        scanner.consume("PERFORM")
        if (scanner.isWord("UNTIL") || scanner.isWord("VARYING")
            || scanner.isWord("WITH") || scanner.isWord("TEST")
            || isTimesAhead() || isStatementBoundary()
        ) {
            val testAfter = parseTestClause()
            var times: ExprIr? = null
            var varying: List<VaryingIr> = emptyList()
            var until: ExprIr? = null
            if (scanner.tryConsume("VARYING")) {
                varying = parseVaryingClauses()
            } else if (scanner.tryConsume("UNTIL")) {
                until = expr.parseExpr()
            } else if (isTimesAhead()) {
                times = expr.parseAtomExpr()
                scanner.consume("TIMES")
            }
            val body = parseStatementsUntil("END-PERFORM")
            scanner.consume("END-PERFORM")
            return StatementIr.InlinePerform(
                times = times,
                varying = varying,
                until = until,
                testAfter = testAfter,
                body = body,
            )
        }
        val target = scanner.consume(CobolTokenType.WORD).text
        val thru = if (scanner.tryConsume("THRU") || scanner.tryConsume("THROUGH")) {
            scanner.consume(CobolTokenType.WORD).text
        } else {
            null
        }
        val testAfter = parseTestClause()
        var times: ExprIr? = null
        var varying: List<VaryingIr> = emptyList()
        var until: ExprIr? = null
        if (scanner.tryConsume("VARYING")) {
            varying = parseVaryingClauses()
        } else if (scanner.tryConsume("UNTIL")) {
            until = expr.parseExpr()
        } else if (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()
            && isTimesAhead()
        ) {
            times = expr.parseAtomExpr()
            scanner.consume("TIMES")
        }
        return StatementIr.Perform(target, thru, times, varying, until, testAfter)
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

    private fun parseOpen(): StatementIr.Open {
        scanner.consume("OPEN")
        val entries = mutableListOf<Pair<OpenModeIr, List<String>>>()
        while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()) {
            val mode = when {
                scanner.tryConsume("INPUT") -> OpenModeIr.INPUT
                scanner.tryConsume("OUTPUT") -> OpenModeIr.OUTPUT
                scanner.tryConsume("EXTEND") -> OpenModeIr.EXTEND
                else -> throw scanner.exception("Expected INPUT, OUTPUT, or EXTEND in OPEN")
            }
            val names = mutableListOf<String>()
            while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()
                && !scanner.isWord("INPUT") && !scanner.isWord("OUTPUT")
                && !scanner.isWord("EXTEND")
            ) {
                names.add(scanner.consume(CobolTokenType.WORD).text)
            }
            entries.add(mode to names)
        }
        return StatementIr.Open(entries)
    }

    private fun parseRead(): StatementIr.Read {
        scanner.consume("READ")
        val fileName = scanner.consume(CobolTokenType.WORD).text
        scanner.tryConsume("NEXT")
        scanner.tryConsume("RECORD")
        val into = if (scanner.tryConsume("INTO")) expr.parseFieldRef() else null
        var atEnd = emptyList<StatementIr>()
        var notAtEnd = emptyList<StatementIr>()
        while (!scanner.eof && !scanner.isSymbol(".")) {
            if (scanner.isWord("AT") || scanner.isWord("END")) {
                scanner.tryConsume("AT")
                if (scanner.tryConsume("END")) {
                    atEnd = parseStatementsUntil("NOT", "END-READ")
                    continue
                }
            }
            if (scanner.isWord("NOT")) {
                scanner.consume("NOT")
                scanner.tryConsume("AT")
                scanner.consume("END")
                notAtEnd = parseStatementsUntil("END-READ")
                continue
            }
            break
        }
        scanner.tryConsume("END-READ")
        return StatementIr.Read(fileName, into, atEnd, notAtEnd)
    }

    private fun parseWrite(): StatementIr.Write {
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

    private fun parseClose(): StatementIr.Close {
        scanner.consume("CLOSE")
        val names = mutableListOf<String>()
        while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()) {
            names.add(scanner.consume(CobolTokenType.WORD).text)
        }
        return StatementIr.Close(names)
    }

    private fun parseGoTo(): StatementIr {
        scanner.consume("GO")
        scanner.tryConsume("TO")
        val targets = mutableListOf(scanner.consume(CobolTokenType.WORD).text)
        while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()
            && !scanner.isWord("DEPENDING")
        ) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            targets.add(scanner.consume(CobolTokenType.WORD).text)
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
        val usingArgs = mutableListOf<FieldRefIr>()
        if (scanner.tryConsume("USING")) {
            while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()) {
                scanner.tryConsume("BY")
                scanner.tryConsume("REFERENCE")
                usingArgs.add(expr.parseFieldRef())
                scanner.tryConsume(",")
            }
        }
        scanner.tryConsume("END-CALL")
        return StatementIr.Call(progName, usingArgs)
    }

    private fun parseDisplay(): StatementIr.Display {
        scanner.consume("DISPLAY")
        val items = mutableListOf<ExprIr>()
        while (!scanner.eof && !scanner.isSymbol(".") && !isStatementBoundary()) {
            items.add(expr.parseAtomExpr())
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
            "DISPLAY", "EXIT", "GOBACK", "STOP",
            "END-ADD", "END-SUBTRACT", "END-MULTIPLY", "END-DIVIDE", "END-COMPUTE",
        )

        private val BOUNDARY_KEYWORDS = STATEMENT_KEYWORDS + setOf("ON", "SIZE", "NOT")
    }
}
