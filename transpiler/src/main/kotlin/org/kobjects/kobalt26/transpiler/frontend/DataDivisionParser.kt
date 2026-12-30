package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.kobalt26.transpiler.ir.ConditionEntryIr
import org.kobjects.kobalt26.transpiler.ir.DataItemIr
import org.kobjects.kobalt26.transpiler.ir.FieldRefIr
import org.kobjects.kobalt26.transpiler.ir.FileDescIr
import org.kobjects.kobalt26.transpiler.ir.LiteralIr
import org.kobjects.kobalt26.transpiler.ir.OccursKeyIr
import org.kobjects.kobalt26.transpiler.ir.SignModeIr
import org.kobjects.kobalt26.transpiler.ir.UsageIr
import org.kobjects.kobalt26.transpiler.ir.ValueSpecIr
import org.kobjects.kobalt26.transpiler.ir.singleCopybookRootOrNull
import org.kobjects.parsek.tokenizer.Scanner

internal class DataDivisionParser(
    private val scanner: Scanner<CobolTokenType>,
    private val copybookResolver: (String) -> String?,
    private val fixedFormat: Boolean,
) {
    private var decimalPointIsComma: Boolean = false

    fun configure(decimalPointIsComma: Boolean) {
        this.decimalPointIsComma = decimalPointIsComma
    }

    private enum class DataSection {
        FILE,
        WS,
        LINKAGE,
    }
    fun parseDataDivision(): Triple<List<FileDescIr>, List<DataItemIr>, List<DataItemIr>> {
        scanner.consume("DATA")
        scanner.consume("DIVISION")
        scanner.consume(".")

        val fileDescs = mutableListOf<FileDescIr>()
        val workingStorageFlat = mutableListOf<DataItemIr>()
        val linkageFlat = mutableListOf<DataItemIr>()

        var section = DataSection.WS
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
                section = DataSection.FILE
                continue
            }
            if (scanner.isWord("WORKING-STORAGE")) {
                flushFd()
                scanner.consume("WORKING-STORAGE")
                scanner.consume("SECTION")
                scanner.consume(".")
                section = DataSection.WS
                continue
            }
            if (scanner.isWord("LINKAGE")) {
                flushFd()
                scanner.consume("LINKAGE")
                scanner.consume("SECTION")
                scanner.consume(".")
                section = DataSection.LINKAGE
                continue
            }
            if (section == DataSection.FILE && scanner.isWord("FD")) {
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
                DataSection.FILE -> currentFdFlat
                DataSection.LINKAGE -> linkageFlat
                DataSection.WS -> workingStorageFlat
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
        ).apply { configure(decimalPointIsComma) }
        val parsed = copyParser.parseCopybook()
        val root = parsed.singleCopybookRootOrNull()
        return if (root != null) {
            listOf(root.copy(copybookRoot = root.name))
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
            && !scanner.isWordIn(DATA_CLAUSE_KEYWORDS)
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
        var renamesTarget: FieldRefIr? = null
        var renamesThru: FieldRefIr? = null
        var occurs: Int? = null
        var occursMin: Int? = null
        var occursDependingOn: FieldRefIr? = null
        val occursKeys = mutableListOf<OccursKeyIr>()
        val indexedBy = mutableListOf<String>()

        while (!scanner.eof && !scanner.isSymbol(".")) {
            when {
                scanner.tryConsumeAny("PIC", "PICTURE") -> {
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
                scanner.isWordIn(USAGE_WORDS.keys) -> {
                    usage = parseUsageWord()
                    explicitUsage = true
                }
                scanner.tryConsumeAny("SYNC", "SYNCHRONIZED") -> {
                    scanner.tryConsumeAny("LEFT", "RIGHT")
                }
                scanner.tryConsumeAny("JUST", "JUSTIFIED") -> {
                    scanner.tryConsume("RIGHT")
                    justifiedRight = true
                }
                scanner.tryConsume("SIGN") -> {
                    scanner.tryConsume("IS")
                    signMode = parseSignMode()
                }
                scanner.isWordIn("LEADING", "TRAILING") -> {
                    signMode = parseSignMode()
                }
                scanner.tryConsume("REDEFINES") -> {
                    redefines = scanner.consume(CobolTokenType.WORD).text
                }
                scanner.tryConsume("RENAMES") -> {
                    renamesTarget = parseQualifiedDataName()
                    if (scanner.tryConsumeAny("THRU", "THROUGH")) {
                        renamesThru = parseQualifiedDataName()
                    }
                }
                scanner.tryConsume("OCCURS") -> {
                    val countText = scanner.consume(CobolTokenType.WORD).text
                    val firstCount = countText.toIntOrNull()
                        ?: throw scanner.exception("Expected OCCURS integer, got '$countText'")
                    if (scanner.tryConsume("TO")) {
                        val maxText = scanner.consume(CobolTokenType.WORD).text
                        val maxCount = maxText.toIntOrNull()
                            ?: throw scanner.exception(
                                "Expected OCCURS max integer, got '$maxText'"
                            )
                        occursMin = firstCount
                        occurs = maxCount
                        scanner.tryConsume("TIMES")
                        if (scanner.tryConsume("DEPENDING")) {
                            scanner.tryConsume("ON")
                            occursDependingOn = parseQualifiedDataName()
                        }
                    } else {
                        occurs = firstCount
                        scanner.tryConsume("TIMES")
                        if (scanner.tryConsume("DEPENDING")) {
                            scanner.tryConsume("ON")
                            occursMin = 0
                            occursDependingOn = parseQualifiedDataName()
                        }
                    }
                }
                scanner.isWordIn("ASCENDING", "DESCENDING") -> {
                    val ascending = scanner.consume().text == "ASCENDING"
                    scanner.tryConsume("KEY")
                    scanner.tryConsume("IS")
                    while (!scanner.eof && !scanner.isSymbol(".")
                        && !scanner.isWordIn(DATA_CLAUSE_KEYWORDS)
                    ) {
                        occursKeys.add(
                            OccursKeyIr(scanner.consume(CobolTokenType.WORD).text, ascending)
                        )
                    }
                }
                scanner.tryConsume("INDEXED") -> {
                    scanner.tryConsume("BY")
                    while (!scanner.eof && !scanner.isSymbol(".")
                        && !scanner.isWordIn(DATA_CLAUSE_KEYWORDS)
                    ) {
                        indexedBy.add(scanner.consume(CobolTokenType.WORD).text)
                    }
                }
                scanner.tryConsumeAny("VALUE", "VALUES") -> {
                    scanner.tryConsumeAny("IS", "ARE")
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
            renamesTarget = renamesTarget,
            renamesThru = renamesThru,
            occurs = occurs,
            occursMin = occursMin,
            occursDependingOn = occursDependingOn,
            occursKeys = occursKeys,
            indexedBy = indexedBy,
        )
    }

    private fun parseQualifiedDataName(): FieldRefIr {
        val name = scanner.consume(CobolTokenType.WORD).text
        val qualifiers = mutableListOf<String>()
        while (scanner.tryConsumeAny("OF", "IN")) {
            qualifiers.add(scanner.consume(CobolTokenType.WORD).text)
        }
        return FieldRefIr(name = name, qualifiers = qualifiers)
    }

    private fun parseUsageWord(): UsageIr {
        val tok = scanner.consume(CobolTokenType.WORD).text
        return USAGE_WORDS[tok] ?: throw scanner.exception("Unsupported USAGE '$tok'")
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

    private fun parseSingleValue(): LiteralIr = tryParseLiteral(scanner, decimalPointIsComma)
        ?: throw scanner.exception("Unsupported VALUE literal '${scanner.current.text}'")

    private fun parseConditionValues(): ValueSpecIr.ConditionValues {
        val entries = mutableListOf<ConditionEntryIr>()
        while (!scanner.eof && !scanner.isSymbol(".")) {
            val first = parseSingleValue()
            if (scanner.tryConsumeAny("THRU", "THROUGH")) {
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
                    if (!item.explicitUsage && inheritedUsage != null
                        && !item.isCondition && !item.isRenames
                    ) {
                        inheritedUsage
                    } else {
                        item.usage
                    }
                val effectiveSignMode =
                    if (item.signMode == null && inheritedSignMode != null
                        && !item.isCondition && !item.isRenames
                    ) {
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
            if (item.copybookRoot != null) {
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
            if (item.level == 66) {
                val root = roots.lastOrNull() ?: throw IllegalArgumentException(
                    "Level-66 '${item.name}' has no preceding 01-level record"
                )
                root.children.add(node)
                lastNon88 = node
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

    companion object {
        private val USAGE_WORDS = mapOf(
            "DISPLAY" to UsageIr.DISPLAY,
            "COMP" to UsageIr.COMP,
            "COMP-4" to UsageIr.COMP,
            "BINARY" to UsageIr.COMP,
            "COMPUTATIONAL" to UsageIr.COMP,
            "COMPUTATIONAL-4" to UsageIr.COMP,
            "COMP-3" to UsageIr.COMP_3,
            "PACKED-DECIMAL" to UsageIr.COMP_3,
            "COMPUTATIONAL-3" to UsageIr.COMP_3,
            "INDEX" to UsageIr.INDEX,
        )

        private val DATA_CLAUSE_KEYWORDS = USAGE_WORDS.keys + setOf(
            "PIC", "PICTURE", "USAGE", "REDEFINES", "RENAMES", "OCCURS",
            "ASCENDING", "DESCENDING", "INDEXED",
            "SYNC", "SYNCHRONIZED", "JUST", "JUSTIFIED", "SIGN", "LEADING", "TRAILING",
            "VALUE", "VALUES", "BLANK",
        )
    }
}
