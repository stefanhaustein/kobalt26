package kobalt26.transpiler.frontend

import kobalt26.transpiler.emit.IdentifierMapper
import kobalt26.transpiler.ir.ArithTargetIr
import kobalt26.transpiler.ir.CobolProgramIr
import kobalt26.transpiler.ir.ConditionEntryIr
import kobalt26.transpiler.ir.DataItemIr
import kobalt26.transpiler.ir.ExprIr
import kobalt26.transpiler.ir.FieldRefIr
import kobalt26.transpiler.ir.FileDescIr
import kobalt26.transpiler.ir.FileOrgIr
import kobalt26.transpiler.ir.FileSelectIr
import kobalt26.transpiler.ir.InspectConvertIr
import kobalt26.transpiler.ir.InspectReplaceIr
import kobalt26.transpiler.ir.InspectTallyIr
import kobalt26.transpiler.ir.OpenModeIr
import kobalt26.transpiler.ir.ParagraphIr
import kobalt26.transpiler.ir.RefModIr
import kobalt26.transpiler.ir.StatementIr
import kobalt26.transpiler.ir.StringPartIr
import kobalt26.transpiler.ir.SymbolResolver
import kobalt26.transpiler.ir.UnstringDelimIr
import kobalt26.transpiler.ir.UsageIr
import kobalt26.transpiler.ir.ValueSpecIr
import kobalt26.transpiler.ir.VaryingIr
import kobalt26.transpiler.ir.WhenBranchIr
import org.kobjects.parsek.expression.Operator
import org.kobjects.parsek.expression.PrattParser
import org.kobjects.parsek.tokenizer.Scanner

class CobolParser(
    private val scanner: Scanner<CobolTokenType>,
    private val copybookResolver: (String) -> String? = { null },
    private val fixedFormat: Boolean = true,
) {

    private val arithParser = PrattParser<Scanner<CobolTokenType>, Unit, ExprIr>(
        parsePrimary = { s, _ -> parsePrimaryExpr(s) },
        buildUnary = { _, _, op, operand -> ExprIr.Unary(op, operand) },
        buildBinary = { _, _, op, left, right -> ExprIr.Binary(op, left, right) },
        Operator.Infix(1, "+", "-"),
        Operator.Infix(2, "*", "/"),
        Operator.Prefix(3, "+", "-"),
    )

    fun parseProgram(): CobolProgramIr {
        val programId = parseIdentificationDivision()
        val fileSelects = if (isWord("ENVIRONMENT")) {
            parseEnvironmentDivision()
        } else {
            emptyList()
        }
        val (fileDescs, workingStorage, linkageSection) = if (isWord("DATA")) {
            parseDataDivision()
        } else {
            Triple(emptyList<FileDescIr>(), emptyList<DataItemIr>(), emptyList<DataItemIr>())
        }
        val (usingParams, paragraphs) = if (isWord("PROCEDURE")) {
            parseProcedureDivision()
        } else {
            emptyList<String>() to emptyList()
        }
        val raw = CobolProgramIr(
            programId = programId,
            fileSelects = fileSelects,
            fileDescs = fileDescs,
            dataItems = workingStorage,
            linkageItems = linkageSection,
            usingParams = usingParams,
            paragraphs = paragraphs,
        )
        return SymbolResolver(raw).resolve()
    }

    fun parseCopybook(): List<DataItemIr> {
        val flat = mutableListOf<DataItemIr>()
        while (!scanner.eof) {
            if (scanner.tryConsume("COPY")) {
                flat.addAll(parseCopyStatement())
                continue
            }
            flat.add(parseDataItem())
        }
        return buildDataHierarchy(flat)
    }

    private fun parseIdentificationDivision(): String {
        scanner.consume("IDENTIFICATION")
        scanner.consume("DIVISION")
        scanner.consume(".")
        scanner.consume("PROGRAM-ID")
        scanner.consume(".")
        val id = scanner.consume(CobolTokenType.WORD).text
        scanner.consume(".")
        // Skip any remaining identification metadata until DATA/ENVIRONMENT/PROCEDURE DIVISION
        while (!scanner.eof && !isWord("DATA") && !isWord("ENVIRONMENT") && !isWord("PROCEDURE")) {
            scanner.consume()
        }
        return id
    }

    private fun parseEnvironmentDivision(): List<FileSelectIr> {
        scanner.consume("ENVIRONMENT")
        scanner.consume("DIVISION")
        scanner.consume(".")
        val selects = mutableListOf<FileSelectIr>()
        while (!scanner.eof && !isWord("DATA") && !isWord("PROCEDURE")) {
            when {
                isWord("INPUT-OUTPUT") -> {
                    scanner.consume("INPUT-OUTPUT")
                    scanner.consume("SECTION")
                    scanner.consume(".")
                }
                isWord("FILE-CONTROL") -> {
                    scanner.consume("FILE-CONTROL")
                    scanner.consume(".")
                }
                isWord("SELECT") -> {
                    selects.add(parseSelectClause())
                }
                else -> scanner.consume()
            }
        }
        return selects
    }

    private fun parseSelectClause(): FileSelectIr {
        scanner.consume("SELECT")
        val fileName = scanner.consume(CobolTokenType.WORD).text
        var assignTo = fileName
        var org = FileOrgIr.SEQUENTIAL
        var status: FieldRefIr? = null

        while (!scanner.eof && !isSymbol(".")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            when {
                scanner.tryConsume("ASSIGN") -> {
                    scanner.tryConsume("TO")
                    val tok = scanner.consume()
                    assignTo = if (tok.type == CobolTokenType.STRING) unquote(tok.text) else tok.text
                }
                scanner.tryConsume("ORGANIZATION") -> {
                    scanner.tryConsume("IS")
                    if (scanner.tryConsume("LINE")) {
                        scanner.consume("SEQUENTIAL")
                        org = FileOrgIr.LINE_SEQUENTIAL
                    } else {
                        scanner.consume("SEQUENTIAL")
                        org = FileOrgIr.SEQUENTIAL
                    }
                }
                scanner.tryConsume("LINE") -> {
                    scanner.consume("SEQUENTIAL")
                    org = FileOrgIr.LINE_SEQUENTIAL
                }
                scanner.tryConsume("FILE") || isWord("STATUS") -> {
                    scanner.consume("STATUS")
                    scanner.tryConsume("IS")
                    status = parseFieldRef()
                }
                else -> scanner.consume()
            }
        }
        scanner.consume(".")
        return FileSelectIr(fileName, assignTo, org, status)
    }

    private fun parseDataDivision(): Triple<List<FileDescIr>, List<DataItemIr>, List<DataItemIr>> {
        scanner.consume("DATA")
        scanner.consume("DIVISION")
        scanner.consume(".")

        val fileDescs = mutableListOf<FileDescIr>()
        val workingStorageFlat = mutableListOf<DataItemIr>()
        val linkageFlat = mutableListOf<DataItemIr>()

        var section = "WS"
        var currentFdName: String? = null
        var currentFdFlat = mutableListOf<DataItemIr>()

        fun flushFd() {
            val fdName = currentFdName ?: return
            val built = buildDataHierarchy(currentFdFlat)
            if (built.isNotEmpty()) {
                val primary = built.first()
                val withRedefines = listOf(primary) + built.drop(1).map { alt ->
                    if (alt.redefines == null) alt.copy(redefines = primary.name) else alt
                }
                fileDescs.add(FileDescIr(fdName, withRedefines))
            }
            currentFdName = null
            currentFdFlat = mutableListOf()
        }

        while (!scanner.eof && !isWord("PROCEDURE")) {
            if (isWord("FILE") && scanner.lookAhead(1).text == "SECTION") {
                flushFd()
                scanner.consume("FILE")
                scanner.consume("SECTION")
                scanner.consume(".")
                section = "FILE"
                continue
            }
            if (isWord("WORKING-STORAGE")) {
                flushFd()
                scanner.consume("WORKING-STORAGE")
                scanner.consume("SECTION")
                scanner.consume(".")
                section = "WS"
                continue
            }
            if (isWord("LINKAGE")) {
                flushFd()
                scanner.consume("LINKAGE")
                scanner.consume("SECTION")
                scanner.consume(".")
                section = "LINKAGE"
                continue
            }
            if (section == "FILE" && isWord("FD")) {
                flushFd()
                scanner.consume("FD")
                currentFdName = scanner.consume(CobolTokenType.WORD).text
                while (!scanner.eof && !isSymbol(".")) {
                    scanner.consume()
                }
                scanner.consume(".")
                continue
            }
            val target = when (section) {
                "FILE" -> currentFdFlat
                "LINKAGE" -> linkageFlat
                else -> workingStorageFlat
            }
            if (scanner.tryConsume("COPY")) {
                target.addAll(parseCopyStatement())
                continue
            }
            target.add(parseDataItem())
        }
        flushFd()
        return Triple(
            fileDescs,
            buildDataHierarchy(workingStorageFlat),
            buildDataHierarchy(linkageFlat),
        )
    }

    private fun parseCopyStatement(): List<DataItemIr> {
        val rawName = scanner.consume().text
        val copyName = if (rawName.startsWith("\"") || rawName.startsWith("'")) {
            unquote(rawName).uppercase()
        } else {
            rawName.uppercase()
        }
        scanner.consume(".")
        val copySource = copybookResolver(copyName)
            ?: throw scanner.exception("Copybook '$copyName' not found")
        val copyParser = CobolParser(
            CobolLexer.scanner(copySource, fixedFormat = fixedFormat),
            copybookResolver = copybookResolver,
            fixedFormat = fixedFormat,
        )
        val parsed = copyParser.parseCopybook()
        return if (parsed.size == 1 && parsed[0].level == 1 && parsed[0].isGroup) {
            val root = parsed[0]
            listOf(root.copy(copybookClass = IdentifierMapper.toClassName(root.name)))
        } else {
            flattenHierarchy(parsed)
        }
    }

    private fun flattenHierarchy(items: List<DataItemIr>): List<DataItemIr> {
        val out = mutableListOf<DataItemIr>()
        fun walk(item: DataItemIr) {
            out.add(item.copy(children = emptyList()))
            for (c in item.children) walk(c)
        }
        for (i in items) walk(i)
        return out
    }

    private fun parseDataItem(): DataItemIr {
        val levelText = scanner.consume(CobolTokenType.WORD).text
        val level = levelText.toIntOrNull()
            ?: throw scanner.exception("Expected level number, got '$levelText'")

        val name = if (scanner.current.type == CobolTokenType.WORD
            && scanner.current.text !in DATA_CLAUSE_KEYWORDS
        ) {
            scanner.consume().text
        } else {
            "FILLER"
        }

        var pic: String? = null
        var usage = UsageIr.DISPLAY
        var explicitUsage = false
        var value: ValueSpecIr? = null
        var blankWhenZero = false
        var redefines: String? = null
        var occurs: Int? = null
        val indexedBy = mutableListOf<String>()

        while (!scanner.eof && !isSymbol(".")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            when {
                scanner.tryConsume("PIC") || scanner.tryConsume("PICTURE") -> {
                    scanner.tryConsume("IS")
                    pic = readContiguousPic()
                }
                scanner.tryConsume("BLANK") -> {
                    scanner.tryConsume("WHEN")
                    val zeroTok = scanner.consume(CobolTokenType.WORD).text
                    require(zeroTok in setOf("ZERO", "ZEROS", "ZEROES")) {
                        "Expected ZERO after BLANK WHEN, got '$zeroTok'"
                    }
                    blankWhenZero = true
                }
                scanner.tryConsume("USAGE") -> {
                    scanner.tryConsume("IS")
                    usage = parseUsageWord()
                    explicitUsage = true
                }
                isWord("DISPLAY") || isWord("COMP") || isWord("COMP-3")
                    || isWord("COMP-4") || isWord("BINARY") || isWord("PACKED-DECIMAL")
                    || isWord("COMPUTATIONAL") || isWord("COMPUTATIONAL-3")
                    || isWord("COMPUTATIONAL-4") || isWord("INDEX") -> {
                    usage = parseUsageWord()
                    explicitUsage = true
                }
                scanner.tryConsume("SYNC") || scanner.tryConsume("SYNCHRONIZED") -> {
                    scanner.tryConsume("LEFT") || scanner.tryConsume("RIGHT")
                }
                scanner.tryConsume("JUST") || scanner.tryConsume("JUSTIFIED") -> {
                    scanner.tryConsume("RIGHT")
                }
                scanner.tryConsume("SIGN") -> {
                    scanner.tryConsume("IS")
                    scanner.tryConsume("LEADING") || scanner.tryConsume("TRAILING")
                    if (scanner.tryConsume("SEPARATE")) {
                        scanner.tryConsume("CHARACTER")
                    }
                }
                isWord("LEADING") || isWord("TRAILING") -> {
                    scanner.consume()
                    if (scanner.tryConsume("SEPARATE")) {
                        scanner.tryConsume("CHARACTER")
                    }
                }
                scanner.tryConsume("REDEFINES") -> {
                    redefines = scanner.consume(CobolTokenType.WORD).text
                }
                scanner.tryConsume("OCCURS") -> {
                    val countText = scanner.consume(CobolTokenType.WORD).text
                    occurs = countText.toIntOrNull()
                        ?: throw scanner.exception("Expected OCCURS integer, got '$countText'")
                    scanner.tryConsume("TIMES")
                }
                scanner.tryConsume("INDEXED") -> {
                    scanner.tryConsume("BY")
                    while (!scanner.eof && !isSymbol(".") && scanner.current.text !in DATA_CLAUSE_KEYWORDS) {
                        indexedBy.add(scanner.consume(CobolTokenType.WORD).text)
                        scanner.tryConsume(",")
                    }
                }
                scanner.tryConsume("VALUE") || scanner.tryConsume("VALUES") -> {
                    scanner.tryConsume("IS") || scanner.tryConsume("ARE")
                    value = if (level == 88) parseConditionValues() else parseSingleValue()
                }
                else -> throw scanner.exception(
                    "Unexpected token '${scanner.current.text}' in DATA DIVISION item '$name'"
                )
            }
        }
        scanner.consume(".")

        return DataItemIr(
            level = level,
            name = name,
            pic = pic,
            usage = usage,
            explicitUsage = explicitUsage,
            value = value,
            blankWhenZero = blankWhenZero,
            redefines = redefines,
            occurs = occurs,
            indexedBy = indexedBy,
        )
    }

    private fun parseUsageWord(): UsageIr {
        val tok = scanner.consume(CobolTokenType.WORD).text
        return when (tok) {
            "DISPLAY" -> UsageIr.DISPLAY
            "COMP", "COMP-4", "BINARY", "COMPUTATIONAL", "COMPUTATIONAL-4" -> UsageIr.COMP
            "COMP-3", "PACKED-DECIMAL", "COMPUTATIONAL-3" -> UsageIr.COMP_3
            "INDEX" -> UsageIr.INDEX
            else -> throw scanner.exception("Unsupported USAGE '$tok'")
        }
    }

    private fun readContiguousPic(): String {
        val first = scanner.consume()
        val sb = StringBuilder(first.text)
        var prevEnd = first.pos + first.text.length
        while (!scanner.eof) {
            val next = scanner.current
            if (next.pos != prevEnd) break
            if (next.text == ".") {
                val afterDot = scanner.lookAhead(1)
                if (afterDot.type == CobolTokenType.EOF || afterDot.pos != next.pos + 1) {
                    break
                }
            }
            scanner.consume()
            sb.append(next.text)
            prevEnd = next.pos + next.text.length
        }
        return sb.toString()
    }

    private fun parseSingleValue(): ValueSpecIr {
        val tok = scanner.current
        return when {
            tok.type == CobolTokenType.STRING -> {
                scanner.consume()
                ValueSpecIr.StringLiteral(unquote(tok.text))
            }
            tok.type == CobolTokenType.NUMBER -> {
                scanner.consume()
                ValueSpecIr.NumberLiteral(tok.text)
            }
            tok.text == "+" || tok.text == "-" -> {
                val sign = scanner.consume().text
                val num = scanner.consume().text
                ValueSpecIr.NumberLiteral(sign + num)
            }
            tok.type == CobolTokenType.WORD && tok.text == "ALL" -> {
                scanner.consume()
                parseSingleValue()
            }
            tok.type == CobolTokenType.WORD && (tok.text == "QUOTE" || tok.text == "QUOTES") -> {
                scanner.consume()
                ValueSpecIr.Figurative("QUOTES")
            }
            tok.type == CobolTokenType.WORD && tok.text in FIGURATIVE_NAMES -> {
                scanner.consume()
                ValueSpecIr.Figurative(normalizeFigurative(tok.text))
            }
            tok.type == CobolTokenType.WORD && tok.text.all(Char::isDigit) -> {
                scanner.consume()
                ValueSpecIr.NumberLiteral(tok.text)
            }
            else -> throw scanner.exception("Unsupported VALUE literal '${tok.text}'")
        }
    }

    private fun parseConditionValues(): ValueSpecIr.ConditionValues {
        val entries = mutableListOf<ConditionEntryIr>()
        while (!scanner.eof && !isSymbol(".")) {
            val first = parseSingleValue()
            if (scanner.tryConsume("THRU") || scanner.tryConsume("THROUGH")) {
                val second = parseSingleValue()
                entries.add(ConditionEntryIr.Range(first, second))
            } else {
                entries.add(ConditionEntryIr.Single(first))
            }
            scanner.tryConsume(",")
        }
        return ValueSpecIr.ConditionValues(entries)
    }

    private fun buildDataHierarchy(flat: List<DataItemIr>): List<DataItemIr> {
        class Node(val item: DataItemIr, val children: MutableList<Node> = mutableListOf()) {
            fun toIr(inheritedUsage: UsageIr? = null): DataItemIr {
                val effectiveUsage = if (!item.explicitUsage && inheritedUsage != null && !item.isCondition) {
                    inheritedUsage
                } else {
                    item.usage
                }
                val nextInherited = if (effectiveUsage != UsageIr.DISPLAY) effectiveUsage else null
                return if (children.isEmpty()) {
                    if (effectiveUsage == item.usage) item else item.copy(usage = effectiveUsage)
                } else {
                    item.copy(
                        usage = effectiveUsage,
                        children = children.map { it.toIr(nextInherited) },
                    )
                }
            }
        }

        val roots = mutableListOf<Node>()
        val stack = ArrayDeque<Node>()
        var lastNon88: Node? = null

        for (item in flat) {
            // Preserve pre-built copybook 01-level groups intact
            if (item.copybookClass != null) {
                stack.clear()
                roots.add(Node(item))
                lastNon88 = null
                continue
            }
            val node = Node(item)
            if (item.level == 88) {
                val parent = lastNon88
                    ?: throw IllegalArgumentException("Level-88 '${item.name}' has no preceding field")
                parent.children.add(node)
                continue
            }
            if (item.level == 1 || item.level == 77) {
                stack.clear()
                roots.add(node)
                stack.addLast(node)
            } else {
                while (stack.isNotEmpty() && stack.last().item.level >= item.level) {
                    stack.removeLast()
                }
                if (stack.isEmpty()) {
                    roots.add(node)
                } else {
                    stack.last().children.add(node)
                }
                stack.addLast(node)
            }
            lastNon88 = node
        }
        return roots.map(Node::toIr)
    }

    // --- PROCEDURE DIVISION ---

    private fun parseProcedureDivision(): Pair<List<String>, List<ParagraphIr>> {
        scanner.consume("PROCEDURE")
        scanner.consume("DIVISION")
        val usingParams = mutableListOf<String>()
        if (scanner.tryConsume("USING")) {
            while (!scanner.eof && !isSymbol(".")) {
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
                if (scanner.current.type == CobolTokenType.WORD && scanner.current.text.all(Char::isDigit)) {
                    scanner.consume()
                }
                scanner.consume(".")
                val secStmts = mutableListOf<StatementIr>()
                while (!scanner.eof && !isSectionHeader() && !isParagraphHeader()) {
                    if (scanner.tryConsume(".") || scanner.tryConsume(",") || scanner.tryConsume(";")) continue
                    secStmts.add(parseStatement())
                }
                paragraphs.add(ParagraphIr(secName, secStmts))
                continue
            }
            if (!isParagraphHeader()) {
                throw scanner.exception(
                    "Expected paragraph header, got '${scanner.current.text}'"
                )
            }
            val name = scanner.consume(CobolTokenType.WORD).text
            scanner.consume(".")
            val stmts = mutableListOf<StatementIr>()
            while (!scanner.eof && !isSectionHeader() && !isParagraphHeader()) {
                if (scanner.tryConsume(".") || scanner.tryConsume(",") || scanner.tryConsume(";")) continue
                stmts.add(parseStatement())
            }
            paragraphs.add(ParagraphIr(name, stmts))
        }
        return usingParams to paragraphs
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

    private fun parseStatementsUntil(vararg terminators: String): List<StatementIr> {
        val stmts = mutableListOf<StatementIr>()
        while (!scanner.eof && !isSymbol(".") && !isSectionHeader() && !isParagraphHeader()) {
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

    private fun parseMove(): StatementIr.Move {
        scanner.consume("MOVE")
        val source = parseAtomExpr()
        scanner.consume("TO")
        val targets = mutableListOf<FieldRefIr>()
        targets.add(parseFieldRef())
        while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            targets.add(parseFieldRef())
        }
        return StatementIr.Move(source, targets)
    }

    private fun parseArithTargets(vararg stopWords: String): List<ArithTargetIr> {
        val targets = mutableListOf<ArithTargetIr>()
        while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            if (scanner.current.type == CobolTokenType.WORD && scanner.current.text in stopWords) break
            val ref = parseFieldRef()
            val rounded = scanner.tryConsume("ROUNDED")
            targets.add(ArithTargetIr(ref, rounded))
        }
        return targets
    }

    private fun parseAdd(): StatementIr.Add {
        scanner.consume("ADD")
        val sources = mutableListOf<ExprIr>()
        while (!scanner.eof && !isWord("TO") && !isWord("GIVING")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            sources.add(parseAtomExpr())
        }
        var toTargets = emptyList<ArithTargetIr>()
        var toOperand: ExprIr? = null
        var giving = emptyList<ArithTargetIr>()

        if (scanner.tryConsume("TO")) {
            val firstTo = parseAtomExpr()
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

    private fun parseSubtract(): StatementIr.Subtract {
        scanner.consume("SUBTRACT")
        val sources = mutableListOf<ExprIr>()
        while (!scanner.eof && !isWord("FROM")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            sources.add(parseAtomExpr())
        }
        scanner.consume("FROM")
        val firstFrom = parseAtomExpr()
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
        val source = parseAtomExpr()
        scanner.consume("BY")
        val firstBy = parseAtomExpr()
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
        val first = parseAtomExpr()
        val isBy = when {
            scanner.tryConsume("INTO") -> false
            scanner.tryConsume("BY") -> true
            else -> throw scanner.exception("Expected INTO or BY in DIVIDE")
        }
        val firstSecond = parseAtomExpr()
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

        val remainder = if (scanner.tryConsume("REMAINDER")) parseFieldRef() else null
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
        targets.add(parseFieldRef())
        while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            targets.add(parseFieldRef())
        }
        return StatementIr.Initialize(targets)
    }

    private fun parseCompute(): StatementIr.Compute {
        scanner.consume("COMPUTE")
        val targets = mutableListOf<ArithTargetIr>()
        while (!scanner.eof && !isSymbol("=")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            val ref = parseFieldRef()
            val rounded = scanner.tryConsume("ROUNDED")
            targets.add(ArithTargetIr(ref, rounded))
        }
        scanner.consume("=")
        val expr = parseExpr()
        val (onErr, notOnErr) = parseSizeErrorClauses("END-COMPUTE")
        scanner.tryConsume("END-COMPUTE")
        return StatementIr.Compute(targets, expr, onErr, notOnErr)
    }

    private var insideSizeErrorClause = false

    private fun parseSizeErrorClauses(endKeyword: String): Pair<List<StatementIr>, List<StatementIr>> {
        var onErr = emptyList<StatementIr>()
        var notOnErr = emptyList<StatementIr>()
        val stopSet = arrayOf(
            endKeyword, "NOT", "ELSE", "WHEN",
            "END-ADD", "END-SUBTRACT", "END-MULTIPLY", "END-DIVIDE", "END-COMPUTE",
            "END-IF", "END-EVALUATE", "END-PERFORM", "END-READ",
            "END-STRING", "END-UNSTRING", "END-SEARCH",
        )
        while (!scanner.eof && !isSymbol(".")) {
            if (isWord("ON") || isWord("SIZE")) {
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
                && isWord("NOT")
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
        while (!scanner.eof && !isWord("TO") && !isWord("UP") && !isWord("DOWN")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            targets.add(parseFieldRef())
        }
        return when {
            scanner.tryConsume("TO") -> {
                if (scanner.tryConsume("TRUE")) {
                    StatementIr.SetTrue(targets)
                } else {
                    StatementIr.SetIndex(targets, "TO", parseAtomExpr())
                }
            }
            scanner.tryConsume("UP") -> {
                scanner.consume("BY")
                StatementIr.SetIndex(targets, "UP", parseAtomExpr())
            }
            scanner.tryConsume("DOWN") -> {
                scanner.consume("BY")
                StatementIr.SetIndex(targets, "DOWN", parseAtomExpr())
            }
            else -> throw scanner.exception("Expected TO, UP BY, or DOWN BY in SET")
        }
    }

    private fun parseString(): StatementIr.StringStmt {
        scanner.consume("STRING")
        val parts = mutableListOf<StringPartIr>()
        while (!scanner.eof && !isWord("INTO")) {
            val values = mutableListOf<ExprIr>()
            while (!scanner.eof && !isWord("DELIMITED") && !isWord("INTO")) {
                values.add(parseAtomExpr())
                scanner.tryConsume(",")
            }
            var delim: ExprIr? = null
            if (scanner.tryConsume("DELIMITED")) {
                scanner.tryConsume("BY")
                delim = if (scanner.tryConsume("SIZE")) null else parseAtomExpr()
            }
            for (v in values) {
                parts.add(StringPartIr(v, delim))
            }
        }
        scanner.consume("INTO")
        val into = parseFieldRef()
        var pointer: FieldRefIr? = null
        var onOverflow = emptyList<StatementIr>()
        var notOnOverflow = emptyList<StatementIr>()

        while (!scanner.eof && !isSymbol(".")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            when {
                scanner.tryConsume("WITH") || isWord("POINTER") -> {
                    scanner.consume("POINTER")
                    pointer = parseFieldRef()
                }
                scanner.tryConsume("ON") || isWord("OVERFLOW") -> {
                    scanner.consume("OVERFLOW")
                    onOverflow = parseStatementsUntil("NOT", "END-STRING")
                }
                isWord("NOT") -> {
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
        val source = parseAtomExpr()
        val delimiters = mutableListOf<UnstringDelimIr>()
        if (scanner.tryConsume("DELIMITED")) {
            scanner.tryConsume("BY")
            do {
                val all = scanner.tryConsume("ALL")
                val delimVal = parseAtomExpr()
                delimiters.add(UnstringDelimIr(delimVal, all))
            } while (scanner.tryConsume("OR"))
        }
        scanner.consume("INTO")
        val into = mutableListOf<FieldRefIr>()
        while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()
            && !isWord("WITH") && !isWord("POINTER") && !isWord("TALLYING")
            && !isWord("ON") && !isWord("OVERFLOW") && !isWord("NOT")
        ) {
            into.add(parseFieldRef())
            scanner.tryConsume(",")
        }
        var pointer: FieldRefIr? = null
        var tallying: FieldRefIr? = null
        var onOverflow = emptyList<StatementIr>()
        var notOnOverflow = emptyList<StatementIr>()

        while (!scanner.eof && !isSymbol(".")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            when {
                scanner.tryConsume("WITH") || isWord("POINTER") -> {
                    scanner.consume("POINTER")
                    pointer = parseFieldRef()
                }
                scanner.tryConsume("TALLYING") -> {
                    scanner.tryConsume("IN")
                    tallying = parseFieldRef()
                }
                scanner.tryConsume("ON") || isWord("OVERFLOW") -> {
                    scanner.consume("OVERFLOW")
                    onOverflow = parseStatementsUntil("NOT", "END-UNSTRING")
                }
                isWord("NOT") -> {
                    scanner.consume("NOT")
                    scanner.tryConsume("ON")
                    scanner.consume("OVERFLOW")
                    notOnOverflow = parseStatementsUntil("END-UNSTRING")
                }
                else -> break
            }
        }
        scanner.tryConsume("END-UNSTRING")
        return StatementIr.UnstringStmt(source, delimiters, into, pointer, tallying, onOverflow, notOnOverflow)
    }

    private fun parseInspect(): StatementIr.InspectStmt {
        scanner.consume("INSPECT")
        val target = parseFieldRef()
        val tallying = mutableListOf<InspectTallyIr>()
        val replacing = mutableListOf<InspectReplaceIr>()
        var converting: InspectConvertIr? = null

        fun parseBeforeAfter(): Pair<ExprIr?, ExprIr?> {
            var before: ExprIr? = null
            var after: ExprIr? = null
            while (isWord("BEFORE") || isWord("AFTER")) {
                if (scanner.tryConsume("BEFORE")) {
                    scanner.tryConsume("INITIAL")
                    before = parseAtomExpr()
                } else if (scanner.tryConsume("AFTER")) {
                    scanner.tryConsume("INITIAL")
                    after = parseAtomExpr()
                }
            }
            return before to after
        }

        if (scanner.tryConsume("TALLYING")) {
            while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()
                && !isWord("REPLACING") && !isWord("CONVERTING")
            ) {
                val counter = parseFieldRef()
                scanner.consume("FOR")
                while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()
                    && !isWord("REPLACING") && !isWord("CONVERTING")
                    && (isWord("CHARACTERS") || isWord("ALL") || isWord("LEADING") || isWord("FIRST"))
                ) {
                    val mode = scanner.consume(CobolTokenType.WORD).text
                    val pattern = if (mode == "CHARACTERS") null else parseAtomExpr()
                    val (before, after) = parseBeforeAfter()
                    tallying.add(InspectTallyIr(counter, mode, pattern, before, after))
                }
            }
        }
        if (scanner.tryConsume("REPLACING")) {
            while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()
                && (isWord("CHARACTERS") || isWord("ALL") || isWord("LEADING") || isWord("FIRST"))
            ) {
                val mode = scanner.consume(CobolTokenType.WORD).text
                val pattern = if (mode == "CHARACTERS") null else parseAtomExpr()
                scanner.consume("BY")
                val by = parseAtomExpr()
                val (before, after) = parseBeforeAfter()
                replacing.add(InspectReplaceIr(mode, pattern, by, before, after))
            }
        }
        if (scanner.tryConsume("CONVERTING")) {
            val from = parseAtomExpr()
            scanner.consume("TO")
            val to = parseAtomExpr()
            val (before, after) = parseBeforeAfter()
            converting = InspectConvertIr(from, to, before, after)
        }
        return StatementIr.InspectStmt(target, tallying, replacing, converting)
    }

    private fun parseSearch(): StatementIr.Search {
        scanner.consume("SEARCH")
        val table = parseFieldRef()
        val index = if (scanner.tryConsume("VARYING")) parseFieldRef() else null
        var atEnd = emptyList<StatementIr>()
        if (isWord("AT") || isWord("END")) {
            scanner.tryConsume("AT")
            if (scanner.tryConsume("END")) {
                atEnd = parseStatementsUntil("WHEN", "END-SEARCH")
            }
        }
        val branches = mutableListOf<WhenBranchIr>()
        while (scanner.tryConsume("WHEN")) {
            val cond = parseExpr()
            val body = parseStatementsUntil("WHEN", "END-SEARCH")
            branches.add(WhenBranchIr(cond, body))
        }
        scanner.tryConsume("END-SEARCH")
        return StatementIr.Search(table, index, atEnd, branches)
    }

    private fun parseIf(): StatementIr.If {
        scanner.consume("IF")
        val cond = parseExpr()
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
        val subject = parseExpr()
        val branches = mutableListOf<WhenBranchIr>()
        var otherBranch = emptyList<StatementIr>()
        while (scanner.tryConsume("WHEN")) {
            if (scanner.tryConsume("OTHER")) {
                otherBranch = parseStatementsUntil("END-EVALUATE")
            } else {
                val match = parseExpr()
                val body = parseStatementsUntil("WHEN", "END-EVALUATE")
                branches.add(WhenBranchIr(match, body))
            }
        }
        scanner.tryConsume("END-EVALUATE")
        return StatementIr.Evaluate(subject, branches, otherBranch)
    }

    private fun parsePerform(): StatementIr {
        scanner.consume("PERFORM")
        if (isWord("UNTIL") || isWord("VARYING")) {
            var varying: VaryingIr? = null
            var until: ExprIr? = null
            if (scanner.tryConsume("VARYING")) {
                val variable = parseFieldRef()
                scanner.consume("FROM")
                val from = parseAtomExpr()
                scanner.consume("BY")
                val by = parseAtomExpr()
                scanner.consume("UNTIL")
                val cond = parseExpr()
                varying = VaryingIr(variable, from, by, cond)
            } else if (scanner.tryConsume("UNTIL")) {
                until = parseExpr()
            }
            val body = parseStatementsUntil("END-PERFORM")
            scanner.consume("END-PERFORM")
            return StatementIr.InlinePerform(varying = varying, until = until, body = body)
        }
        val target = scanner.consume(CobolTokenType.WORD).text
        val thru = if (scanner.tryConsume("THRU") || scanner.tryConsume("THROUGH")) {
            scanner.consume(CobolTokenType.WORD).text
        } else {
            null
        }
        var times: ExprIr? = null
        var varying: VaryingIr? = null
        var until: ExprIr? = null
        if (scanner.tryConsume("VARYING")) {
            val variable = parseFieldRef()
            scanner.consume("FROM")
            val from = parseAtomExpr()
            scanner.consume("BY")
            val by = parseAtomExpr()
            scanner.consume("UNTIL")
            val cond = parseExpr()
            varying = VaryingIr(variable, from, by, cond)
        } else if (scanner.tryConsume("UNTIL")) {
            until = parseExpr()
        } else if (!scanner.eof && !isSymbol(".") && !isStatementBoundary()
            && scanner.lookAhead(1).text == "TIMES"
        ) {
            times = parseAtomExpr()
            scanner.consume("TIMES")
        }
        return StatementIr.Perform(target, thru, times, varying, until)
    }

    private fun parseOpen(): StatementIr.Open {
        scanner.consume("OPEN")
        val entries = mutableListOf<Pair<OpenModeIr, List<String>>>()
        while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()) {
            val mode = when {
                scanner.tryConsume("INPUT") -> OpenModeIr.INPUT
                scanner.tryConsume("OUTPUT") -> OpenModeIr.OUTPUT
                scanner.tryConsume("EXTEND") -> OpenModeIr.EXTEND
                else -> throw scanner.exception("Expected INPUT, OUTPUT, or EXTEND in OPEN")
            }
            val names = mutableListOf<String>()
            while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()
                && !isWord("INPUT") && !isWord("OUTPUT") && !isWord("EXTEND")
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
        val into = if (scanner.tryConsume("INTO")) parseFieldRef() else null
        var atEnd = emptyList<StatementIr>()
        var notAtEnd = emptyList<StatementIr>()
        while (!scanner.eof && !isSymbol(".")) {
            if (isWord("AT") || isWord("END")) {
                scanner.tryConsume("AT")
                if (scanner.tryConsume("END")) {
                    atEnd = parseStatementsUntil("NOT", "END-READ")
                    continue
                }
            }
            if (isWord("NOT")) {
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
        val record = parseFieldRef()
        val from = if (scanner.tryConsume("FROM")) parseAtomExpr() else null
        if (scanner.tryConsume("BEFORE") || scanner.tryConsume("AFTER")) {
            scanner.tryConsume("ADVANCING")
            if (!scanner.tryConsume("PAGE")) {
                parseAtomExpr()
                scanner.tryConsume("LINE") || scanner.tryConsume("LINES")
            }
        }
        return StatementIr.Write(record, from)
    }

    private fun parseClose(): StatementIr.Close {
        scanner.consume("CLOSE")
        val names = mutableListOf<String>()
        while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()) {
            names.add(scanner.consume(CobolTokenType.WORD).text)
        }
        return StatementIr.Close(names)
    }

    private fun parseGoTo(): StatementIr.GoTo {
        scanner.consume("GO")
        scanner.tryConsume("TO")
        val target = scanner.consume(CobolTokenType.WORD).text
        return StatementIr.GoTo(target)
    }

    private fun parseCall(): StatementIr.Call {
        scanner.consume("CALL")
        val progTok = scanner.consume(CobolTokenType.STRING)
        val progName = unquote(progTok.text).uppercase()
        val usingArgs = mutableListOf<FieldRefIr>()
        if (scanner.tryConsume("USING")) {
            while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()) {
                scanner.tryConsume("BY")
                scanner.tryConsume("REFERENCE")
                usingArgs.add(parseFieldRef())
                scanner.tryConsume(",")
            }
        }
        scanner.tryConsume("END-CALL")
        return StatementIr.Call(progName, usingArgs)
    }

    private fun parseDisplay(): StatementIr.Display {
        scanner.consume("DISPLAY")
        val items = mutableListOf<ExprIr>()
        while (!scanner.eof && !isSymbol(".") && !isStatementBoundary()) {
            items.add(parseAtomExpr())
        }
        return StatementIr.Display(items)
    }

    // --- Expressions ---

    private fun parseExpr(): ExprIr = parseOrExpr()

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
        val negated = if (isWord("NOT") && looksLikeRelationalAfterNot()) {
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

    private fun parseAtomExpr(): ExprIr {
        val tok = scanner.current
        return when {
            tok.type == CobolTokenType.STRING -> {
                scanner.consume()
                ExprIr.StringLit(unquote(tok.text))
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
                parseAtomExpr()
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

    private fun parseFieldRef(): FieldRefIr {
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
                val len = if (isSymbol(")")) null else arithParser.parseExpression(scanner, Unit)
                scanner.consume(")")
                refMod = RefModIr(first, len)
            } else {
                subscripts.add(first)
                while (!scanner.eof && !isSymbol(")")) {
                    scanner.tryConsume(",")
                    subscripts.add(parseSubscriptExpr())
                }
                scanner.consume(")")
                if (scanner.tryConsume("(")) {
                    val start = arithParser.parseExpression(scanner, Unit)
                    scanner.consume(":")
                    val len = if (isSymbol(")")) null else arithParser.parseExpression(scanner, Unit)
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
        if (base is ExprIr.Ref && (isSymbol("+") || isSymbol("-"))) {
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

    private fun isWord(word: String): Boolean =
        scanner.current.type == CobolTokenType.WORD && scanner.current.text == word

    private fun isSymbol(sym: String): Boolean =
        scanner.current.type == CobolTokenType.SYMBOL && scanner.current.text == sym

    private fun isStatementBoundary(): Boolean {
        val tok = scanner.current
        return tok.type == CobolTokenType.WORD && tok.text in BOUNDARY_KEYWORDS
    }

    private fun unquote(quoted: String): String {
        val quote = quoted.first()
        val inner = quoted.substring(1, quoted.length - 1)
        return inner.replace("$quote$quote", "$quote")
    }

    private fun normalizeFigurative(name: String): String = when (name) {
        "SPACE", "SPACES" -> "SPACES"
        "ZERO", "ZEROS", "ZEROES" -> "ZEROS"
        "LOW-VALUE", "LOW-VALUES" -> "LOW-VALUES"
        "HIGH-VALUE", "HIGH-VALUES" -> "HIGH-VALUES"
        else -> name
    }

    companion object {
        private val DATA_CLAUSE_KEYWORDS = setOf(
            "PIC", "PICTURE", "USAGE", "DISPLAY", "COMP", "COMP-3", "COMP-4",
            "COMPUTATIONAL", "COMPUTATIONAL-3", "COMPUTATIONAL-4", "INDEX",
            "BINARY", "PACKED-DECIMAL", "REDEFINES", "OCCURS", "INDEXED",
            "SYNC", "SYNCHRONIZED", "JUST", "JUSTIFIED", "SIGN", "LEADING", "TRAILING",
            "VALUE", "VALUES", "BLANK",
        )

        private val FIGURATIVE_NAMES = setOf(
            "SPACE", "SPACES", "ZERO", "ZEROS", "ZEROES",
            "LOW-VALUE", "LOW-VALUES", "HIGH-VALUE", "HIGH-VALUES",
        )

        private val STATEMENT_KEYWORDS = setOf(
            "MOVE", "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "INITIALIZE", "COMPUTE", "SET",
            "STRING", "END-STRING", "UNSTRING", "END-UNSTRING", "INSPECT", "SEARCH", "END-SEARCH",
            "IF", "ELSE", "END-IF",
            "EVALUATE", "WHEN", "END-EVALUATE", "PERFORM", "END-PERFORM",
            "OPEN", "READ", "WRITE", "CLOSE", "END-READ",
            "GO", "CALL", "END-CALL",
            "DISPLAY", "EXIT", "GOBACK", "STOP",
            "END-ADD", "END-SUBTRACT", "END-MULTIPLY", "END-DIVIDE", "END-COMPUTE",
        )

        private val BOUNDARY_KEYWORDS = STATEMENT_KEYWORDS + setOf("ON", "SIZE")

        fun parse(
            source: String,
            fixedFormat: Boolean = true,
            copybookResolver: (String) -> String? = { null },
        ): CobolProgramIr = CobolParser(
            CobolLexer.scanner(source, fixedFormat),
            copybookResolver = copybookResolver,
            fixedFormat = fixedFormat,
        ).parseProgram()

        fun parseCopybook(
            source: String,
            fixedFormat: Boolean = true,
            copybookResolver: (String) -> String? = { null },
        ): List<DataItemIr> = CobolParser(
            CobolLexer.scanner(source, fixedFormat),
            copybookResolver = copybookResolver,
            fixedFormat = fixedFormat,
        ).parseCopybook()
    }
}
