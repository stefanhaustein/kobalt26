package kobalt26.transpiler.frontend

import kobalt26.transpiler.ir.CobolProgramIr
import kobalt26.transpiler.ir.ConditionEntryIr
import kobalt26.transpiler.ir.DataItemIr
import kobalt26.transpiler.ir.ExprIr
import kobalt26.transpiler.ir.FieldRefIr
import kobalt26.transpiler.ir.ParagraphIr
import kobalt26.transpiler.ir.StatementIr
import kobalt26.transpiler.ir.SymbolResolver
import kobalt26.transpiler.ir.UsageIr
import kobalt26.transpiler.ir.ValueSpecIr
import kobalt26.transpiler.ir.VaryingIr
import kobalt26.transpiler.ir.WhenBranchIr
import org.kobjects.parsek.expression.Operator
import org.kobjects.parsek.expression.PrattParser
import org.kobjects.parsek.tokenizer.Scanner

class CobolParser(private val scanner: Scanner<CobolTokenType>) {

    private val exprParser = PrattParser<Scanner<CobolTokenType>, Unit, ExprIr>(
        parsePrimary = { s, _ -> parsePrimaryExpr(s) },
        buildUnary = { _, _, op, operand -> ExprIr.Unary(op, operand) },
        buildBinary = { _, _, op, left, right -> ExprIr.Binary(op, left, right) },
        Operator.Infix(1, "OR"),
        Operator.Infix(2, "AND"),
        Operator.Prefix(3, "NOT"),
        Operator.Infix(4, "=", "<>", "<", "<=", ">", ">="),
        Operator.Infix(5, "+", "-"),
        Operator.Infix(6, "*", "/"),
        Operator.Prefix(7, "+", "-"),
    )

    fun parseProgram(): CobolProgramIr {
        val programId = parseIdentificationDivision()
        val dataItems = if (isWord("DATA")) {
            parseDataDivision()
        } else {
            emptyList()
        }
        val paragraphs = if (isWord("PROCEDURE")) {
            parseProcedureDivision()
        } else {
            emptyList()
        }
        val raw = CobolProgramIr(programId, dataItems, paragraphs)
        return SymbolResolver(raw).resolve()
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
        if (isWord("ENVIRONMENT")) {
            while (!scanner.eof && !isWord("DATA") && !isWord("PROCEDURE")) {
                scanner.consume()
            }
        }
        return id
    }

    private fun parseDataDivision(): List<DataItemIr> {
        scanner.consume("DATA")
        scanner.consume("DIVISION")
        scanner.consume(".")

        val flat = mutableListOf<DataItemIr>()
        while (!scanner.eof && !isWord("PROCEDURE")) {
            if (isWord("WORKING-STORAGE")) {
                scanner.consume("WORKING-STORAGE")
                scanner.consume("SECTION")
                scanner.consume(".")
                continue
            }
            flat.add(parseDataItem())
        }
        return buildDataHierarchy(flat)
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
        var value: ValueSpecIr? = null
        var redefines: String? = null
        var occurs: Int? = null

        while (!scanner.eof && !isSymbol(".")) {
            when {
                scanner.tryConsume("PIC") || scanner.tryConsume("PICTURE") -> {
                    scanner.tryConsume("IS")
                    pic = readContiguousPic()
                }
                scanner.tryConsume("USAGE") -> {
                    scanner.tryConsume("IS")
                    usage = parseUsageWord()
                }
                isWord("DISPLAY") || isWord("COMP") || isWord("COMP-3")
                    || isWord("COMP-4") || isWord("BINARY") || isWord("PACKED-DECIMAL") -> {
                    usage = parseUsageWord()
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
            value = value,
            redefines = redefines,
            occurs = occurs,
        )
    }

    private fun parseUsageWord(): UsageIr {
        val tok = scanner.consume(CobolTokenType.WORD).text
        return when (tok) {
            "DISPLAY" -> UsageIr.DISPLAY
            "COMP", "COMP-4", "BINARY" -> UsageIr.COMP
            "COMP-3", "PACKED-DECIMAL" -> UsageIr.COMP_3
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
            fun toIr(): DataItemIr = item.copy(children = children.map(Node::toIr))
        }

        val roots = mutableListOf<Node>()
        val stack = ArrayDeque<Node>()
        var lastNon88: Node? = null

        for (item in flat) {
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

    private fun parseProcedureDivision(): List<ParagraphIr> {
        scanner.consume("PROCEDURE")
        scanner.consume("DIVISION")
        scanner.consume(".")

        val paragraphs = mutableListOf<ParagraphIr>()
        while (!scanner.eof) {
            if (!isParagraphHeader()) {
                throw scanner.exception(
                    "Expected paragraph header, got '${scanner.current.text}'"
                )
            }
            val name = scanner.consume(CobolTokenType.WORD).text
            scanner.consume(".")
            val stmts = mutableListOf<StatementIr>()
            while (!scanner.eof && !isParagraphHeader()) {
                if (scanner.tryConsume(".")) continue
                stmts.add(parseStatement())
            }
            paragraphs.add(ParagraphIr(name, stmts))
        }
        return paragraphs
    }

    private fun isParagraphHeader(): Boolean {
        val curr = scanner.current
        if (curr.type != CobolTokenType.WORD) return false
        if (curr.text in STATEMENT_KEYWORDS) return false
        return scanner.lookAhead(1).text == "."
    }

    private fun parseStatementsUntil(vararg terminators: String): List<StatementIr> {
        val stmts = mutableListOf<StatementIr>()
        while (!scanner.eof && !isSymbol(".") && !isParagraphHeader()) {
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
            "COMPUTE" -> parseCompute()
            "SET" -> parseSet()
            "IF" -> parseIf()
            "EVALUATE" -> parseEvaluate()
            "PERFORM" -> parsePerform()
            "GO" -> parseGoTo()
            "DISPLAY" -> parseDisplay()
            "EXIT" -> {
                scanner.consume("EXIT")
                StatementIr.Exit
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
            targets.add(parseFieldRef())
        }
        return StatementIr.Move(source, targets)
    }

    private fun parseAdd(): StatementIr.Add {
        scanner.consume("ADD")
        val source = parseAtomExpr()
        scanner.consume("TO")
        val target = parseFieldRef()
        val rounded = scanner.tryConsume("ROUNDED")
        val onSizeError = parseOptionalOnSizeError("END-ADD")
        scanner.tryConsume("END-ADD")
        return StatementIr.Add(source, target, rounded, onSizeError)
    }

    private fun parseSubtract(): StatementIr.Subtract {
        scanner.consume("SUBTRACT")
        val source = parseAtomExpr()
        scanner.consume("FROM")
        val target = parseFieldRef()
        val rounded = scanner.tryConsume("ROUNDED")
        val onSizeError = parseOptionalOnSizeError("END-SUBTRACT")
        scanner.tryConsume("END-SUBTRACT")
        return StatementIr.Subtract(source, target, rounded, onSizeError)
    }

    private fun parseCompute(): StatementIr.Compute {
        scanner.consume("COMPUTE")
        val target = parseFieldRef()
        val rounded = scanner.tryConsume("ROUNDED")
        scanner.consume("=")
        val expr = parseExpr()
        val onSizeError = parseOptionalOnSizeError("END-COMPUTE")
        scanner.tryConsume("END-COMPUTE")
        return StatementIr.Compute(target, expr, rounded, onSizeError)
    }

    private fun parseOptionalOnSizeError(endKeyword: String): List<StatementIr> {
        val hasOn = scanner.tryConsume("ON")
        if (hasOn || isWord("SIZE")) {
            scanner.consume("SIZE")
            scanner.consume("ERROR")
            return parseStatementsUntil(endKeyword, "NOT", "ELSE", "END-IF", "WHEN", "END-EVALUATE")
        }
        return emptyList()
    }

    private fun parseSet(): StatementIr.SetTrue {
        scanner.consume("SET")
        val target = parseFieldRef()
        scanner.consume("TO")
        scanner.consume("TRUE")
        return StatementIr.SetTrue(target)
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

    private fun parsePerform(): StatementIr.Perform {
        scanner.consume("PERFORM")
        val target = scanner.consume(CobolTokenType.WORD).text
        val thru = if (scanner.tryConsume("THRU") || scanner.tryConsume("THROUGH")) {
            scanner.consume(CobolTokenType.WORD).text
        } else {
            null
        }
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
        return StatementIr.Perform(target, thru, varying, until)
    }

    private fun parseGoTo(): StatementIr.GoTo {
        scanner.consume("GO")
        scanner.tryConsume("TO")
        val target = scanner.consume(CobolTokenType.WORD).text
        return StatementIr.GoTo(target)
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

    private fun parseExpr(): ExprIr = exprParser.parseExpression(scanner, Unit)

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
        val subscript = if (scanner.tryConsume("(")) {
            val idx = parseExpr()
            scanner.consume(")")
            idx
        } else {
            null
        }
        return FieldRefIr(name = name, qualifiers = qualifiers, subscript = subscript)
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
            "BINARY", "PACKED-DECIMAL", "REDEFINES", "OCCURS", "VALUE", "VALUES",
        )

        private val FIGURATIVE_NAMES = setOf(
            "SPACE", "SPACES", "ZERO", "ZEROS", "ZEROES",
            "LOW-VALUE", "LOW-VALUES", "HIGH-VALUE", "HIGH-VALUES",
        )

        private val STATEMENT_KEYWORDS = setOf(
            "MOVE", "ADD", "SUBTRACT", "COMPUTE", "SET", "IF", "ELSE", "END-IF",
            "EVALUATE", "WHEN", "END-EVALUATE", "PERFORM", "GO", "DISPLAY", "EXIT", "STOP",
            "END-ADD", "END-SUBTRACT", "END-COMPUTE",
        )

        private val BOUNDARY_KEYWORDS = STATEMENT_KEYWORDS + setOf("ON", "SIZE")

        fun parse(source: String, fixedFormat: Boolean = true): CobolProgramIr =
            CobolParser(CobolLexer.scanner(source, fixedFormat)).parseProgram()
    }
}
