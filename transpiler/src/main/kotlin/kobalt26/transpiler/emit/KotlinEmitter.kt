package kobalt26.transpiler.emit

import kobalt26.transpiler.ir.ArithTargetIr
import kobalt26.transpiler.ir.CobolProgramIr
import kobalt26.transpiler.ir.ConditionEntryIr
import kobalt26.transpiler.ir.DataItemIr
import kobalt26.transpiler.ir.ExprIr
import kobalt26.transpiler.ir.FieldRefIr
import kobalt26.transpiler.ir.FileOrgIr
import kobalt26.transpiler.ir.OpenModeIr
import kobalt26.transpiler.ir.ParagraphIr
import kobalt26.transpiler.ir.StatementIr
import kobalt26.transpiler.ir.UsageIr
import kobalt26.transpiler.ir.ValueSpecIr

class KotlinEmitter(
    private val packageName: String,
    private val classNameOverride: String? = null,
) {
    private val sb = StringBuilder()
    private val hoistedClasses = mutableListOf<String>()
    private val usedClassNames = mutableSetOf<String>()
    private var rootClassName: String = ""

    fun emitCopybook(item: DataItemIr): String {
        sb.clear()
        hoistedClasses.clear()
        usedClassNames.clear()
        val className = classNameOverride ?: IdentifierMapper.toClassName(item.name)
        rootClassName = className
        usedClassNames.add(className)

        emitHeader(includeProgramImports = false)
        line("class $className : CobolGroup() {")
        for (child in item.children) {
            emitDataItem(child, listOf(item.name), emptySet(), indent = 1, isLinkage = false, depth = 1)
        }
        line("}")
        for (hoisted in hoistedClasses) {
            line()
            sb.append(hoisted)
        }
        return sb.toString()
    }

    fun emit(program: CobolProgramIr): String {
        sb.clear()
        hoistedClasses.clear()
        usedClassNames.clear()
        val className = classNameOverride ?: IdentifierMapper.toClassName(program.programId)
        rootClassName = className
        usedClassNames.add(className)

        emitHeader(includeProgramImports = true)
        line("class $className(")
        line("    encoding: CobolEncoding = CobolEncoding.ASCII_IBM,")
        line("    output: Appendable = System.out,")
        line("    fileSystem: CobolFileSystem = LocalCobolFileSystem(),")
        line(") : CobolProgram(encoding, output, fileSystem) {")
        line()

        val selectByFile = program.fileSelects.associateBy { it.fileName }
        for (fd in program.fileDescs) {
            for (rec in fd.recordItems) {
                emitDataItem(rec, emptyList(), program.mutableConditions, indent = 1, isLinkage = false, depth = 0)
            }
            val sel = selectByFile[fd.fileName]
                ?: error("FD '${fd.fileName}' has no matching SELECT clause")
            val fileProp = IdentifierMapper.toKotlinIdentifier(fd.fileName)
            val recProp = IdentifierMapper.toKotlinIdentifier(fd.recordItems.first().name)
            val org = when (sel.organization) {
                FileOrgIr.SEQUENTIAL -> "FileOrganization.SEQUENTIAL"
                FileOrgIr.LINE_SEQUENTIAL -> "FileOrganization.LINE_SEQUENTIAL"
            }
            val statusPart = sel.fileStatus?.let { ", fileStatus = { ${renderFieldRef(it)} }" } ?: ""
            val altPart = if (fd.recordItems.size > 1) {
                val alts = fd.recordItems.drop(1)
                    .joinToString(", ") { IdentifierMapper.toKotlinIdentifier(it.name) }
                ", altRecords = listOf($alts)"
            } else {
                ""
            }
            line(
                "    val $fileProp by cobolFile(" +
                    "assignTo = \"${escapeString(sel.assignTo)}\", " +
                    "record = $recProp, " +
                    "organization = $org$statusPart$altPart)"
            )
        }
        for (item in program.dataItems) {
            emitDataItem(item, emptyList(), program.mutableConditions, indent = 1, isLinkage = false, depth = 0)
        }
        for (item in program.linkageItems) {
            emitDataItem(item, emptyList(), program.mutableConditions, indent = 1, isLinkage = true, depth = 0)
        }
        for (idxName in program.indices) {
            val idxProp = IdentifierMapper.toKotlinIdentifier(idxName)
            line("    val $idxProp by cobolIndex()")
        }
        if (program.usingParams.isNotEmpty()) {
            val refs = program.usingParams.joinToString(", ") {
                IdentifierMapper.toKotlinIdentifier(it)
            }
            line()
            line("    override fun linkageParams(): List<CobolItem> = listOf($refs)")
        }
        if ((program.fileDescs.isNotEmpty() || program.dataItems.isNotEmpty() || program.linkageItems.isNotEmpty())
            && program.paragraphs.isNotEmpty()
        ) {
            line()
        }
        if (program.paragraphs.isNotEmpty()) {
            emitProcedureRegistration(program.paragraphs)
            line()
        }
        for ((idx, para) in program.paragraphs.withIndex()) {
            if (idx > 0) line()
            emitParagraph(para, indent = 1)
        }
        line("}")
        for (hoisted in hoistedClasses) {
            line()
            sb.append(hoisted)
        }
        return sb.toString()
    }

    private fun emitProcedureRegistration(paragraphs: List<ParagraphIr>) {
        val chunkSize = 80
        if (paragraphs.size <= chunkSize) {
            line("    override fun registerProcedure() {")
            for (para in paragraphs) {
                val fnName = IdentifierMapper.toKotlinIdentifier(para.name)
                line("        paragraph(::$fnName)")
            }
            line("    }")
        } else {
            val chunks = paragraphs.chunked(chunkSize)
            line("    override fun registerProcedure() {")
            for (i in chunks.indices) {
                line("        registerProcedure$i()")
            }
            line("    }")
            for ((i, chunk) in chunks.withIndex()) {
                line()
                line("    private fun registerProcedure$i() {")
                for (para in chunk) {
                    val fnName = IdentifierMapper.toKotlinIdentifier(para.name)
                    line("        paragraph(::$fnName)")
                }
                line("    }")
            }
        }
    }

    private fun emitHeader(includeProgramImports: Boolean) {
        line("@file:Suppress(\"PropertyName\", \"FunctionName\")")
        line()
        if (packageName.isNotEmpty()) {
            line("package $packageName")
            line()
        }
        line("import kobalt26.runtime.data.COMP")
        line("import kobalt26.runtime.data.COMP_3")
        line("import kobalt26.runtime.data.CobolGroup")
        if (includeProgramImports) {
            line("import kobalt26.runtime.data.CobolItem")
        }
        line("import kobalt26.runtime.data.HIGH_VALUES")
        line("import kobalt26.runtime.data.LOW_VALUES")
        line("import kobalt26.runtime.data.QUOTES")
        line("import kobalt26.runtime.data.SPACES")
        line("import kobalt26.runtime.data.ZEROS")
        if (includeProgramImports) {
            line("import kobalt26.runtime.encoding.CobolEncoding")
            line("import kobalt26.runtime.io.CobolFileSystem")
            line("import kobalt26.runtime.io.FileOrganization")
            line("import kobalt26.runtime.io.LocalCobolFileSystem")
            line("import kobalt26.runtime.ops.InspectMode")
            line("import kobalt26.runtime.ops.StringPart")
            line("import kobalt26.runtime.ops.UnstringDelimiter")
            line("import kobalt26.runtime.proc.CobolProgram")
        }
        line("import java.math.BigDecimal")
        line()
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
        if (item.isFiller && item.pic != null) {
            val args = buildPicArgs(item.pic, item.usage, item.value, item.blankWhenZero)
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
                val hoistedName = allocateUniqueClassName(
                    "${rootClassName}_${IdentifierMapper.toClassName(item.name)}"
                )
                val savedLength = sb.length
                line("class $hoistedName : CobolGroup() {")
                for (child in item.children) {
                    emitDataItem(child, path, mutableConditions, indent = 1, isLinkage = false, depth = depth + 1)
                }
                line("}")
                hoistedClasses.add(sb.substring(savedLength))
                sb.setLength(savedLength)
                hoistedName
            } else {
                val localName = IdentifierMapper.toClassName(item.name)
                line("${pad}class $localName : CobolGroup() {")
                for (child in item.children) {
                    emitDataItem(child, path, mutableConditions, indent + 1, isLinkage = false, depth = depth + 1)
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
                else -> "group(::$groupClass)"
            }
            line("${pad}val $propName by $delegate")
        } else {
            val args = buildPicArgs(
                requireNotNull(item.pic),
                item.usage,
                if (isLinkage) null else item.value,
                item.blankWhenZero,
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
                emitCondition88(cond, propName, ancestors, mutableConditions, indent)
            }
        }
    }

    private fun emitCondition88(
        cond: DataItemIr,
        parentProp: String,
        ancestors: List<String>,
        mutableConditions: Set<List<String>>,
        indent: Int,
    ) {
        val pad = "    ".repeat(indent)
        val condName = IdentifierMapper.toKotlinIdentifier(cond.name)
        val condPath = ancestors + cond.name
        val kw = if (condPath in mutableConditions) "var" else "val"
        val entries = (cond.value as? ValueSpecIr.ConditionValues)?.entries.orEmpty()
        val renderedEntries = entries.joinToString(", ") { entry ->
            when (entry) {
                is ConditionEntryIr.Single -> renderValue(entry.value)
                is ConditionEntryIr.Range -> "${renderValue(entry.from)}..${renderValue(entry.to)}"
            }
        }
        line("$pad$kw $condName by cond88($parentProp, $renderedEntries)")
    }

    private fun buildPicArgs(
        pic: String,
        usage: UsageIr,
        value: ValueSpecIr?,
        blankWhenZero: Boolean = false,
    ): String {
        val parts = mutableListOf("\"${escapeString(pic)}\"")
        when (usage) {
            UsageIr.DISPLAY, UsageIr.INDEX -> {}
            UsageIr.COMP -> parts.add("usage = COMP")
            UsageIr.COMP_3 -> parts.add("usage = COMP_3")
        }
        if (value != null) {
            parts.add("value = ${renderValue(value)}")
        }
        if (blankWhenZero) {
            parts.add("blankWhenZero = true")
        }
        return parts.joinToString(", ")
    }

    private fun renderNumberLiteral(raw: String): String {
        val trimmed = raw.trim()
        if ('.' in trimmed) {
            return "BigDecimal(\"$trimmed\")"
        }
        val negative = trimmed.startsWith('-')
        val digits = trimmed.trimStart('+', '-').trimStart('0').ifEmpty { "0" }
        val normalized = if (negative && digits != "0") "-$digits" else digits
        return if (digits.length > 9) {
            "BigDecimal(\"$normalized\")"
        } else {
            normalized
        }
    }

    private fun renderValue(value: ValueSpecIr): String = when (value) {
        is ValueSpecIr.StringLiteral -> "\"${escapeString(value.text)}\""
        is ValueSpecIr.NumberLiteral -> renderNumberLiteral(value.text)
        is ValueSpecIr.Figurative -> when (value.name) {
            "SPACES" -> "SPACES"
            "ZEROS" -> "ZEROS"
            "QUOTES" -> "QUOTES"
            "LOW-VALUES" -> "LOW_VALUES"
            "HIGH-VALUES" -> "HIGH_VALUES"
            else -> error("Unsupported figurative constant '${value.name}'")
        }
        is ValueSpecIr.ConditionValues -> error("Unexpected nested ConditionValues")
    }

    private fun emitParagraph(para: ParagraphIr, indent: Int) {
        val pad = "    ".repeat(indent)
        val fnName = IdentifierMapper.toKotlinIdentifier(para.name)
        line("${pad}fun $fnName() {")
        for (stmt in para.statements) {
            emitStatement(stmt, indent + 1)
        }
        line("$pad}")
    }

    private fun emitStatement(stmt: StatementIr, indent: Int) {
        val pad = "    ".repeat(indent)
        when (stmt) {
            is StatementIr.Move -> {
                val src = renderExpr(stmt.source)
                for (target in stmt.targets) {
                    line("${pad}move($src, to = ${renderFieldRef(target)})")
                }
            }
            is StatementIr.Add -> {
                if (stmt.giving.isNotEmpty()) {
                    val allSources = if (stmt.toOperand != null) {
                        stmt.sources + stmt.toOperand
                    } else {
                        stmt.sources
                    }
                    if (allSources.size == 2 && stmt.giving.size == 1) {
                        val g = stmt.giving.single()
                        emitCallWithSizeError(
                            "add",
                            listOf(
                                renderExpr(allSources[0]),
                                renderExpr(allSources[1]),
                                "giving = ${renderFieldRef(g.ref)}",
                            ),
                            g.rounded,
                            stmt.onSizeError,
                            stmt.notOnSizeError,
                            indent,
                        )
                    } else {
                        val srcList = allSources.joinToString(", ") { renderExpr(it) }
                        val tgtList = stmt.giving.joinToString(", ") { renderArithTarget(it) }
                        emitCallWithSizeError(
                            "add",
                            listOf("listOf($srcList)", "giving = listOf($tgtList)"),
                            rounded = false,
                            stmt.onSizeError,
                            stmt.notOnSizeError,
                            indent,
                        )
                    }
                } else if (stmt.sources.size == 1 && stmt.toTargets.size == 1) {
                    val t = stmt.toTargets.single()
                    emitCallWithSizeError(
                        "add",
                        listOf(renderExpr(stmt.sources.single()), "to = ${renderFieldRef(t.ref)}"),
                        t.rounded,
                        stmt.onSizeError,
                        stmt.notOnSizeError,
                        indent,
                    )
                } else {
                    val srcList = stmt.sources.joinToString(", ") { renderExpr(it) }
                    val tgtList = stmt.toTargets.joinToString(", ") { renderArithTarget(it) }
                    emitCallWithSizeError(
                        "add",
                        listOf("listOf($srcList)", "to = listOf($tgtList)"),
                        rounded = false,
                        stmt.onSizeError,
                        stmt.notOnSizeError,
                        indent,
                    )
                }
            }
            is StatementIr.Subtract -> {
                if (stmt.giving.isNotEmpty()) {
                    val fromExpr = requireNotNull(stmt.fromOperand)
                    if (stmt.sources.size == 1 && stmt.giving.size == 1) {
                        val g = stmt.giving.single()
                        emitCallWithSizeError(
                            "subtract",
                            listOf(
                                renderExpr(stmt.sources.single()),
                                "from = ${renderExpr(fromExpr)}",
                                "giving = ${renderFieldRef(g.ref)}",
                            ),
                            g.rounded,
                            stmt.onSizeError,
                            stmt.notOnSizeError,
                            indent,
                        )
                    } else {
                        val srcList = stmt.sources.joinToString(", ") { renderExpr(it) }
                        val tgtList = stmt.giving.joinToString(", ") { renderArithTarget(it) }
                        emitCallWithSizeError(
                            "subtract",
                            listOf(
                                "listOf($srcList)",
                                "from = ${renderExpr(fromExpr)}",
                                "giving = listOf($tgtList)",
                            ),
                            rounded = false,
                            stmt.onSizeError,
                            stmt.notOnSizeError,
                            indent,
                        )
                    }
                } else if (stmt.sources.size == 1 && stmt.fromTargets.size == 1) {
                    val t = stmt.fromTargets.single()
                    emitCallWithSizeError(
                        "subtract",
                        listOf(renderExpr(stmt.sources.single()), "from = ${renderFieldRef(t.ref)}"),
                        t.rounded,
                        stmt.onSizeError,
                        stmt.notOnSizeError,
                        indent,
                    )
                } else {
                    val srcList = stmt.sources.joinToString(", ") { renderExpr(it) }
                    val tgtList = stmt.fromTargets.joinToString(", ") { renderArithTarget(it) }
                    emitCallWithSizeError(
                        "subtract",
                        listOf("listOf($srcList)", "from = listOf($tgtList)"),
                        rounded = false,
                        stmt.onSizeError,
                        stmt.notOnSizeError,
                        indent,
                    )
                }
            }
            is StatementIr.Multiply -> {
                if (stmt.giving.isNotEmpty()) {
                    val byExpr = requireNotNull(stmt.byOperand)
                    if (stmt.giving.size == 1) {
                        val g = stmt.giving.single()
                        emitCallWithSizeError(
                            "multiply",
                            listOf(
                                renderExpr(stmt.source),
                                "by = ${renderExpr(byExpr)}",
                                "giving = ${renderFieldRef(g.ref)}",
                            ),
                            g.rounded,
                            stmt.onSizeError,
                            stmt.notOnSizeError,
                            indent,
                        )
                    } else {
                        val tgtList = stmt.giving.joinToString(", ") { renderArithTarget(it) }
                        emitCallWithSizeError(
                            "multiply",
                            listOf(
                                renderExpr(stmt.source),
                                "by = ${renderExpr(byExpr)}",
                                "giving = listOf($tgtList)",
                            ),
                            rounded = false,
                            stmt.onSizeError,
                            stmt.notOnSizeError,
                            indent,
                        )
                    }
                } else if (stmt.byTargets.size == 1) {
                    val t = stmt.byTargets.single()
                    emitCallWithSizeError(
                        "multiply",
                        listOf(renderExpr(stmt.source), "by = ${renderFieldRef(t.ref)}"),
                        t.rounded,
                        stmt.onSizeError,
                        stmt.notOnSizeError,
                        indent,
                    )
                } else {
                    val tgtList = stmt.byTargets.joinToString(", ") { renderArithTarget(it) }
                    emitCallWithSizeError(
                        "multiply",
                        listOf(renderExpr(stmt.source), "by = listOf($tgtList)"),
                        rounded = false,
                        stmt.onSizeError,
                        stmt.notOnSizeError,
                        indent,
                    )
                }
            }
            is StatementIr.Divide -> {
                val verb = if (stmt.isBy) "divideBy" else "divide"
                val secondParam = if (stmt.isBy) "by" else "into"
                if (stmt.giving.isNotEmpty()) {
                    val secExpr = requireNotNull(stmt.secondOperand)
                    if (stmt.giving.size == 1) {
                        val g = stmt.giving.single()
                        val args = buildList {
                            add(renderExpr(stmt.first))
                            add("$secondParam = ${renderExpr(secExpr)}")
                            add("giving = ${renderFieldRef(g.ref)}")
                            if (stmt.remainder != null) add("remainder = ${renderFieldRef(stmt.remainder)}")
                        }
                        emitCallWithSizeError(
                            verb, args, g.rounded, stmt.onSizeError, stmt.notOnSizeError, indent
                        )
                    } else {
                        val tgtList = stmt.giving.joinToString(", ") { renderArithTarget(it) }
                        emitCallWithSizeError(
                            verb,
                            listOf(
                                renderExpr(stmt.first),
                                "$secondParam = ${renderExpr(secExpr)}",
                                "giving = listOf($tgtList)",
                            ),
                            rounded = false,
                            stmt.onSizeError,
                            stmt.notOnSizeError,
                            indent,
                        )
                    }
                } else if (stmt.secondTargets.size == 1) {
                    val t = stmt.secondTargets.single()
                    emitCallWithSizeError(
                        verb,
                        listOf(renderExpr(stmt.first), "$secondParam = ${renderFieldRef(t.ref)}"),
                        t.rounded,
                        stmt.onSizeError,
                        stmt.notOnSizeError,
                        indent,
                    )
                } else {
                    val tgtList = stmt.secondTargets.joinToString(", ") { renderArithTarget(it) }
                    emitCallWithSizeError(
                        verb,
                        listOf(renderExpr(stmt.first), "$secondParam = listOf($tgtList)"),
                        rounded = false,
                        stmt.onSizeError,
                        stmt.notOnSizeError,
                        indent,
                    )
                }
            }
            is StatementIr.Initialize -> {
                val args = stmt.targets.joinToString(", ") { renderFieldRef(it) }
                line("${pad}initialize($args)")
            }
            is StatementIr.Compute -> {
                val baseArgs = if (stmt.targets.size == 1) {
                    val t = stmt.targets.single()
                    buildList {
                        add(renderFieldRef(t.ref))
                        if (t.rounded) add("rounded = true")
                    }
                } else {
                    val tgtList = stmt.targets.joinToString(", ") { renderArithTarget(it) }
                    listOf("listOf($tgtList)")
                }
                if (stmt.onSizeError.isEmpty() && stmt.notOnSizeError.isEmpty()) {
                    line("${pad}compute(${baseArgs.joinToString(", ")}) { ${renderExpr(stmt.expression)} }")
                } else {
                    line("${pad}compute(")
                    for (a in baseArgs) line("$pad    $a,")
                    if (stmt.onSizeError.isNotEmpty()) {
                        line("$pad    onSizeError = {")
                        for (s in stmt.onSizeError) emitStatement(s, indent + 2)
                        line("$pad    },")
                    }
                    if (stmt.notOnSizeError.isNotEmpty()) {
                        line("$pad    notOnSizeError = {")
                        for (s in stmt.notOnSizeError) emitStatement(s, indent + 2)
                        line("$pad    },")
                    }
                    line("$pad) { ${renderExpr(stmt.expression)} }")
                }
            }
            is StatementIr.SetTrue -> {
                for (t in stmt.targets) {
                    line("$pad${renderFieldRef(t)} = true")
                }
            }
            is StatementIr.SetIndex -> {
                val v = renderExpr(stmt.value)
                val targetArg = if (stmt.indices.size == 1) {
                    renderFieldRef(stmt.indices.single())
                } else {
                    "listOf(${stmt.indices.joinToString(", ") { renderFieldRef(it) }})"
                }
                when (stmt.mode) {
                    "TO" -> line("${pad}setIndex($targetArg, to = $v)")
                    "UP" -> line("${pad}setIndexUp($targetArg, by = $v)")
                    "DOWN" -> line("${pad}setIndexDown($targetArg, by = $v)")
                }
            }
            is StatementIr.StringStmt -> {
                line("${pad}string(")
                for (p in stmt.parts) {
                    val delim = p.delimitedBy?.let { ", delimitedBy = ${renderExpr(it)}" } ?: ""
                    line("$pad    StringPart(${renderExpr(p.value)}$delim),")
                }
                line("$pad    into = ${renderFieldRef(stmt.into)},")
                stmt.pointer?.let { line("$pad    pointer = ${renderFieldRef(it)},") }
                if (stmt.onOverflow.isNotEmpty()) {
                    line("$pad    onOverflow = {")
                    for (s in stmt.onOverflow) emitStatement(s, indent + 2)
                    line("$pad    },")
                }
                if (stmt.notOnOverflow.isNotEmpty()) {
                    line("$pad    notOnOverflow = {")
                    for (s in stmt.notOnOverflow) emitStatement(s, indent + 2)
                    line("$pad    },")
                }
                line("$pad)")
            }
            is StatementIr.UnstringStmt -> {
                line("${pad}unstring(")
                line("$pad    source = ${renderExpr(stmt.source)},")
                if (stmt.delimiters.isNotEmpty()) {
                    val delims = stmt.delimiters.joinToString(", ") { d ->
                        val allPart = if (d.all) ", all = true" else ""
                        "UnstringDelimiter(${renderExpr(d.value)}$allPart)"
                    }
                    line("$pad    delimiters = listOf($delims),")
                }
                val intoList = stmt.into.joinToString(", ") { renderFieldRef(it) }
                line("$pad    into = listOf($intoList),")
                stmt.pointer?.let { line("$pad    pointer = ${renderFieldRef(it)},") }
                stmt.tallying?.let { line("$pad    tallying = ${renderFieldRef(it)},") }
                if (stmt.onOverflow.isNotEmpty()) {
                    line("$pad    onOverflow = {")
                    for (s in stmt.onOverflow) emitStatement(s, indent + 2)
                    line("$pad    },")
                }
                if (stmt.notOnOverflow.isNotEmpty()) {
                    line("$pad    notOnOverflow = {")
                    for (s in stmt.notOnOverflow) emitStatement(s, indent + 2)
                    line("$pad    },")
                }
                line("$pad)")
            }
            is StatementIr.InspectStmt -> {
                val target = renderFieldRef(stmt.target)
                for (t in stmt.tallying) {
                    val parts = buildList {
                        add(target)
                        add("counter = ${renderFieldRef(t.counter)}")
                        add("mode = InspectMode.${t.mode}")
                        t.pattern?.let { add("pattern = ${renderExpr(it)}") }
                        t.before?.let { add("before = ${renderExpr(it)}") }
                        t.after?.let { add("after = ${renderExpr(it)}") }
                    }
                    line("${pad}inspectTallying(${parts.joinToString(", ")})")
                }
                for (r in stmt.replacing) {
                    val parts = buildList {
                        add(target)
                        add("mode = InspectMode.${r.mode}")
                        r.pattern?.let { add("pattern = ${renderExpr(it)}") }
                        add("by = ${renderExpr(r.by)}")
                        r.before?.let { add("before = ${renderExpr(it)}") }
                        r.after?.let { add("after = ${renderExpr(it)}") }
                    }
                    line("${pad}inspectReplacing(${parts.joinToString(", ")})")
                }
                stmt.converting?.let { c ->
                    val parts = buildList {
                        add(target)
                        add("from = ${renderExpr(c.from)}")
                        add("to = ${renderExpr(c.to)}")
                        c.before?.let { add("before = ${renderExpr(it)}") }
                        c.after?.let { add("after = ${renderExpr(it)}") }
                    }
                    line("${pad}inspectConverting(${parts.joinToString(", ")})")
                }
            }
            is StatementIr.Search -> {
                line("${pad}search(")
                line("$pad    table = ${renderFieldRef(stmt.table)},")
                line("$pad    index = ${renderFieldRef(requireNotNull(stmt.index))},")
                if (stmt.atEnd.isNotEmpty()) {
                    line("$pad    atEnd = {")
                    for (s in stmt.atEnd) emitStatement(s, indent + 2)
                    line("$pad    },")
                }
                line("$pad    whenBranches = listOf(")
                for (b in stmt.whenBranches) {
                    line("$pad        ({ ${renderExpr(b.match)} } to {")
                    for (s in b.body) emitStatement(s, indent + 3)
                    line("$pad        }),")
                }
                line("$pad    ),")
                line("$pad)")
            }
            is StatementIr.If -> {
                line("${pad}if (${renderExpr(stmt.condition)}) {")
                for (s in stmt.thenBranch) emitStatement(s, indent + 1)
                if (stmt.elseBranch.isEmpty()) {
                    line("$pad}")
                } else {
                    line("$pad} else {")
                    for (s in stmt.elseBranch) emitStatement(s, indent + 1)
                    line("$pad}")
                }
            }
            is StatementIr.Evaluate -> {
                val isEvalTrue = stmt.subject is ExprIr.Figurative && stmt.subject.name == "TRUE"
                line("${pad}when {")
                for (branch in stmt.branches) {
                    val cond = if (isEvalTrue) {
                        renderExpr(branch.match)
                    } else {
                        "${renderExpr(stmt.subject)}.isEqualTo(${renderExpr(branch.match)})"
                    }
                    line("$pad    $cond -> {")
                    for (s in branch.body) emitStatement(s, indent + 2)
                    line("$pad    }")
                }
                if (stmt.otherBranch.isNotEmpty()) {
                    line("$pad    else -> {")
                    for (s in stmt.otherBranch) emitStatement(s, indent + 2)
                    line("$pad    }")
                }
                line("$pad}")
            }
            is StatementIr.Perform -> {
                val target = "::${IdentifierMapper.toKotlinIdentifier(stmt.target)}"
                val thruPart = stmt.thru?.let {
                    ", thru = ::${IdentifierMapper.toKotlinIdentifier(it)}"
                } ?: ""
                when {
                    stmt.varying != null -> {
                        val v = stmt.varying
                        line("${pad}performVarying(")
                        line("$pad    $target$thruPart,")
                        line("$pad    variable = ${renderFieldRef(v.variable)},")
                        line("$pad    from = ${renderExpr(v.from)},")
                        line("$pad    by = ${renderExpr(v.by)},")
                        line("$pad    until = { ${renderExpr(v.until)} },")
                        line("$pad)")
                    }
                    stmt.until != null -> {
                        line("${pad}performUntil($target$thruPart, until = { ${renderExpr(stmt.until)} })")
                    }
                    stmt.times != null -> {
                        line("${pad}performTimes($target$thruPart, times = ${renderExpr(stmt.times)})")
                    }
                    else -> line("${pad}perform($target$thruPart)")
                }
            }
            is StatementIr.InlinePerform -> {
                if (stmt.varying != null) {
                    val v = stmt.varying
                    line("${pad}performVarying(")
                    line("$pad    variable = ${renderFieldRef(v.variable)},")
                    line("$pad    from = ${renderExpr(v.from)},")
                    line("$pad    by = ${renderExpr(v.by)},")
                    line("$pad    until = { ${renderExpr(v.until)} },")
                    line("$pad) {")
                    for (s in stmt.body) emitStatement(s, indent + 1)
                    line("$pad}")
                } else {
                    val untilExpr = stmt.until?.let(::renderExpr) ?: "true"
                    line("${pad}performUntil(until = { $untilExpr }) {")
                    for (s in stmt.body) emitStatement(s, indent + 1)
                    line("$pad}")
                }
            }
            is StatementIr.Open -> {
                for ((mode, names) in stmt.entries) {
                    val fn = when (mode) {
                        OpenModeIr.INPUT -> "openInput"
                        OpenModeIr.OUTPUT -> "openOutput"
                        OpenModeIr.EXTEND -> "openExtend"
                    }
                    val refs = names.joinToString(", ") { IdentifierMapper.toKotlinIdentifier(it) }
                    line("$pad$fn($refs)")
                }
            }
            is StatementIr.Read -> {
                val fileRef = IdentifierMapper.toKotlinIdentifier(stmt.fileName)
                val intoPart = stmt.into?.let { ", into = ${renderFieldRef(it)}" } ?: ""
                if (stmt.atEnd.isEmpty() && stmt.notAtEnd.isEmpty()) {
                    line("${pad}read($fileRef$intoPart)")
                } else {
                    line("${pad}read(")
                    line("$pad    $fileRef$intoPart,")
                    if (stmt.atEnd.isNotEmpty()) {
                        line("$pad    atEnd = {")
                        for (s in stmt.atEnd) emitStatement(s, indent + 2)
                        line("$pad    },")
                    }
                    if (stmt.notAtEnd.isNotEmpty()) {
                        line("$pad    notAtEnd = {")
                        for (s in stmt.notAtEnd) emitStatement(s, indent + 2)
                        line("$pad    },")
                    }
                    line("$pad)")
                }
            }
            is StatementIr.Write -> {
                val recRef = renderFieldRef(stmt.record)
                val fromPart = stmt.from?.let { ", from = ${renderExpr(it)}" } ?: ""
                line("${pad}write($recRef$fromPart)")
            }
            is StatementIr.Close -> {
                val refs = stmt.fileNames.joinToString(", ") {
                    IdentifierMapper.toKotlinIdentifier(it)
                }
                line("${pad}close($refs)")
            }
            is StatementIr.GoTo -> {
                line("${pad}goTo(::${IdentifierMapper.toKotlinIdentifier(stmt.target)})")
            }
            is StatementIr.Call -> {
                val calleeClass = IdentifierMapper.toClassName(stmt.programName)
                val args = buildList {
                    add("::$calleeClass")
                    for (arg in stmt.usingArgs) {
                        add(renderFieldRef(arg))
                    }
                }
                line("${pad}call(${args.joinToString(", ")})")
            }
            is StatementIr.Display -> {
                val args = stmt.items.joinToString(", ") { renderExpr(it) }
                line("${pad}display($args)")
            }
            StatementIr.Exit -> line("${pad}exit()")
            StatementIr.GoBack -> line("${pad}goback()")
            StatementIr.StopRun -> line("${pad}stopRun()")
        }
    }

    private fun renderArithTarget(t: ArithTargetIr): String =
        if (t.rounded) "target(${renderFieldRef(t.ref)}, rounded = true)"
        else "target(${renderFieldRef(t.ref)})"

    private fun emitCallWithSizeError(
        verb: String,
        baseArgs: List<String>,
        rounded: Boolean,
        onSizeError: List<StatementIr>,
        notOnSizeError: List<StatementIr>,
        indent: Int,
    ) {
        val pad = "    ".repeat(indent)
        val args = baseArgs.toMutableList()
        if (rounded) args.add("rounded = true")
        if (onSizeError.isEmpty() && notOnSizeError.isEmpty()) {
            line("$pad$verb(${args.joinToString(", ")})")
        } else {
            line("$pad$verb(")
            for (a in args) line("$pad    $a,")
            if (onSizeError.isNotEmpty()) {
                line("$pad    onSizeError = {")
                for (s in onSizeError) emitStatement(s, indent + 2)
                line("$pad    },")
            }
            if (notOnSizeError.isNotEmpty()) {
                line("$pad    notOnSizeError = {")
                for (s in notOnSizeError) emitStatement(s, indent + 2)
                line("$pad    },")
            }
            line("$pad)")
        }
    }

    private fun renderFieldRef(ref: FieldRefIr): String {
        val path = if (ref.resolvedPath.isNotEmpty()) ref.resolvedPath else listOf(ref.name)
        val depthToSub = mutableMapOf<Int, String>()
        for ((k, sub) in ref.subscripts.withIndex()) {
            val depth = ref.occursDepths.getOrNull(k) ?: path.lastIndex
            depthToSub[depth] = renderExpr(sub)
        }
        val base = path.mapIndexed { i, seg ->
            val id = IdentifierMapper.toKotlinIdentifier(seg)
            val sub = depthToSub[i]
            if (sub != null) "$id[$sub]" else id
        }.joinToString(".")
        val rm = ref.refMod ?: return base
        val start = renderExpr(rm.start)
        return if (rm.length != null) {
            "$base.slice($start, ${renderExpr(rm.length)})"
        } else {
            "$base.slice($start)"
        }
    }

    private fun renderExpr(expr: ExprIr): String = when (expr) {
        is ExprIr.Ref -> renderFieldRef(expr.ref)
        is ExprIr.StringLit -> "\"${escapeString(expr.text)}\""
        is ExprIr.NumberLit -> renderNumberLiteral(expr.text)
        is ExprIr.Figurative -> when (expr.name) {
            "SPACES" -> "SPACES"
            "ZEROS" -> "ZEROS"
            "QUOTES" -> "QUOTES"
            "LOW-VALUES" -> "LOW_VALUES"
            "HIGH-VALUES" -> "HIGH_VALUES"
            "TRUE" -> "true"
            "FALSE" -> "false"
            else -> error("Unsupported figurative '${expr.name}'")
        }
        is ExprIr.Unary -> when (expr.op) {
            "NOT" -> {
                val inner = renderExpr(expr.operand)
                if (expr.operand is ExprIr.Ref) "!$inner" else "!($inner)"
            }
            "-", "+" -> {
                val opd = expr.operand
                if (opd is ExprIr.NumberLit && !opd.text.startsWith('+') && !opd.text.startsWith('-')) {
                    renderNumberLiteral(expr.op + opd.text)
                } else {
                    "${expr.op}(${renderExpr(opd)})"
                }
            }
            else -> error("Unsupported unary operator '${expr.op}'")
        }
        is ExprIr.Binary -> when (expr.op) {
            "=" -> "${renderExpr(expr.left)}.isEqualTo(${renderExpr(expr.right)})"
            "<>" -> "!${renderExpr(expr.left)}.isEqualTo(${renderExpr(expr.right)})"
            "AND" -> "(${renderExpr(expr.left)} && ${renderExpr(expr.right)})"
            "OR" -> "(${renderExpr(expr.left)} || ${renderExpr(expr.right)})"
            else -> "${renderExpr(expr.left)} ${expr.op} ${renderExpr(expr.right)}"
        }
    }

    private fun escapeString(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")

    private fun line(text: String = "") {
        sb.append(text).append('\n')
    }
}
