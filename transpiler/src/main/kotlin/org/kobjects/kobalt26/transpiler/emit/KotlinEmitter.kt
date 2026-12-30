package org.kobjects.kobalt26.transpiler.emit

import org.kobjects.kobalt26.transpiler.ir.AlphabetAtomIr
import org.kobjects.kobalt26.transpiler.ir.AlphabetEntryIr
import org.kobjects.kobalt26.transpiler.ir.CobolProgramIr
import org.kobjects.kobalt26.transpiler.ir.ConditionEntryIr
import org.kobjects.kobalt26.transpiler.ir.DataItemIr
import org.kobjects.kobalt26.transpiler.ir.FieldRefIr
import org.kobjects.kobalt26.transpiler.ir.FileOrgIr
import org.kobjects.kobalt26.transpiler.ir.LiteralIr
import org.kobjects.kobalt26.transpiler.ir.ParaRefIr
import org.kobjects.kobalt26.transpiler.ir.ParagraphIr
import org.kobjects.kobalt26.transpiler.ir.SignModeIr
import org.kobjects.kobalt26.transpiler.ir.UsageIr
import org.kobjects.kobalt26.transpiler.ir.ValueSpecIr

class KotlinEmitter(
    private val packageName: String,
    private val classNameOverride: String? = null,
) {
    private val body = CodeWriter()
    private val imports = sortedSetOf<String>()
    private val hoistedClasses = mutableListOf<String>()
    private val usedClassNames = mutableSetOf<String>()
    private var rootClassName: String = ""
    private var currencySymbol: Char = '$'
    private var decimalPointIsComma: Boolean = false
    private var paraEntries: List<ParagraphEntry> = emptyList()
    private val stmtEmitter = StatementEmitter(body, ::useImport, ::resolveParaFn)

    fun emitCopybook(item: DataItemIr): String {
        reset()
        val className = classNameOverride ?: IdentifierMapper.toClassName(item.name)
        rootClassName = className
        usedClassNames.add(className)

        useImport("org.kobjects.kobalt26.runtime.data.CobolGroup")
        body.block("class $className : CobolGroup() {") {
            for (child in item.children) {
                emitDataItem(
                    body, child, listOf(item.name), emptySet(),
                    isLinkage = false, depth = 1,
                )
            }
        }
        return assembleOutput()
    }

    fun emit(program: CobolProgramIr): String {
        reset()
        currencySymbol = program.currencySymbol
        decimalPointIsComma = program.decimalPointIsComma
        val className = classNameOverride ?: IdentifierMapper.toClassName(program.programId)
        rootClassName = className
        usedClassNames.add(className)

        useImport("org.kobjects.kobalt26.runtime.encoding.CobolEncoding")
        useImport("org.kobjects.kobalt26.runtime.io.CobolFileSystem")
        useImport("org.kobjects.kobalt26.runtime.io.LocalCobolFileSystem")
        useImport("org.kobjects.kobalt26.runtime.proc.CobolProgram")

        val encodingExpr = program.programCollatingAlphabet?.let(::renderAlphabetEncoding)
            ?: "encoding"
        body.line("class $className(")
        body.indented {
            body.line("encoding: CobolEncoding = CobolEncoding.ASCII_IBM,")
            body.line("output: Appendable = System.out,")
            body.line("fileSystem: CobolFileSystem = LocalCobolFileSystem(),")
        }
        body.block(") : CobolProgram($encodingExpr, output, fileSystem) {") {
            body.line()
            emitProgramBody(program)
        }
        return assembleOutput()
    }

    private fun emitProgramBody(program: CobolProgramIr) {
        val selectByFile = program.fileSelects.associateBy { it.fileName }
        for (fd in program.fileDescs) {
            for (rec in fd.recordItems) {
                emitDataItem(
                    body, rec, emptyList(), program.mutableConditions,
                    isLinkage = false, depth = 0,
                )
            }
            val sel = selectByFile[fd.fileName]
                ?: error("FD '${fd.fileName}' has no matching SELECT clause")
            val fileProp = IdentifierMapper.toKotlinIdentifier(fd.fileName)
            val recProp = IdentifierMapper.toKotlinIdentifier(fd.recordItems.first().name)
            useImport("org.kobjects.kobalt26.runtime.io.FileOrganization")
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
            body.line(
                "val $fileProp by cobolFile(" +
                    "assignTo = \"${escapeKotlinString(sel.assignTo)}\", " +
                    "record = $recProp, " +
                    "organization = $org$statusPart$altPart)"
            )
        }
        for (item in program.dataItems) {
            emitDataItem(
                body, item, emptyList(), program.mutableConditions,
                isLinkage = false, depth = 0,
            )
        }
        for (item in program.linkageItems) {
            emitDataItem(
                body, item, emptyList(), program.mutableConditions,
                isLinkage = true, depth = 0,
            )
        }
        for (idxName in program.indices) {
            val idxProp = IdentifierMapper.toKotlinIdentifier(idxName)
            body.line("val $idxProp by cobolIndex()")
        }
        for (uc in program.userClasses) {
            val prop = IdentifierMapper.toKotlinIdentifier(uc.name)
            body.line("private val $prop = cobolClass(${renderAlphabetEntries(uc.entries)})")
        }
        for (sw in program.switches) {
            val sysLit = "\"${escapeKotlinString(sw.systemName)}\""
            sw.onStatusName?.let { onName ->
                val prop = IdentifierMapper.toKotlinIdentifier(onName)
                body.line("private val $prop: Boolean get() = switchState($sysLit)")
            }
            sw.offStatusName?.let { offName ->
                val prop = IdentifierMapper.toKotlinIdentifier(offName)
                body.line("private val $prop: Boolean get() = !switchState($sysLit)")
            }
        }
        if (program.usingParams.isNotEmpty()) {
            useImport("org.kobjects.kobalt26.runtime.data.CobolItem")
            val refs = program.usingParams.joinToString(", ") {
                IdentifierMapper.toKotlinIdentifier(it)
            }
            body.line()
            body.line("override fun linkageParams(): List<CobolItem> = listOf($refs)")
        }
        val hasData = program.fileDescs.isNotEmpty()
            || program.dataItems.isNotEmpty()
            || program.linkageItems.isNotEmpty()
            || program.userClasses.isNotEmpty()
            || program.switches.isNotEmpty()
        if (hasData && program.paragraphs.isNotEmpty()) {
            body.line()
        }
        val entries = disambiguateParagraphs(program.paragraphs)
        paraEntries = entries
        if (entries.isNotEmpty()) {
            emitProcedureRegistration(entries)
            body.line()
        }
        for ((idx, entry) in entries.withIndex()) {
            if (idx > 0) body.line()
            stmtEmitter.emitParagraph(
                entry.para,
                fnName = entry.fnName,
                currentSection = entry.sectionName,
            )
        }
    }

    private data class ParagraphEntry(
        val para: ParagraphIr,
        val fnName: String,
        val isDuplicate: Boolean,
        val sectionName: String?,
    )

    private fun disambiguateParagraphs(paragraphs: List<ParagraphIr>): List<ParagraphEntry> {
        val counts = mutableMapOf<String, Int>()
        var currentSection: String? = null
        return paragraphs.map { para ->
            if (para.isSection) currentSection = para.name
            val base = IdentifierMapper.toKotlinIdentifier(para.name)
            val n = counts.merge(base, 1, Int::plus)!!
            val fnName = if (n == 1) base else "${base}_$n"
            ParagraphEntry(para, fnName, n > 1, currentSection)
        }
    }

    private fun resolveParaFn(ref: ParaRefIr, currentSection: String?): String {
        if (ref.section != null) {
            paraEntries.firstOrNull {
                !it.para.isSection && it.para.name == ref.name && it.sectionName == ref.section
            }?.let { return it.fnName }
        }
        if (currentSection != null) {
            paraEntries.firstOrNull {
                it.para.name == ref.name && it.sectionName == currentSection
            }?.let { return it.fnName }
        }
        return paraEntries.firstOrNull { it.para.name == ref.name }?.fnName
            ?: IdentifierMapper.toKotlinIdentifier(ref.name)
    }

    private fun reset() {
        body.clear()
        imports.clear()
        hoistedClasses.clear()
        usedClassNames.clear()
        paraEntries = emptyList()
        currencySymbol = '$'
        decimalPointIsComma = false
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
        out.append(body)
        for (hoisted in hoistedClasses) {
            out.append('\n').append(hoisted)
        }
        return out.toString()
    }

    private fun emitProcedureRegistration(entries: List<ParagraphEntry>) {
        fun regLine(entry: ParagraphEntry): String {
            val fn = if (entry.para.isSection) "section" else "paragraph"
            return if (entry.isDuplicate) {
                "$fn(::${entry.fnName}, name = \"${entry.para.name}\")"
            } else {
                "$fn(::${entry.fnName})"
            }
        }
        val chunkSize = 80
        if (entries.size <= chunkSize) {
            body.block("override fun registerProcedure() {") {
                for (entry in entries) body.line(regLine(entry))
            }
        } else {
            val chunks = entries.chunked(chunkSize)
            body.block("override fun registerProcedure() {") {
                for (i in chunks.indices) body.line("registerProcedure$i()")
            }
            for ((i, chunk) in chunks.withIndex()) {
                body.line()
                body.block("private fun registerProcedure$i() {") {
                    for (entry in chunk) body.line(regLine(entry))
                }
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
        out: CodeWriter,
        item: DataItemIr,
        ancestors: List<String>,
        mutableConditions: Set<List<String>>,
        isLinkage: Boolean,
        depth: Int = 0,
        scopeDepParams: Map<List<String>, String> = emptyMap(),
    ) {
        if (item.name == "FILLER" && item.pic != null) {
            val args = buildPicArgs(
                item.pic, item.usage, item.value, item.blankWhenZero, item.justifiedRight,
                item.signMode,
            )
            out.line("init { filler($args) }")
            return
        }

        val propName = IdentifierMapper.toKotlinIdentifier(item.name)
        val path = ancestors + item.name

        if (item.isIndex) {
            out.line("val $propName by cobolIndex()")
            return
        }

        if (item.isRenames) {
            val fromExpr = renderRenamesOperand(requireNotNull(item.renamesTarget), ancestors)
            val thruRef = item.renamesThru
            if (thruRef != null) {
                val thruExpr = renderRenamesOperand(thruRef, ancestors)
                out.line("val $propName by renames($fromExpr, thru = $thruExpr)")
            } else {
                out.line("val $propName by renames($fromExpr)")
            }
            return
        }

        val targetArg = if (item.isGroup) {
            val (className, externalDeps) = emitGroupClass(
                out, item, path, mutableConditions, depth,
            )
            if (externalDeps.isEmpty()) {
                "::$className"
            } else {
                val depArgs = externalDeps.joinToString(", ") {
                    renderDepLambda(it, ancestors, scopeDepParams)
                }
                "{ $className($depArgs) }"
            }
        } else {
            buildPicArgs(
                requireNotNull(item.pic),
                item.usage,
                if (isLinkage) null else item.value,
                item.blankWhenZero,
                item.justifiedRight,
                item.signMode,
            )
        }
        val depExpr = item.occursDependingOn?.let {
            renderDepLambda(it.resolvedPath, ancestors, scopeDepParams)
        }
        out.line("val $propName by ${buildDelegate(item, targetArg, depExpr, isLinkage)}")
        for (cond in item.children) {
            if (cond.isCondition) {
                emitCondition88(
                    out, cond, propName, ancestors, mutableConditions,
                    isTableTarget = item.occurs != null,
                )
            }
        }
    }

    private fun isInsideScope(depPath: List<String>, scopePath: List<String>): Boolean =
        depPath.size > scopePath.size && depPath.subList(0, scopePath.size) == scopePath

    private fun collectExternalDeps(item: DataItemIr, groupPath: List<String>): List<List<String>> {
        val deps = LinkedHashSet<List<String>>()
        fun walk(node: DataItemIr) {
            for (child in node.children) {
                if (child.isCondition) continue
                child.occursDependingOn?.resolvedPath?.let { depPath ->
                    if (!isInsideScope(depPath, groupPath)) deps.add(depPath)
                }
                walk(child)
            }
        }
        walk(item)
        return deps.toList()
    }

    private fun renderDepLambda(
        depPath: List<String>,
        scopePath: List<String>,
        scopeDepParams: Map<List<String>, String>,
    ): String {
        scopeDepParams[depPath]?.let { return it }
        require(isInsideScope(depPath, scopePath)) {
            "OCCURS DEPENDING ON target $depPath is not reachable from scope $scopePath"
        }
        val rel = depPath.drop(scopePath.size)
            .joinToString(".") { IdentifierMapper.toKotlinIdentifier(it) }
        return "{ $rel }"
    }

    private fun renderRenamesOperand(ref: FieldRefIr, ancestors: List<String>): String {
        require(
            ref.resolvedPath.size > ancestors.size
                && ref.resolvedPath.subList(0, ancestors.size) == ancestors
        ) {
            "RENAMES operand '${ref.name}' (${ref.resolvedPath}) is outside record $ancestors"
        }
        return ref.resolvedPath.drop(ancestors.size)
            .joinToString(".") { IdentifierMapper.toKotlinIdentifier(it) }
    }

    private fun emitGroupClass(
        out: CodeWriter,
        item: DataItemIr,
        path: List<String>,
        mutableConditions: Set<List<String>>,
        depth: Int,
    ): Pair<String, List<List<String>>> {
        if (item.copybookRoot != null) {
            return IdentifierMapper.toClassName(item.copybookRoot) to emptyList()
        }
        useImport("org.kobjects.kobalt26.runtime.data.CobolGroup")
        val externalDeps = collectExternalDeps(item, path)
        val depParamMap = externalDeps.mapIndexed { i, dep -> dep to "dep$i" }.toMap()
        val hoist = depth >= 2
        val className = if (hoist) {
            // Hoist deeply nested groups to top-level classes to keep .class filenames short
            allocateUniqueClassName(
                "${rootClassName}_${IdentifierMapper.toClassName(item.name)}"
            )
        } else {
            IdentifierMapper.toClassName(item.name)
        }
        val ctorHeader = if (externalDeps.isEmpty()) {
            "class $className : CobolGroup() {"
        } else {
            useImport("org.kobjects.kobalt26.runtime.data.CobolField")
            val params = externalDeps.indices.joinToString(", ") { "dep$it: () -> CobolField" }
            "class $className($params) : CobolGroup() {"
        }
        val targetOut = if (hoist) CodeWriter() else out
        targetOut.block(ctorHeader) {
            for (child in item.children) {
                if (!child.isCondition) {
                    emitDataItem(
                        targetOut, child, path, mutableConditions,
                        isLinkage = false, depth = depth + 1, scopeDepParams = depParamMap,
                    )
                }
            }
        }
        if (hoist) hoistedClasses.add(targetOut.toString())
        return className to externalDeps
    }

    private fun buildDelegate(
        item: DataItemIr,
        targetArg: String,
        depExpr: String?,
        isLinkage: Boolean,
    ): String {
        val occursArgs = if (item.occurs != null) {
            if (depExpr != null) "${item.occursMin ?: 0}..${item.occurs}, $depExpr"
            else "${item.occurs}"
        } else {
            null
        }
        return when {
            isLinkage && occursArgs != null -> "linkageOccurs($occursArgs, $targetArg)"
            isLinkage -> if (item.isGroup) "linkageGroup($targetArg)" else "linkagePic($targetArg)"
            item.redefines != null && occursArgs != null -> {
                val target = IdentifierMapper.toKotlinIdentifier(item.redefines)
                "redefinesOccurs($target, $occursArgs, $targetArg)"
            }
            item.redefines != null -> {
                val target = IdentifierMapper.toKotlinIdentifier(item.redefines)
                "redefines($target, $targetArg)"
            }
            occursArgs != null -> "occurs($occursArgs, $targetArg)"
            item.isGroup -> {
                val valPart = item.value?.let { ", value = ${renderValue(it)}" } ?: ""
                "group($targetArg$valPart)"
            }
            else -> "pic($targetArg)"
        }
    }

    private fun emitCondition88(
        out: CodeWriter,
        cond: DataItemIr,
        parentProp: String,
        ancestors: List<String>,
        mutableConditions: Set<List<String>>,
        isTableTarget: Boolean = false,
    ) {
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
        out.line("$kw $condName by cond88($parentProp, $renderedEntries)")
    }

    private fun renderConditionRange(from: LiteralIr, to: LiteralIr): String {
        if (from is LiteralIr.NumberLit && to is LiteralIr.NumberLit) {
            val f = stmtEmitter.renderNumberLiteral(from.text)
            val t = stmtEmitter.renderNumberLiteral(to.text)
            if (f.startsWith("BigDecimal(") == t.startsWith("BigDecimal(")) {
                return "$f..$t"
            }
        }
        if (from is LiteralIr.StringLit && to is LiteralIr.StringLit) {
            return "${stmtEmitter.renderLiteral(from)}..${stmtEmitter.renderLiteral(to)}"
        }
        useImport("org.kobjects.kobalt26.runtime.data.thru")
        return "thru(${stmtEmitter.renderLiteral(from)}, ${stmtEmitter.renderLiteral(to)})"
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
                useImport("org.kobjects.kobalt26.runtime.data.COMP")
                parts.add("usage = COMP")
            }
            UsageIr.COMP_3 -> {
                useImport("org.kobjects.kobalt26.runtime.data.COMP_3")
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
            useImport("org.kobjects.kobalt26.runtime.data.SignMode")
            parts.add("signMode = SignMode.${signMode.name}")
        }
        if (currencySymbol != '$') {
            val escaped = when (currencySymbol) {
                '\\' -> "\\\\"
                '\'' -> "\\'"
                else -> currencySymbol.toString()
            }
            parts.add("currencySymbol = '$escaped'")
        }
        if (decimalPointIsComma) {
            parts.add("decimalPointIsComma = true")
        }
        return parts.joinToString(", ")
    }

    private fun renderValue(value: ValueSpecIr): String = when (value) {
        is LiteralIr -> stmtEmitter.renderLiteral(value)
        is ValueSpecIr.ConditionValues -> error("Unexpected nested ConditionValues")
    }

    private fun renderAlphabetEncoding(entries: List<AlphabetEntryIr>): String =
        "encoding.withAlphabet(${renderAlphabetEntries(entries)})"

    private fun renderAlphabetEntries(entries: List<AlphabetEntryIr>): String =
        entries.joinToString(", ") { entry ->
            when (entry) {
                is AlphabetEntryIr.Single -> renderAlphabetAtom(entry.atom)
                is AlphabetEntryIr.Range -> {
                    useImport("org.kobjects.kobalt26.runtime.encoding.alphabetThru")
                    "alphabetThru(${renderAlphabetAtom(entry.from)}, " +
                        "${renderAlphabetAtom(entry.to)})"
                }
                is AlphabetEntryIr.Also -> {
                    useImport("org.kobjects.kobalt26.runtime.encoding.also")
                    "also(${entry.atoms.joinToString(", ", transform = ::renderAlphabetAtom)})"
                }
            }
        }

    private fun renderAlphabetAtom(atom: AlphabetAtomIr): String = when (atom) {
        is AlphabetAtomIr.Literal -> "\"${escapeKotlinString(atom.text)}\""
        is AlphabetAtomIr.Ordinal -> atom.value.toString()
        is AlphabetAtomIr.Figurative -> stmtEmitter.renderFigurative(atom.kind)
    }
}
