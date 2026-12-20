package kobalt26.transpiler.emit

import kobalt26.transpiler.ir.AlphabetAtomIr
import kobalt26.transpiler.ir.AlphabetEntryIr
import kobalt26.transpiler.ir.CobolProgramIr
import kobalt26.transpiler.ir.ConditionEntryIr
import kobalt26.transpiler.ir.DataItemIr
import kobalt26.transpiler.ir.FileOrgIr
import kobalt26.transpiler.ir.ParagraphIr
import kobalt26.transpiler.ir.SignModeIr
import kobalt26.transpiler.ir.UsageIr
import kobalt26.transpiler.ir.ValueSpecIr

class KotlinEmitter(
    private val packageName: String,
    private val classNameOverride: String? = null,
) {
    private val bodySb = StringBuilder()
    private val imports = sortedSetOf<String>()
    private val hoistedClasses = mutableListOf<String>()
    private val usedClassNames = mutableSetOf<String>()
    private var rootClassName: String = ""
    private val stmtEmitter = StatementEmitter(::line, ::useImport)

    fun emitCopybook(item: DataItemIr): String {
        reset()
        val className = classNameOverride ?: IdentifierMapper.toClassName(item.name)
        rootClassName = className
        usedClassNames.add(className)

        useImport("kobalt26.runtime.data.CobolGroup")
        line("class $className : CobolGroup() {")
        for (child in item.children) {
            emitDataItem(
                child, listOf(item.name), emptySet(), indent = 1, isLinkage = false, depth = 1,
            )
        }
        line("}")
        return assembleOutput()
    }

    fun emit(program: CobolProgramIr): String {
        reset()
        val className = classNameOverride ?: IdentifierMapper.toClassName(program.programId)
        rootClassName = className
        usedClassNames.add(className)

        useImport("kobalt26.runtime.encoding.CobolEncoding")
        useImport("kobalt26.runtime.io.CobolFileSystem")
        useImport("kobalt26.runtime.io.LocalCobolFileSystem")
        useImport("kobalt26.runtime.proc.CobolProgram")

        val encodingExpr = program.programCollatingAlphabet?.let(::renderAlphabetEncoding)
            ?: "encoding"
        line("class $className(")
        line("    encoding: CobolEncoding = CobolEncoding.ASCII_IBM,")
        line("    output: Appendable = System.out,")
        line("    fileSystem: CobolFileSystem = LocalCobolFileSystem(),")
        line(") : CobolProgram($encodingExpr, output, fileSystem) {")
        line()

        val selectByFile = program.fileSelects.associateBy { it.fileName }
        for (fd in program.fileDescs) {
            for (rec in fd.recordItems) {
                emitDataItem(
                    rec, emptyList(), program.mutableConditions,
                    indent = 1, isLinkage = false, depth = 0,
                )
            }
            val sel = selectByFile[fd.fileName]
                ?: error("FD '${fd.fileName}' has no matching SELECT clause")
            val fileProp = IdentifierMapper.toKotlinIdentifier(fd.fileName)
            val recProp = IdentifierMapper.toKotlinIdentifier(fd.recordItems.first().name)
            useImport("kobalt26.runtime.io.FileOrganization")
            val org = when (sel.organization) {
                FileOrgIr.SEQUENTIAL -> "FileOrganization.SEQUENTIAL"
                FileOrgIr.LINE_SEQUENTIAL -> "FileOrganization.LINE_SEQUENTIAL"
            }
            val statusPart = sel.fileStatus?.let {
                ", fileStatus = { ${stmtEmitter.renderFieldRef(it)} }"
            } ?: ""
            val altPart = if (fd.recordItems.size > 1) {
                val alts = fd.recordItems.drop(1)
                    .joinToString(", ") { IdentifierMapper.toKotlinIdentifier(it.name) }
                ", altRecords = listOf($alts)"
            } else {
                ""
            }
            line(
                "    val $fileProp by cobolFile(" +
                    "assignTo = \"${escapeKotlinString(sel.assignTo)}\", " +
                    "record = $recProp, " +
                    "organization = $org$statusPart$altPart)"
            )
        }
        for (item in program.dataItems) {
            emitDataItem(
                item, emptyList(), program.mutableConditions,
                indent = 1, isLinkage = false, depth = 0,
            )
        }
        for (item in program.linkageItems) {
            emitDataItem(
                item, emptyList(), program.mutableConditions,
                indent = 1, isLinkage = true, depth = 0,
            )
        }
        for (idxName in program.indices) {
            val idxProp = IdentifierMapper.toKotlinIdentifier(idxName)
            line("    val $idxProp by cobolIndex()")
        }
        if (program.usingParams.isNotEmpty()) {
            useImport("kobalt26.runtime.data.CobolItem")
            val refs = program.usingParams.joinToString(", ") {
                IdentifierMapper.toKotlinIdentifier(it)
            }
            line()
            line("    override fun linkageParams(): List<CobolItem> = listOf($refs)")
        }
        val hasData = program.fileDescs.isNotEmpty()
            || program.dataItems.isNotEmpty()
            || program.linkageItems.isNotEmpty()
        if (hasData && program.paragraphs.isNotEmpty()) {
            line()
        }
        val paraEntries = disambiguateParagraphs(program.paragraphs)
        if (paraEntries.isNotEmpty()) {
            emitProcedureRegistration(paraEntries)
            line()
        }
        for ((idx, entry) in paraEntries.withIndex()) {
            if (idx > 0) line()
            stmtEmitter.emitParagraph(entry.para, indent = 1, fnName = entry.fnName)
        }
        line("}")
        return assembleOutput()
    }

    private data class ParagraphEntry(
        val para: ParagraphIr,
        val fnName: String,
        val isDuplicate: Boolean,
    )

    private fun disambiguateParagraphs(paragraphs: List<ParagraphIr>): List<ParagraphEntry> {
        val counts = mutableMapOf<String, Int>()
        return paragraphs.map { para ->
            val base = IdentifierMapper.toKotlinIdentifier(para.name)
            val n = counts.merge(base, 1, Int::plus)!!
            val fnName = if (n == 1) base else "${base}_$n"
            ParagraphEntry(para, fnName, n > 1)
        }
    }

    private fun reset() {
        bodySb.clear()
        imports.clear()
        hoistedClasses.clear()
        usedClassNames.clear()
    }

    private fun useImport(fqcn: String) {
        imports.add(fqcn)
    }

    private fun assembleOutput(): String {
        val out = StringBuilder()
        out.append("@file:Suppress(\"PropertyName\", \"FunctionName\")\n\n")
        if (packageName.isNotEmpty()) {
            out.append("package ").append(packageName).append("\n\n")
        }
        for (imp in imports) {
            out.append("import ").append(imp).append('\n')
        }
        if (imports.isNotEmpty()) {
            out.append('\n')
        }
        out.append(bodySb)
        for (hoisted in hoistedClasses) {
            out.append('\n').append(hoisted)
        }
        return out.toString()
    }

    private fun emitProcedureRegistration(entries: List<ParagraphEntry>) {
        fun regLine(entry: ParagraphEntry): String {
            val fn = if (entry.para.isSection) "section" else "paragraph"
            return if (entry.isDuplicate) {
                "        $fn(::${entry.fnName}, name = \"${entry.para.name}\")"
            } else {
                "        $fn(::${entry.fnName})"
            }
        }
        val chunkSize = 80
        if (entries.size <= chunkSize) {
            line("    override fun registerProcedure() {")
            for (entry in entries) {
                line(regLine(entry))
            }
            line("    }")
        } else {
            val chunks = entries.chunked(chunkSize)
            line("    override fun registerProcedure() {")
            for (i in chunks.indices) {
                line("        registerProcedure$i()")
            }
            line("    }")
            for ((i, chunk) in chunks.withIndex()) {
                line()
                line("    private fun registerProcedure$i() {")
                for (entry in chunk) {
                    line(regLine(entry))
                }
                line("    }")
            }
        }
    }

    private fun allocateUniqueClassName(base: String): String {
        if (usedClassNames.add(base)) return base
        var n = 2
        while (!usedClassNames.add("${base}_$n")) n++
        return "${base}_$n"
    }

    private fun emitDataItem(
        item: DataItemIr,
        ancestors: List<String>,
        mutableConditions: Set<List<String>>,
        indent: Int,
        isLinkage: Boolean,
        depth: Int = 0,
    ) {
        val pad = "    ".repeat(indent)
        if (item.name == "FILLER" && item.pic != null) {
            val args = buildPicArgs(
                item.pic, item.usage, item.value, item.blankWhenZero, item.justifiedRight,
                item.signMode,
            )
            line("${pad}init { filler($args) }")
            return
        }

        val propName = IdentifierMapper.toKotlinIdentifier(item.name)
        val path = ancestors + item.name

        if (item.isIndex) {
            line("${pad}val $propName by cobolIndex()")
            return
        }

        if (item.isGroup) {
            val groupClass = if (item.copybookClass != null) {
                item.copybookClass
            } else if (depth >= 2) {
                // Hoist deeply nested groups to top-level classes to keep .class filenames short
                useImport("kobalt26.runtime.data.CobolGroup")
                val hoistedName = allocateUniqueClassName(
                    "${rootClassName}_${IdentifierMapper.toClassName(item.name)}"
                )
                val savedLength = bodySb.length
                line("class $hoistedName : CobolGroup() {")
                for (child in item.children) {
                    if (child.isCondition) continue
                    emitDataItem(
                        child, path, mutableConditions,
                        indent = 1, isLinkage = false, depth = depth + 1,
                    )
                }
                line("}")
                hoistedClasses.add(bodySb.substring(savedLength))
                bodySb.setLength(savedLength)
                hoistedName
            } else {
                useImport("kobalt26.runtime.data.CobolGroup")
                val localName = IdentifierMapper.toClassName(item.name)
                line("${pad}class $localName : CobolGroup() {")
                for (child in item.children) {
                    if (child.isCondition) continue
                    emitDataItem(
                        child, path, mutableConditions,
                        indent = indent + 1, isLinkage = false, depth = depth + 1,
                    )
                }
                line("$pad}")
                localName
            }
            val delegate = when {
                isLinkage && item.occurs != null -> "linkageOccurs(${item.occurs}, ::$groupClass)"
                isLinkage -> "linkageGroup(::$groupClass)"
                item.redefines != null && item.occurs != null -> {
                    val target = IdentifierMapper.toKotlinIdentifier(item.redefines)
                    "redefinesOccurs($target, ${item.occurs}, ::$groupClass)"
                }
                item.redefines != null -> {
                    val target = IdentifierMapper.toKotlinIdentifier(item.redefines)
                    "redefines($target, ::$groupClass)"
                }
                item.occurs != null -> "occurs(${item.occurs}, ::$groupClass)"
                else -> {
                    val valPart = if (!isLinkage && item.value != null) {
                        ", value = ${renderValue(item.value)}"
                    } else {
                        ""
                    }
                    "group(::$groupClass$valPart)"
                }
            }
            line("${pad}val $propName by $delegate")
            for (cond in item.children.filter { it.isCondition }) {
                emitCondition88(
                    cond, propName, ancestors, mutableConditions, indent,
                    isTableTarget = item.occurs != null,
                )
            }
        } else {
            val args = buildPicArgs(
                requireNotNull(item.pic),
                item.usage,
                if (isLinkage) null else item.value,
                item.blankWhenZero,
                item.justifiedRight,
                item.signMode,
            )
            val delegate = when {
                isLinkage && item.occurs != null -> "linkageOccurs(${item.occurs}, $args)"
                isLinkage -> "linkagePic($args)"
                item.redefines != null && item.occurs != null -> {
                    val target = IdentifierMapper.toKotlinIdentifier(item.redefines)
                    "redefinesOccurs($target, ${item.occurs}, $args)"
                }
                item.redefines != null -> {
                    val target = IdentifierMapper.toKotlinIdentifier(item.redefines)
                    "redefines($target, $args)"
                }
                item.occurs != null -> "occurs(${item.occurs}, $args)"
                else -> "pic($args)"
            }
            line("${pad}val $propName by $delegate")
            for (cond in item.children.filter { it.isCondition }) {
                emitCondition88(
                    cond, propName, ancestors, mutableConditions, indent,
                    isTableTarget = item.occurs != null,
                )
            }
        }
    }

    private fun emitCondition88(
        cond: DataItemIr,
        parentProp: String,
        ancestors: List<String>,
        mutableConditions: Set<List<String>>,
        indent: Int,
        isTableTarget: Boolean = false,
    ) {
        val pad = "    ".repeat(indent)
        val emitName = cond.kotlinName
        val condName = IdentifierMapper.toKotlinIdentifier(emitName)
        val condPath = ancestors + emitName
        val kw = if (!isTableTarget && condPath in mutableConditions) "var" else "val"
        val entries = (cond.value as? ValueSpecIr.ConditionValues)?.entries.orEmpty()
        val renderedEntries = entries.joinToString(", ") { entry ->
            when (entry) {
                is ConditionEntryIr.Single -> renderValue(entry.value)
                is ConditionEntryIr.Range -> renderConditionRange(entry.from, entry.to)
            }
        }
        line("$pad$kw $condName by cond88($parentProp, $renderedEntries)")
    }

    private fun renderConditionRange(from: ValueSpecIr, to: ValueSpecIr): String {
        if (from is ValueSpecIr.NumberLiteral && to is ValueSpecIr.NumberLiteral) {
            val f = stmtEmitter.renderNumberLiteral(from.text)
            val t = stmtEmitter.renderNumberLiteral(to.text)
            if (f.startsWith("BigDecimal(") == t.startsWith("BigDecimal(")) {
                return "$f..$t"
            }
        }
        if (from is ValueSpecIr.StringLiteral && to is ValueSpecIr.StringLiteral) {
            return "${renderValue(from)}..${renderValue(to)}"
        }
        useImport("kobalt26.runtime.data.thru")
        return "thru(${renderValue(from)}, ${renderValue(to)})"
    }

    private fun buildPicArgs(
        pic: String,
        usage: UsageIr,
        value: ValueSpecIr?,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
        signMode: SignModeIr? = null,
    ): String {
        val parts = mutableListOf("\"${escapeKotlinString(pic)}\"")
        when (usage) {
            UsageIr.DISPLAY, UsageIr.INDEX -> {}
            UsageIr.COMP -> {
                useImport("kobalt26.runtime.data.COMP")
                parts.add("usage = COMP")
            }
            UsageIr.COMP_3 -> {
                useImport("kobalt26.runtime.data.COMP_3")
                parts.add("usage = COMP_3")
            }
        }
        if (value != null) {
            parts.add("value = ${renderValue(value)}")
        }
        if (blankWhenZero) {
            parts.add("blankWhenZero = true")
        }
        if (justifiedRight) {
            parts.add("justifiedRight = true")
        }
        if (signMode != null
            && signMode != SignModeIr.TRAILING
            && usage == UsageIr.DISPLAY
            && pic.trim().uppercase().startsWith("S")
        ) {
            useImport("kobalt26.runtime.data.SignMode")
            parts.add("signMode = SignMode.${signMode.name}")
        }
        return parts.joinToString(", ")
    }

    private fun renderValue(value: ValueSpecIr): String = when (value) {
        is ValueSpecIr.StringLiteral -> "\"${escapeKotlinString(value.text)}\""
        is ValueSpecIr.AllLiteral -> stmtEmitter.renderAllLiteral(value.text)
        is ValueSpecIr.NumberLiteral -> stmtEmitter.renderNumberLiteral(value.text)
        is ValueSpecIr.Figurative -> stmtEmitter.renderFigurative(value.name)
        is ValueSpecIr.ConditionValues -> error("Unexpected nested ConditionValues")
    }

    private fun renderAlphabetEncoding(entries: List<AlphabetEntryIr>): String {
        val args = entries.joinToString(", ") { entry ->
            when (entry) {
                is AlphabetEntryIr.Single -> renderAlphabetAtom(entry.atom)
                is AlphabetEntryIr.Range -> {
                    useImport("kobalt26.runtime.encoding.alphabetThru")
                    "alphabetThru(${renderAlphabetAtom(entry.from)}, " +
                        "${renderAlphabetAtom(entry.to)})"
                }
                is AlphabetEntryIr.Also -> {
                    useImport("kobalt26.runtime.encoding.also")
                    "also(${entry.atoms.joinToString(", ", transform = ::renderAlphabetAtom)})"
                }
            }
        }
        return "encoding.withAlphabet($args)"
    }

    private fun renderAlphabetAtom(atom: AlphabetAtomIr): String = when (atom) {
        is AlphabetAtomIr.Literal -> "\"${escapeKotlinString(atom.text)}\""
        is AlphabetAtomIr.Ordinal -> atom.value.toString()
        is AlphabetAtomIr.Figurative -> stmtEmitter.renderFigurative(atom.name)
    }

    private fun line(text: String = "") {
        bodySb.append(text).append('\n')
    }
}
