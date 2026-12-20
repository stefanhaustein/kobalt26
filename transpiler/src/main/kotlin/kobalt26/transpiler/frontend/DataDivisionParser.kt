package kobalt26.transpiler.frontend

import kobalt26.transpiler.emit.IdentifierMapper
import kobalt26.transpiler.ir.ConditionEntryIr
import kobalt26.transpiler.ir.DataItemIr
import kobalt26.transpiler.ir.FileDescIr
import kobalt26.transpiler.ir.SignModeIr
import kobalt26.transpiler.ir.UsageIr
import kobalt26.transpiler.ir.ValueSpecIr
import org.kobjects.parsek.tokenizer.Scanner

internal class DataDivisionParser(
    private val scanner: Scanner<CobolTokenType>,
    private val copybookResolver: (String) -> String?,
    private val fixedFormat: Boolean,
) {
    fun parseDataDivision(): Triple<List<FileDescIr>, List<DataItemIr>, List<DataItemIr>> {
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

        while (!scanner.eof && !scanner.isWord("PROCEDURE")) {
            if (scanner.isWord("FILE") && scanner.lookAhead(1).text == "SECTION") {
                flushFd()
                scanner.consume("FILE")
                scanner.consume("SECTION")
                scanner.consume(".")
                section = "FILE"
                continue
            }
            if (scanner.isWord("WORKING-STORAGE")) {
                flushFd()
                scanner.consume("WORKING-STORAGE")
                scanner.consume("SECTION")
                scanner.consume(".")
                section = "WS"
                continue
            }
            if (scanner.isWord("LINKAGE")) {
                flushFd()
                scanner.consume("LINKAGE")
                scanner.consume("SECTION")
                scanner.consume(".")
                section = "LINKAGE"
                continue
            }
            if (section == "FILE" && scanner.isWord("FD")) {
                flushFd()
                scanner.consume("FD")
                currentFdName = scanner.consume(CobolTokenType.WORD).text
                while (!scanner.eof && !scanner.isSymbol(".")) {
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

    private fun parseCopyStatement(): List<DataItemIr> {
        val rawName = scanner.consume().text
        val copyName = if (rawName.startsWith("\"") || rawName.startsWith("'")) {
            unquoteCobol(rawName).uppercase()
        } else {
            rawName.uppercase()
        }
        scanner.consume(".")
        val copySource = copybookResolver(copyName)
            ?: throw scanner.exception("Copybook '$copyName' not found")
        val copyParser = DataDivisionParser(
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
        var justifiedRight = false
        var signMode: SignModeIr? = null
        var redefines: String? = null
        var occurs: Int? = null
        val indexedBy = mutableListOf<String>()

        while (!scanner.eof && !scanner.isSymbol(".")) {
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
                scanner.isWord("DISPLAY") || scanner.isWord("COMP") || scanner.isWord("COMP-3")
                    || scanner.isWord("COMP-4") || scanner.isWord("BINARY")
                    || scanner.isWord("PACKED-DECIMAL") || scanner.isWord("COMPUTATIONAL")
                    || scanner.isWord("COMPUTATIONAL-3") || scanner.isWord("COMPUTATIONAL-4")
                    || scanner.isWord("INDEX") -> {
                    usage = parseUsageWord()
                    explicitUsage = true
                }
                scanner.tryConsume("SYNC") || scanner.tryConsume("SYNCHRONIZED") -> {
                    scanner.tryConsume("LEFT") || scanner.tryConsume("RIGHT")
                }
                scanner.tryConsume("JUST") || scanner.tryConsume("JUSTIFIED") -> {
                    scanner.tryConsume("RIGHT")
                    justifiedRight = true
                }
                scanner.tryConsume("SIGN") -> {
                    scanner.tryConsume("IS")
                    signMode = parseSignMode()
                }
                scanner.isWord("LEADING") || scanner.isWord("TRAILING") -> {
                    signMode = parseSignMode()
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
                    while (!scanner.eof && !scanner.isSymbol(".")
                        && scanner.current.text !in DATA_CLAUSE_KEYWORDS
                    ) {
                        indexedBy.add(scanner.consume(CobolTokenType.WORD).text)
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
            justifiedRight = justifiedRight,
            signMode = signMode,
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

    private fun parseSignMode(): SignModeIr {
        val leading = when {
            scanner.tryConsume("LEADING") -> true
            scanner.tryConsume("TRAILING") -> false
            else -> throw scanner.exception(
                "Expected LEADING or TRAILING in SIGN clause, got '${scanner.current.text}'"
            )
        }
        val separate = if (scanner.tryConsume("SEPARATE")) {
            scanner.tryConsume("CHARACTER")
            true
        } else {
            false
        }
        return when {
            leading && separate -> SignModeIr.LEADING_SEPARATE
            leading -> SignModeIr.LEADING
            separate -> SignModeIr.TRAILING_SEPARATE
            else -> SignModeIr.TRAILING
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
                ValueSpecIr.StringLiteral(unquoteCobol(tok.text))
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
                when (val inner = parseSingleValue()) {
                    is ValueSpecIr.StringLiteral -> ValueSpecIr.AllLiteral(inner.text)
                    else -> inner
                }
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
        while (!scanner.eof && !scanner.isSymbol(".")) {
            val first = parseSingleValue()
            if (scanner.tryConsume("THRU") || scanner.tryConsume("THROUGH")) {
                val second = parseSingleValue()
                entries.add(ConditionEntryIr.Range(first, second))
            } else {
                entries.add(ConditionEntryIr.Single(first))
            }
        }
        return ValueSpecIr.ConditionValues(entries)
    }

    private fun buildDataHierarchy(flat: List<DataItemIr>): List<DataItemIr> {
        class Node(val item: DataItemIr, val children: MutableList<Node> = mutableListOf()) {
            fun toIr(
                inheritedUsage: UsageIr? = null,
                inheritedSignMode: SignModeIr? = null,
            ): DataItemIr {
                val effectiveUsage =
                    if (!item.explicitUsage && inheritedUsage != null && !item.isCondition) {
                        inheritedUsage
                    } else {
                        item.usage
                    }
                val effectiveSignMode =
                    if (item.signMode == null && inheritedSignMode != null && !item.isCondition) {
                        inheritedSignMode
                    } else {
                        item.signMode
                    }
                val nextInherited = if (effectiveUsage != UsageIr.DISPLAY) effectiveUsage else null
                return if (children.isEmpty()) {
                    if (effectiveUsage == item.usage && effectiveSignMode == item.signMode) {
                        item
                    } else {
                        item.copy(usage = effectiveUsage, signMode = effectiveSignMode)
                    }
                } else {
                    item.copy(
                        usage = effectiveUsage,
                        signMode = effectiveSignMode,
                        children = children.map { it.toIr(nextInherited, effectiveSignMode) },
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
                val parent = lastNon88 ?: throw IllegalArgumentException(
                    "Level-88 '${item.name}' has no preceding field"
                )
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
        return disambiguateFillers(roots.map(Node::toIr))
    }

    private fun disambiguateFillers(items: List<DataItemIr>): List<DataItemIr> {
        val used = items.mapTo(mutableSetOf()) { it.name }
        var counter = 1
        return items.map { item ->
            val kids = if (item.children.isEmpty()) {
                item.children
            } else {
                disambiguateFillers(item.children)
            }
            val needsSynthetic = item.name == "FILLER" && (
                item.isGroup || item.occurs != null || item.redefines != null || kids.isNotEmpty()
            )
            if (needsSynthetic) {
                while ("FILLER-$counter" in used) counter++
                val synth = "FILLER-${counter++}"
                used.add(synth)
                item.copy(name = synth, isAnonymous = true, children = kids)
            } else if (kids !== item.children) {
                item.copy(children = kids)
            } else {
                item
            }
        }
    }

    companion object {
        private val DATA_CLAUSE_KEYWORDS = setOf(
            "PIC", "PICTURE", "USAGE", "DISPLAY", "COMP", "COMP-3", "COMP-4",
            "COMPUTATIONAL", "COMPUTATIONAL-3", "COMPUTATIONAL-4", "INDEX",
            "BINARY", "PACKED-DECIMAL", "REDEFINES", "OCCURS", "INDEXED",
            "SYNC", "SYNCHRONIZED", "JUST", "JUSTIFIED", "SIGN", "LEADING", "TRAILING",
            "VALUE", "VALUES", "BLANK",
        )
    }
}
