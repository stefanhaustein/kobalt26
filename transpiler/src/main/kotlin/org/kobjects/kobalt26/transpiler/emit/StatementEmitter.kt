package org.kobjects.kobalt26.transpiler.emit

import org.kobjects.kobalt26.transpiler.ir.ArithTargetIr
import org.kobjects.kobalt26.transpiler.ir.ArithVerbIr
import org.kobjects.kobalt26.transpiler.ir.BinaryOpIr
import org.kobjects.kobalt26.transpiler.ir.BuiltinClassIr
import org.kobjects.kobalt26.transpiler.ir.EvalObjectIr
import org.kobjects.kobalt26.transpiler.ir.EvalSubjectIr
import org.kobjects.kobalt26.transpiler.ir.ExprIr
import org.kobjects.kobalt26.transpiler.ir.FieldRefIr
import org.kobjects.kobalt26.transpiler.ir.FigurativeIr
import org.kobjects.kobalt26.transpiler.ir.HandlerPairIr
import org.kobjects.kobalt26.transpiler.ir.LiteralIr
import org.kobjects.kobalt26.transpiler.ir.OpenModeIr
import org.kobjects.kobalt26.transpiler.ir.ParaRefIr
import org.kobjects.kobalt26.transpiler.ir.ParagraphIr
import org.kobjects.kobalt26.transpiler.ir.PerformControlIr
import org.kobjects.kobalt26.transpiler.ir.SearchAllKeyCheckIr
import org.kobjects.kobalt26.transpiler.ir.SetIndexModeIr
import org.kobjects.kobalt26.transpiler.ir.StatementIr
import org.kobjects.kobalt26.transpiler.ir.UnaryOpIr
import org.kobjects.kobalt26.transpiler.ir.VaryingIr

internal class StatementEmitter(
    private val out: CodeWriter,
    private val useImport: (String) -> Unit,
    private val resolveParaFn: (ParaRefIr, String?) -> String = { ref, _ ->
        IdentifierMapper.toKotlinIdentifier(ref.name)
    },
) {
    private var inSentenceBlock: Boolean = false
    private var currentSection: String? = null

    fun emitParagraph(para: ParagraphIr, fnName: String, currentSection: String? = null) {
        this.currentSection = currentSection
        out.block("fun $fnName() {") {
            emitStatements(para.statements)
        }
    }

    private fun emitStatements(stmts: List<StatementIr>) {
        for (s in stmts) emitStatement(s)
    }

    private fun emitStatement(stmt: StatementIr) {
        when (stmt) {
            is StatementIr.Move -> {
                val src = renderExpr(stmt.source)
                val rawLit = (stmt.source as? LiteralIr.NumberLit)?.text
                stmt.targets.forEachIndexed { idx, target ->
                    val srcArg = if (idx in stmt.rawLiteralTargets && rawLit != null) {
                        "\"$rawLit\""
                    } else {
                        src
                    }
                    out.line("move($srcArg, to = ${renderFieldRef(target)})")
                }
            }
            is StatementIr.MoveCorresponding -> {
                for (pair in stmt.pairs) {
                    val src = renderFieldRef(pair.source)
                    val tgt = renderFieldRef(pair.target)
                    out.line("move($src, to = $tgt)")
                }
            }
            is StatementIr.Arithmetic -> emitArithmetic(stmt)
            is StatementIr.ArithCorresponding -> emitCorrArith(stmt)
            is StatementIr.Initialize -> {
                val args = stmt.targets.joinToString(", ") { renderFieldRef(it) }
                if (stmt.replacing.isEmpty()) {
                    out.line("initialize($args)")
                } else {
                    useImport("org.kobjects.kobalt26.runtime.data.InitializeCategory")
                    val replMap = stmt.replacing.joinToString(", ") { (cat, v) ->
                        "InitializeCategory.${cat.name} to ${renderExpr(v)}"
                    }
                    out.line("initialize($args, replacing = mapOf($replMap))")
                }
            }
            is StatementIr.Compute -> emitCompute(stmt)
            is StatementIr.SetTrue -> {
                for (t in stmt.targets) {
                    out.line("${renderFieldRef(t)} = true")
                }
            }
            is StatementIr.SetSwitch -> {
                for ((sysName, isOn) in stmt.updates) {
                    out.line("setSwitch(\"${escapeKotlinString(sysName)}\", $isOn)")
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
                    SetIndexModeIr.TO -> out.line("setIndex($targetArg, to = $v)")
                    SetIndexModeIr.UP -> out.line("setIndexUp($targetArg, by = $v)")
                    SetIndexModeIr.DOWN -> out.line("setIndexDown($targetArg, by = $v)")
                }
            }
            is StatementIr.StringStmt -> emitString(stmt)
            is StatementIr.UnstringStmt -> emitUnstring(stmt)
            is StatementIr.InspectStmt -> emitInspect(stmt)
            is StatementIr.Search -> emitSearch(stmt)
            is StatementIr.SearchAll -> emitSearchAll(stmt)
            is StatementIr.If -> {
                out.line("if (${renderExpr(stmt.condition)}) {")
                out.indented { emitStatements(stmt.thenBranch) }
                if (stmt.elseBranch.isNotEmpty()) {
                    out.line("} else {")
                    out.indented { emitStatements(stmt.elseBranch) }
                }
                out.line("}")
            }
            is StatementIr.Evaluate -> emitEvaluate(stmt)
            is StatementIr.Perform -> emitPerform(stmt)
            is StatementIr.InlinePerform -> emitInlinePerform(stmt)
            is StatementIr.Open -> {
                for ((mode, names) in stmt.entries) {
                    val fn = when (mode) {
                        OpenModeIr.INPUT -> "openInput"
                        OpenModeIr.OUTPUT -> "openOutput"
                        OpenModeIr.EXTEND -> "openExtend"
                    }
                    val refs = names.joinToString(", ") { IdentifierMapper.toKotlinIdentifier(it) }
                    out.line("$fn($refs)")
                }
            }
            is StatementIr.Read -> emitRead(stmt)
            is StatementIr.Write -> {
                val recRef = renderFieldRef(stmt.record)
                val fromPart = stmt.from?.let { ", from = ${renderExpr(it)}" } ?: ""
                out.line("write($recRef$fromPart)")
            }
            is StatementIr.Close -> {
                val refs = stmt.fileNames.joinToString(", ") {
                    IdentifierMapper.toKotlinIdentifier(it)
                }
                out.line("close($refs)")
            }
            is StatementIr.GoTo -> {
                out.line("goTo(::${resolveParaFn(stmt.target, currentSection)})")
            }
            is StatementIr.GoToDepending -> {
                out.block("when (${renderFieldRef(stmt.selector)}.intValue()) {") {
                    stmt.targets.forEachIndexed { idx, target ->
                        val targetRef = "::${resolveParaFn(target, currentSection)}"
                        out.line("${idx + 1} -> goTo($targetRef)")
                    }
                }
            }
            is StatementIr.SentenceBlock -> {
                out.block("run sentence@{") {
                    val prev = inSentenceBlock
                    inSentenceBlock = true
                    emitStatements(stmt.statements)
                    inSentenceBlock = prev
                }
            }
            is StatementIr.NextSentence -> {
                if (inSentenceBlock) out.line("return@sentence")
            }
            is StatementIr.Continue -> {}
            is StatementIr.Call -> {
                val calleeClass = IdentifierMapper.toClassName(stmt.programName)
                val args = buildList {
                    add("::$calleeClass")
                    for (arg in stmt.usingArgs) {
                        add(renderFieldRef(arg))
                    }
                }
                out.line("call(${args.joinToString(", ")})")
            }
            is StatementIr.Accept -> {
                val target = renderFieldRef(stmt.target)
                val from = stmt.from
                if (from == null) {
                    out.line("accept($target)")
                } else {
                    useImport("org.kobjects.kobalt26.runtime.proc.AcceptSource")
                    out.line("accept($target, from = AcceptSource.${from.name})")
                }
            }
            is StatementIr.Display -> {
                val args = stmt.items.joinToString(", ") { renderExpr(it) }
                out.line("display($args)")
            }
            StatementIr.Exit -> out.line("exit()")
            StatementIr.GoBack -> out.line("goback()")
            StatementIr.StopRun -> out.line("stopRun()")
        }
    }

    private fun verbMeta(verb: ArithVerbIr): Pair<String, String> = when (verb) {
        ArithVerbIr.ADD -> "add" to "to"
        ArithVerbIr.SUBTRACT -> "subtract" to "from"
        ArithVerbIr.MULTIPLY -> "multiply" to "by"
        ArithVerbIr.DIVIDE_INTO -> "divide" to "into"
        ArithVerbIr.DIVIDE_BY -> "divideBy" to "by"
    }

    private fun emitCorrArith(stmt: StatementIr.ArithCorresponding) {
        val (verb, targetParam) = verbMeta(stmt.verb)
        val onErr = stmt.sizeError.on
        val notOnErr = stmt.sizeError.notOn
        when {
            stmt.pairs.isEmpty() -> emitStatements(notOnErr)
            stmt.sizeError.isEmpty -> {
                for (pair in stmt.pairs) {
                    val src = renderFieldRef(pair.source)
                    val tgt = renderFieldRef(pair.target)
                    emitCallWithSizeError(
                        verb, listOf(src, "$targetParam = $tgt"), stmt.rounded, HandlerPairIr(),
                    )
                }
            }
            stmt.pairs.size == 1 -> {
                val pair = stmt.pairs.single()
                val src = renderFieldRef(pair.source)
                val tgt = renderFieldRef(pair.target)
                emitCallWithSizeError(
                    verb, listOf(src, "$targetParam = $tgt"), stmt.rounded, stmt.sizeError,
                )
            }
            else -> {
                out.block("run {") {
                    out.line("var sizeErr = false")
                    val roundedPart = if (stmt.rounded) ", rounded = true" else ""
                    for (pair in stmt.pairs) {
                        val s = renderFieldRef(pair.source)
                        val t = renderFieldRef(pair.target)
                        out.line(
                            "$verb($s, $targetParam = $t$roundedPart, " +
                                "onSizeError = { sizeErr = true })"
                        )
                    }
                    when {
                        onErr.isNotEmpty() && notOnErr.isNotEmpty() -> {
                            out.line("if (sizeErr) {")
                            out.indented { emitStatements(onErr) }
                            out.line("} else {")
                            out.indented { emitStatements(notOnErr) }
                            out.line("}")
                        }
                        onErr.isNotEmpty() -> out.block("if (sizeErr) {") { emitStatements(onErr) }
                        else -> out.block("if (!sizeErr) {") { emitStatements(notOnErr) }
                    }
                }
            }
        }
    }

    private fun emitArithmetic(stmt: StatementIr.Arithmetic) {
        val (verb, targetParam) = verbMeta(stmt.verb)
        val multiSourceVerb = stmt.verb == ArithVerbIr.ADD || stmt.verb == ArithVerbIr.SUBTRACT
        val args: List<String>
        val rounded: Boolean

        if (stmt.givingTargets.isNotEmpty()) {
            if (stmt.verb == ArithVerbIr.ADD) {
                val allSources = stmt.givingOperand?.let { stmt.sources + it } ?: stmt.sources
                if (allSources.size == 2 && stmt.givingTargets.size == 1) {
                    val g = stmt.givingTargets.single()
                    args = listOf(
                        renderExpr(allSources[0]),
                        renderExpr(allSources[1]),
                        "giving = ${renderFieldRef(g.ref)}",
                    )
                    rounded = g.rounded
                } else {
                    val srcList = allSources.joinToString(", ", transform = ::renderExpr)
                    val tgtList =
                        stmt.givingTargets.joinToString(", ", transform = ::renderArithTarget)
                    args = listOf("listOf($srcList)", "giving = listOf($tgtList)")
                    rounded = false
                }
            } else {
                val sec = renderExpr(requireNotNull(stmt.givingOperand))
                if (stmt.sources.size == 1 && stmt.givingTargets.size == 1) {
                    val g = stmt.givingTargets.single()
                    args = buildList {
                        add(renderExpr(stmt.sources.single()))
                        add("$targetParam = $sec")
                        add("giving = ${renderFieldRef(g.ref)}")
                        stmt.remainder?.let { add("remainder = { ${renderFieldRef(it)} }") }
                    }
                    rounded = g.rounded
                } else {
                    val srcArg = if (multiSourceVerb) {
                        "listOf(${stmt.sources.joinToString(", ", transform = ::renderExpr)})"
                    } else {
                        renderExpr(stmt.sources.single())
                    }
                    val tgtList =
                        stmt.givingTargets.joinToString(", ", transform = ::renderArithTarget)
                    args = listOf(srcArg, "$targetParam = $sec", "giving = listOf($tgtList)")
                    rounded = false
                }
            }
        } else if (stmt.sources.size == 1 && stmt.inPlaceTargets.size == 1) {
            val t = stmt.inPlaceTargets.single()
            args = listOf(
                renderExpr(stmt.sources.single()),
                "$targetParam = ${renderFieldRef(t.ref)}",
            )
            rounded = t.rounded
        } else {
            val srcArg = if (multiSourceVerb) {
                "listOf(${stmt.sources.joinToString(", ", transform = ::renderExpr)})"
            } else {
                renderExpr(stmt.sources.single())
            }
            val tgtList = stmt.inPlaceTargets.joinToString(", ", transform = ::renderArithTarget)
            args = listOf(srcArg, "$targetParam = listOf($tgtList)")
            rounded = false
        }

        emitCallWithSizeError(verb, args, rounded, stmt.sizeError)
    }

    private fun emitCompute(stmt: StatementIr.Compute) {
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
        val exprCode = renderExpr(stmt.expression)
        if (stmt.sizeError.isEmpty) {
            out.line("compute(${baseArgs.joinToString(", ")}) { $exprCode }")
        } else {
            out.block("compute(", ") { $exprCode }") {
                for (a in baseArgs) out.line("$a,")
                emitHandlerPair(stmt.sizeError, "onSizeError", "notOnSizeError")
            }
        }
    }

    private fun emitString(stmt: StatementIr.StringStmt) {
        useImport("org.kobjects.kobalt26.runtime.ops.StringPart")
        out.block("string(", ")") {
            for (p in stmt.parts) {
                val delim = p.delimitedBy?.let { ", delimitedBy = ${renderExpr(it)}" } ?: ""
                out.line("StringPart(${renderExpr(p.value)}$delim),")
            }
            out.line("into = ${renderFieldRef(stmt.into)},")
            stmt.pointer?.let { out.line("pointer = ${renderFieldRef(it)},") }
            emitHandlerPair(stmt.overflow, "onOverflow", "notOnOverflow")
        }
    }

    private fun emitUnstring(stmt: StatementIr.UnstringStmt) {
        out.block("unstring(", ")") {
            out.line("source = ${renderExpr(stmt.source)},")
            if (stmt.delimiters.isNotEmpty()) {
                useImport("org.kobjects.kobalt26.runtime.ops.UnstringDelimiter")
                val delims = stmt.delimiters.joinToString(", ") { d ->
                    val allPart = if (d.all) ", all = true" else ""
                    "UnstringDelimiter(${renderExpr(d.value)}$allPart)"
                }
                out.line("delimiters = listOf($delims),")
            }
            val needsTargets = stmt.into.any { it.delimiter != null || it.count != null }
            if (needsTargets) {
                useImport("org.kobjects.kobalt26.runtime.ops.UnstringTarget")
                val targetList = stmt.into.joinToString(", ") { t ->
                    val parts = buildList {
                        add(renderFieldRef(t.field))
                        t.delimiter?.let { add("delimiter = ${renderFieldRef(it)}") }
                        t.count?.let { add("count = ${renderFieldRef(it)}") }
                    }
                    "UnstringTarget(${parts.joinToString(", ")})"
                }
                out.line("into = listOf($targetList),")
            } else {
                val intoList = stmt.into.joinToString(", ") { renderFieldRef(it.field) }
                out.line("into = listOf($intoList),")
            }
            stmt.pointer?.let { out.line("pointer = ${renderFieldRef(it)},") }
            stmt.tallying?.let { out.line("tallying = ${renderFieldRef(it)},") }
            emitHandlerPair(stmt.overflow, "onOverflow", "notOnOverflow")
        }
    }

    private fun emitInspect(stmt: StatementIr.InspectStmt) {
        val target = renderFieldRef(stmt.target)
        if (stmt.tallying.size == 1) {
            val t = stmt.tallying.single()
            useImport("org.kobjects.kobalt26.runtime.ops.InspectMode")
            val parts = buildList {
                add(target)
                add("counter = ${renderFieldRef(t.counter)}")
                add("mode = InspectMode.${t.mode}")
                t.pattern?.let { add("pattern = ${renderExpr(it)}") }
                t.before?.let { add("before = ${renderExpr(it)}") }
                t.after?.let { add("after = ${renderExpr(it)}") }
            }
            out.line("inspectTallying(${parts.joinToString(", ")})")
        } else if (stmt.tallying.size > 1) {
            useImport("org.kobjects.kobalt26.runtime.ops.InspectMode")
            useImport("org.kobjects.kobalt26.runtime.ops.InspectTallyClause")
            out.block("inspectTallying($target, listOf(", "))") {
                for (t in stmt.tallying) {
                    val parts = buildList {
                        add("counter = ${renderFieldRef(t.counter)}")
                        add("mode = InspectMode.${t.mode}")
                        t.pattern?.let { add("pattern = ${renderExpr(it)}") }
                        t.before?.let { add("before = ${renderExpr(it)}") }
                        t.after?.let { add("after = ${renderExpr(it)}") }
                    }
                    out.line("InspectTallyClause(${parts.joinToString(", ")}),")
                }
            }
        }
        if (stmt.replacing.size == 1) {
            val r = stmt.replacing.single()
            useImport("org.kobjects.kobalt26.runtime.ops.InspectMode")
            val parts = buildList {
                add(target)
                add("mode = InspectMode.${r.mode}")
                r.pattern?.let { add("pattern = ${renderExpr(it)}") }
                add("by = ${renderExpr(r.by)}")
                r.before?.let { add("before = ${renderExpr(it)}") }
                r.after?.let { add("after = ${renderExpr(it)}") }
            }
            out.line("inspectReplacing(${parts.joinToString(", ")})")
        } else if (stmt.replacing.size > 1) {
            useImport("org.kobjects.kobalt26.runtime.ops.InspectMode")
            useImport("org.kobjects.kobalt26.runtime.ops.InspectReplaceClause")
            out.block("inspectReplacing($target, listOf(", "))") {
                for (r in stmt.replacing) {
                    val parts = buildList {
                        add("mode = InspectMode.${r.mode}")
                        r.pattern?.let { add("pattern = ${renderExpr(it)}") }
                        add("by = ${renderExpr(r.by)}")
                        r.before?.let { add("before = ${renderExpr(it)}") }
                        r.after?.let { add("after = ${renderExpr(it)}") }
                    }
                    out.line("InspectReplaceClause(${parts.joinToString(", ")}),")
                }
            }
        }
        stmt.converting?.let { c ->
            val parts = buildList {
                add(target)
                add("from = ${renderExpr(c.from)}")
                add("to = ${renderExpr(c.to)}")
                c.before?.let { add("before = ${renderExpr(it)}") }
                c.after?.let { add("after = ${renderExpr(it)}") }
            }
            out.line("inspectConverting(${parts.joinToString(", ")})")
        }
    }

    private fun emitSearch(stmt: StatementIr.Search) {
        out.block("search(", ")") {
            out.line("table = ${renderFieldRef(stmt.table)},")
            out.line("index = ${renderFieldRef(requireNotNull(stmt.index))},")
            stmt.varying?.let { out.line("varying = ${renderFieldRef(it)},") }
            if (stmt.atEnd.isNotEmpty()) {
                out.block("atEnd = {", "},") { emitStatements(stmt.atEnd) }
            }
            out.block("whenBranches = listOf(", "),") {
                for (b in stmt.whenBranches) {
                    out.block("({ ${renderExpr(b.match)} } to {", "}),") {
                        emitStatements(b.body)
                    }
                }
            }
        }
    }

    private fun emitSearchAll(stmt: StatementIr.SearchAll) {
        out.block("searchAll(", ")") {
            out.line("table = ${renderFieldRef(stmt.table)},")
            out.line("index = ${renderFieldRef(requireNotNull(stmt.index))},")
            if (stmt.atEnd.isNotEmpty()) {
                out.block("atEnd = {", "},") { emitStatements(stmt.atEnd) }
            }
            if (stmt.keyChecks.size == 1) {
                val check = stmt.keyChecks.single()
                out.line("compare = { ${renderSearchAllCompare(check)} },")
            } else {
                out.block("compare = {", "},") {
                    out.line("var cmp = ${renderSearchAllCompare(stmt.keyChecks.first())}")
                    for (check in stmt.keyChecks.drop(1)) {
                        out.line("if (cmp == 0) cmp = ${renderSearchAllCompare(check)}")
                    }
                    out.line("cmp")
                }
            }
            if (stmt.body.isEmpty()) {
                out.line("onFound = {},")
            } else {
                out.block("onFound = {", "},") { emitStatements(stmt.body) }
            }
        }
    }

    private fun renderSearchAllCompare(check: SearchAllKeyCheckIr): String {
        val cmp = "${renderFieldRef(check.key)}.compareTo(${renderExpr(check.value)})"
        return if (check.ascending) cmp else "-($cmp)"
    }

    private fun emitEvaluate(stmt: StatementIr.Evaluate) {
        out.block("when {") {
            for (branch in stmt.branches) {
                val clauseConds = branch.clauses.map { clause ->
                    val checks = clause.mapIndexedNotNull { idx, obj ->
                        renderEvalCheck(stmt.subjects[idx], obj)
                    }
                    when (checks.size) {
                        0 -> "true"
                        1 -> checks.single()
                        else -> "(${checks.joinToString(" && ")})"
                    }
                }
                val cond = if (clauseConds.size == 1) {
                    clauseConds.single()
                } else {
                    clauseConds.joinToString(" || ")
                }
                out.block("$cond -> {") { emitStatements(branch.body) }
            }
            if (stmt.otherBranch.isNotEmpty()) {
                out.block("else -> {") { emitStatements(stmt.otherBranch) }
            }
        }
    }

    private fun renderEvalCheck(subject: EvalSubjectIr, obj: EvalObjectIr): String? = when (obj) {
        EvalObjectIr.AnyMatch -> null
        is EvalObjectIr.ValueMatch -> when {
            subject.expr == ExprIr.BoolLit(true) -> renderExpr(obj.value)
            subject.expr == ExprIr.BoolLit(false) -> "!(${renderExpr(obj.value)})"
            subject.isBoolean -> when (obj.value) {
                ExprIr.BoolLit(true) -> renderExpr(subject.expr)
                ExprIr.BoolLit(false) -> "!(${renderExpr(subject.expr)})"
                else -> "(${renderExpr(subject.expr)} == ${renderExpr(obj.value)})"
            }
            obj.thru != null -> {
                val s = renderExpr(subject.expr)
                val range = "($s >= ${renderExpr(obj.value)} && $s <= ${renderExpr(obj.thru)})"
                if (obj.negated) "!$range" else range
            }
            else -> {
                val eq = "${renderReceiver(subject.expr)}.isEqualTo(${renderExpr(obj.value)})"
                if (obj.negated) "!$eq" else eq
            }
        }
    }

    private fun emitPerform(stmt: StatementIr.Perform) {
        val target = "::${resolveParaFn(stmt.target, currentSection)}"
        val thruPart = stmt.thru?.let {
            ", thru = ::${resolveParaFn(it, currentSection)}"
        } ?: ""
        emitPerformControl(stmt.control, targetArg = "$target$thruPart", body = null)
    }

    private fun emitInlinePerform(stmt: StatementIr.InlinePerform) {
        emitPerformControl(stmt.control, targetArg = null, body = stmt.body)
    }

    private fun emitPerformControl(
        ctrl: PerformControlIr,
        targetArg: String?,
        body: List<StatementIr>?,
    ) {
        fun emitMultiArgCall(open: String, args: () -> Unit) {
            out.line(open)
            out.indented(args)
            if (body != null) {
                out.block(") {") { emitStatements(body) }
            } else {
                out.line(")")
            }
        }
        when {
            ctrl.varying.size == 1 -> {
                val v = ctrl.varying.single()
                val lazy = needsLazyVarying(v)
                emitMultiArgCall("performVarying(") {
                    if (targetArg != null) out.line("$targetArg,")
                    out.line("variable = ${wrapIfLazy(renderFieldRef(v.variable), lazy)},")
                    out.line("from = ${wrapIfLazy(renderExpr(v.from), lazy)},")
                    out.line("by = ${wrapIfLazy(renderExpr(v.by), lazy)},")
                    if (ctrl.testAfter) out.line("testAfter = true,")
                    out.line("until = { ${renderExpr(v.until)} },")
                }
            }
            ctrl.varying.size > 1 -> {
                emitMultiArgCall("performVarying(") {
                    if (targetArg != null) out.line("$targetArg,")
                    emitVaryingClauses(ctrl.varying)
                    if (ctrl.testAfter) out.line("testAfter = true,")
                }
            }
            ctrl.until != null -> {
                val untilCode = renderExpr(ctrl.until)
                if (body != null) {
                    val testAfterArg = if (ctrl.testAfter) "testAfter = true, " else ""
                    out.block("performUntil(${testAfterArg}until = { $untilCode }) {") {
                        emitStatements(body)
                    }
                } else {
                    val testAfterPart = if (ctrl.testAfter) ", testAfter = true" else ""
                    out.line("performUntil($targetArg$testAfterPart, until = { $untilCode })")
                }
            }
            ctrl.times != null -> {
                val timesCode = renderExpr(ctrl.times)
                if (body != null) {
                    out.block("performTimes($timesCode) {") { emitStatements(body) }
                } else {
                    out.line("performTimes($targetArg, times = $timesCode)")
                }
            }
            body != null -> emitStatements(body)
            else -> out.line("perform($targetArg)")
        }
    }

    private fun needsLazyVarying(v: VaryingIr): Boolean =
        v.variable.subscripts.isNotEmpty() || v.variable.refMod != null
            || hasDynamicRef(v.from) || hasDynamicRef(v.by)

    private fun hasDynamicRef(expr: ExprIr): Boolean = when (expr) {
        is ExprIr.Ref -> expr.ref.subscripts.isNotEmpty() || expr.ref.refMod != null
        is ExprIr.Unary -> hasDynamicRef(expr.operand)
        is ExprIr.Binary -> hasDynamicRef(expr.left) || hasDynamicRef(expr.right)
        is ExprIr.ClassTest -> hasDynamicRef(expr.target)
        is ExprIr.UserClassTest -> hasDynamicRef(expr.target)
        else -> false
    }

    private fun wrapIfLazy(code: String, lazy: Boolean): String = if (lazy) "{ $code }" else code

    private fun emitVaryingClauses(clauses: List<VaryingIr>) {
        out.block("clauses = listOf(", "),") {
            for (v in clauses) {
                val lazy = needsLazyVarying(v)
                val vRef = wrapIfLazy(renderFieldRef(v.variable), lazy)
                val vFrom = wrapIfLazy(renderExpr(v.from), lazy)
                val vBy = wrapIfLazy(renderExpr(v.by), lazy)
                val vUntil = renderExpr(v.until)
                out.line("varying($vRef, from = $vFrom, by = $vBy, until = { $vUntil }),")
            }
        }
    }

    private fun emitRead(stmt: StatementIr.Read) {
        val fileRef = IdentifierMapper.toKotlinIdentifier(stmt.fileName)
        val intoPart = stmt.into?.let { ", into = ${renderFieldRef(it)}" } ?: ""
        if (stmt.atEnd.isEmpty) {
            out.line("read($fileRef$intoPart)")
        } else {
            out.block("read(", ")") {
                out.line("$fileRef$intoPart,")
                emitHandlerPair(stmt.atEnd, "atEnd", "notAtEnd")
            }
        }
    }

    private fun renderArithTarget(t: ArithTargetIr): String =
        if (t.rounded) "target(${renderFieldRef(t.ref)}, rounded = true)"
        else "target(${renderFieldRef(t.ref)})"

    private fun emitHandlerPair(handlers: HandlerPairIr, onName: String, notOnName: String) {
        if (handlers.on.isNotEmpty()) {
            out.block("$onName = {", "},") { emitStatements(handlers.on) }
        }
        if (handlers.notOn.isNotEmpty()) {
            out.block("$notOnName = {", "},") { emitStatements(handlers.notOn) }
        }
    }

    private fun emitCallWithSizeError(
        verb: String,
        baseArgs: List<String>,
        rounded: Boolean,
        sizeError: HandlerPairIr,
    ) {
        val args = baseArgs.toMutableList()
        if (rounded) args.add("rounded = true")
        if (sizeError.isEmpty) {
            out.line("$verb(${args.joinToString(", ")})")
        } else {
            out.block("$verb(", ")") {
                for (a in args) out.line("$a,")
                emitHandlerPair(sizeError, "onSizeError", "notOnSizeError")
            }
        }
    }

    fun renderFieldRef(ref: FieldRefIr): String {
        val path = ref.resolvedPath.ifEmpty { listOf(ref.name) }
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

    fun renderNumberLiteral(raw: String): String {
        val trimmed = raw.trim()
        if ('.' in trimmed) {
            useImport("java.math.BigDecimal")
            return "BigDecimal(\"$trimmed\")"
        }
        val negative = trimmed.startsWith('-')
        val digits = trimmed.trimStart('+', '-').trimStart('0').ifEmpty { "0" }
        val normalized = if (negative && digits != "0") "-$digits" else digits
        return if (digits.length > 9) {
            useImport("java.math.BigDecimal")
            "BigDecimal(\"$normalized\")"
        } else {
            normalized
        }
    }

    fun renderFigurative(kind: FigurativeIr): String = when (kind) {
        FigurativeIr.SPACES -> {
            useImport("org.kobjects.kobalt26.runtime.data.SPACES")
            "SPACES"
        }
        FigurativeIr.ZEROS -> {
            useImport("org.kobjects.kobalt26.runtime.data.ZEROS")
            "ZEROS"
        }
        FigurativeIr.QUOTES -> {
            useImport("org.kobjects.kobalt26.runtime.data.QUOTES")
            "QUOTES"
        }
        FigurativeIr.LOW_VALUES -> {
            useImport("org.kobjects.kobalt26.runtime.data.LOW_VALUES")
            "LOW_VALUES"
        }
        FigurativeIr.HIGH_VALUES -> {
            useImport("org.kobjects.kobalt26.runtime.data.HIGH_VALUES")
            "HIGH_VALUES"
        }
    }

    private fun renderAllLiteral(text: String): String {
        useImport("org.kobjects.kobalt26.runtime.data.allOf")
        return "allOf(\"${escapeKotlinString(text)}\")"
    }

    fun renderLiteral(lit: LiteralIr): String = when (lit) {
        is LiteralIr.StringLit -> "\"${escapeKotlinString(lit.text)}\""
        is LiteralIr.AllLit -> renderAllLiteral(lit.text)
        is LiteralIr.NumberLit -> renderNumberLiteral(lit.text)
        is LiteralIr.Figurative -> renderFigurative(lit.kind)
    }

    fun renderExpr(expr: ExprIr): String = when (expr) {
        is ExprIr.Ref -> renderFieldRef(expr.ref)
        is LiteralIr -> renderLiteral(expr)
        is ExprIr.BoolLit -> expr.value.toString()
        is ExprIr.Unary -> when (expr.op) {
            UnaryOpIr.NOT -> {
                val inner = renderExpr(expr.operand)
                if (expr.operand is ExprIr.Ref) "!$inner" else "!($inner)"
            }
            UnaryOpIr.PLUS, UnaryOpIr.MINUS -> {
                val sym = if (expr.op == UnaryOpIr.MINUS) "-" else "+"
                val opd = expr.operand
                if (opd is LiteralIr.NumberLit
                    && !opd.text.startsWith('+')
                    && !opd.text.startsWith('-')
                ) {
                    renderNumberLiteral(sym + opd.text)
                } else {
                    "$sym(${renderExpr(opd)})"
                }
            }
        }
        is ExprIr.ClassTest -> {
            val fn = when (expr.kind) {
                BuiltinClassIr.NUMERIC -> "isNumeric"
                BuiltinClassIr.ALPHABETIC -> "isAlphabetic"
                BuiltinClassIr.ALPHABETIC_LOWER -> "isAlphabeticLower"
                BuiltinClassIr.ALPHABETIC_UPPER -> "isAlphabeticUpper"
            }
            "${renderReceiver(expr.target)}.$fn()"
        }
        is ExprIr.UserClassTest -> {
            val cls = IdentifierMapper.toKotlinIdentifier(expr.className)
            "${renderReceiver(expr.target)}.isInClass($cls)"
        }
        is ExprIr.Binary -> when (expr.op) {
            BinaryOpIr.EQ -> "${renderReceiver(expr.left)}.isEqualTo(${renderExpr(expr.right)})"
            BinaryOpIr.NEQ -> "!${renderReceiver(expr.left)}.isEqualTo(${renderExpr(expr.right)})"
            BinaryOpIr.AND -> "(${renderExpr(expr.left)} && ${renderExpr(expr.right)})"
            BinaryOpIr.OR -> "(${renderExpr(expr.left)} || ${renderExpr(expr.right)})"
            BinaryOpIr.ADD -> {
                val l = renderArithOperand(expr.left, expr.op, false)
                val r = renderArithOperand(expr.right, expr.op, true)
                "$l + $r"
            }
            BinaryOpIr.SUB -> {
                val l = renderArithOperand(expr.left, expr.op, false)
                val r = renderArithOperand(expr.right, expr.op, true)
                "$l - $r"
            }
            BinaryOpIr.MUL -> {
                val l = renderArithOperand(expr.left, expr.op, false)
                val r = renderArithOperand(expr.right, expr.op, true)
                "$l * $r"
            }
            BinaryOpIr.DIV -> {
                val l = renderArithOperand(expr.left, expr.op, false)
                val r = renderArithOperand(expr.right, expr.op, true)
                val adjL = if (isPureIntExpr(expr.left) && isPureIntExpr(expr.right)) {
                    if (expr.left is ExprIr.Binary || expr.left is ExprIr.Unary) {
                        "($l).toBigDecimal()"
                    } else {
                        "$l.toBigDecimal()"
                    }
                } else {
                    l
                }
                "$adjL / $r"
            }
            BinaryOpIr.POW -> "pow(${renderExpr(expr.left)}, ${renderExpr(expr.right)})"
            BinaryOpIr.LT -> "${renderExpr(expr.left)} < ${renderExpr(expr.right)}"
            BinaryOpIr.LE -> "${renderExpr(expr.left)} <= ${renderExpr(expr.right)}"
            BinaryOpIr.GT -> "${renderExpr(expr.left)} > ${renderExpr(expr.right)}"
            BinaryOpIr.GE -> "${renderExpr(expr.left)} >= ${renderExpr(expr.right)}"
        }
    }

    private fun arithPrec(op: BinaryOpIr): Int = when (op) {
        BinaryOpIr.ADD, BinaryOpIr.SUB -> 1
        BinaryOpIr.MUL, BinaryOpIr.DIV -> 2
        else -> 3
    }

    private fun renderArithOperand(
        operand: ExprIr,
        parentOp: BinaryOpIr,
        isRight: Boolean,
    ): String {
        val code = renderExpr(operand)
        if (operand !is ExprIr.Binary || operand.op == BinaryOpIr.POW) return code
        val pChild = arithPrec(operand.op)
        val pParent = arithPrec(parentOp)
        val needsParens = pChild < pParent || (
            isRight && pChild == pParent
                && (parentOp == BinaryOpIr.SUB || parentOp == BinaryOpIr.DIV)
            )
        return if (needsParens) "($code)" else code
    }

    private fun isPureIntExpr(expr: ExprIr): Boolean = when (expr) {
        is LiteralIr.NumberLit -> '.' !in expr.text
            && expr.text.trimStart('+', '-').trimStart('0').length <= 9
        is ExprIr.Unary -> expr.op != UnaryOpIr.NOT && isPureIntExpr(expr.operand)
        is ExprIr.Binary -> expr.op in setOf(BinaryOpIr.ADD, BinaryOpIr.SUB, BinaryOpIr.MUL)
            && isPureIntExpr(expr.left) && isPureIntExpr(expr.right)
        else -> false
    }

    private fun renderReceiver(expr: ExprIr): String {
        val rendered = renderExpr(expr)
        if (expr is ExprIr.Binary && expr.op == BinaryOpIr.POW) return rendered
        return if (expr is ExprIr.Binary || expr is ExprIr.Unary) "($rendered)" else rendered
    }
}

internal fun escapeKotlinString(s: String): String =
    s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
