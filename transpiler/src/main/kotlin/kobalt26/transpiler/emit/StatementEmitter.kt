package kobalt26.transpiler.emit

import kobalt26.transpiler.ir.ArithTargetIr
import kobalt26.transpiler.ir.ArithVerbIr
import kobalt26.transpiler.ir.ExprIr
import kobalt26.transpiler.ir.FieldRefIr
import kobalt26.transpiler.ir.HandlerPairIr
import kobalt26.transpiler.ir.OpenModeIr
import kobalt26.transpiler.ir.ParagraphIr
import kobalt26.transpiler.ir.PerformControlIr
import kobalt26.transpiler.ir.StatementIr
import kobalt26.transpiler.ir.VaryingIr

internal class StatementEmitter(
    private val line: (String) -> Unit,
    private val useImport: (String) -> Unit,
) {
    private var inSentenceBlock: Boolean = false

    fun emitParagraph(
        para: ParagraphIr,
        indent: Int,
        fnName: String = IdentifierMapper.toKotlinIdentifier(para.name),
    ) {
        val pad = "    ".repeat(indent)
        line("${pad}fun $fnName() {")
        for (stmt in para.statements) {
            emitStatement(stmt, indent + 1)
        }
        line("$pad}")
    }

    fun emitStatement(stmt: StatementIr, indent: Int) {
        val pad = "    ".repeat(indent)
        when (stmt) {
            is StatementIr.Move -> {
                val src = renderExpr(stmt.source)
                val rawLit = (stmt.source as? ExprIr.NumberLit)?.text
                stmt.targets.forEachIndexed { idx, target ->
                    val srcArg = if (idx in stmt.rawLiteralTargets && rawLit != null) {
                        "\"$rawLit\""
                    } else {
                        src
                    }
                    line("${pad}move($srcArg, to = ${renderFieldRef(target)})")
                }
            }
            is StatementIr.MoveCorresponding -> {
                for (pair in stmt.pairs) {
                    val src = renderFieldRef(pair.source)
                    val tgt = renderFieldRef(pair.target)
                    line("${pad}move($src, to = $tgt)")
                }
            }
            is StatementIr.Arithmetic -> emitArithmetic(stmt, indent)
            is StatementIr.ArithCorresponding -> emitCorrArith(stmt, indent)
            is StatementIr.Initialize -> {
                val args = stmt.targets.joinToString(", ") { renderFieldRef(it) }
                line("${pad}initialize($args)")
            }
            is StatementIr.Compute -> emitCompute(stmt, indent)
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
            is StatementIr.StringStmt -> emitString(stmt, indent)
            is StatementIr.UnstringStmt -> emitUnstring(stmt, indent)
            is StatementIr.InspectStmt -> emitInspect(stmt, indent)
            is StatementIr.Search -> emitSearch(stmt, indent)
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
            is StatementIr.Evaluate -> emitEvaluate(stmt, indent)
            is StatementIr.Perform -> emitPerform(stmt, indent)
            is StatementIr.InlinePerform -> emitInlinePerform(stmt, indent)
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
            is StatementIr.Read -> emitRead(stmt, indent)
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
            is StatementIr.GoToDepending -> {
                line("${pad}when (${renderFieldRef(stmt.selector)}.intValue()) {")
                stmt.targets.forEachIndexed { idx, target ->
                    val targetRef = "::${IdentifierMapper.toKotlinIdentifier(target)}"
                    line("$pad    ${idx + 1} -> goTo($targetRef)")
                }
                line("$pad}")
            }
            is StatementIr.SentenceBlock -> {
                line("${pad}run sentence@{")
                val prev = inSentenceBlock
                inSentenceBlock = true
                for (s in stmt.statements) emitStatement(s, indent + 1)
                inSentenceBlock = prev
                line("$pad}")
            }
            is StatementIr.NextSentence -> {
                if (inSentenceBlock) line("${pad}return@sentence")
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

    private fun verbMeta(verb: ArithVerbIr): Pair<String, String> = when (verb) {
        ArithVerbIr.ADD -> "add" to "to"
        ArithVerbIr.SUBTRACT -> "subtract" to "from"
        ArithVerbIr.MULTIPLY -> "multiply" to "by"
        ArithVerbIr.DIVIDE_INTO -> "divide" to "into"
        ArithVerbIr.DIVIDE_BY -> "divideBy" to "by"
    }

    private fun emitCorrArith(stmt: StatementIr.ArithCorresponding, indent: Int) {
        val (verb, targetParam) = verbMeta(stmt.verb)
        val pad = "    ".repeat(indent)
        val onErr = stmt.sizeError.on
        val notOnErr = stmt.sizeError.notOn
        when {
            stmt.pairs.isEmpty() -> {
                for (s in notOnErr) emitStatement(s, indent)
            }
            stmt.sizeError.isEmpty -> {
                for (pair in stmt.pairs) {
                    val src = renderFieldRef(pair.source)
                    val tgt = renderFieldRef(pair.target)
                    emitCallWithSizeError(
                        verb,
                        listOf(src, "$targetParam = $tgt"),
                        stmt.rounded,
                        HandlerPairIr(),
                        indent,
                    )
                }
            }
            stmt.pairs.size == 1 -> {
                val pair = stmt.pairs.single()
                val src = renderFieldRef(pair.source)
                val tgt = renderFieldRef(pair.target)
                emitCallWithSizeError(
                    verb,
                    listOf(src, "$targetParam = $tgt"),
                    stmt.rounded,
                    stmt.sizeError,
                    indent,
                )
            }
            else -> {
                line("${pad}run {")
                line("$pad    var sizeErr = false")
                val roundedPart = if (stmt.rounded) ", rounded = true" else ""
                for (pair in stmt.pairs) {
                    val s = renderFieldRef(pair.source)
                    val t = renderFieldRef(pair.target)
                    val call = "$verb($s, $targetParam = $t$roundedPart, " +
                        "onSizeError = { sizeErr = true })"
                    line("$pad    $call")
                }
                if (onErr.isNotEmpty() && notOnErr.isNotEmpty()) {
                    line("$pad    if (sizeErr) {")
                    for (s in onErr) emitStatement(s, indent + 2)
                    line("$pad    } else {")
                    for (s in notOnErr) emitStatement(s, indent + 2)
                    line("$pad    }")
                } else if (onErr.isNotEmpty()) {
                    line("$pad    if (sizeErr) {")
                    for (s in onErr) emitStatement(s, indent + 2)
                    line("$pad    }")
                } else {
                    line("$pad    if (!sizeErr) {")
                    for (s in notOnErr) emitStatement(s, indent + 2)
                    line("$pad    }")
                }
                line("$pad}")
            }
        }
    }

    private fun emitArithmetic(stmt: StatementIr.Arithmetic, indent: Int) {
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

        emitCallWithSizeError(verb, args, rounded, stmt.sizeError, indent)
    }

    private fun emitCompute(stmt: StatementIr.Compute, indent: Int) {
        val pad = "    ".repeat(indent)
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
            line("${pad}compute(${baseArgs.joinToString(", ")}) { $exprCode }")
        } else {
            line("${pad}compute(")
            for (a in baseArgs) line("$pad    $a,")
            emitHandlerPair(stmt.sizeError, "onSizeError", "notOnSizeError", indent + 1)
            line("$pad) { $exprCode }")
        }
    }

    private fun emitString(stmt: StatementIr.StringStmt, indent: Int) {
        val pad = "    ".repeat(indent)
        useImport("kobalt26.runtime.ops.StringPart")
        line("${pad}string(")
        for (p in stmt.parts) {
            val delim = p.delimitedBy?.let { ", delimitedBy = ${renderExpr(it)}" } ?: ""
            line("$pad    StringPart(${renderExpr(p.value)}$delim),")
        }
        line("$pad    into = ${renderFieldRef(stmt.into)},")
        stmt.pointer?.let { line("$pad    pointer = ${renderFieldRef(it)},") }
        emitHandlerPair(stmt.overflow, "onOverflow", "notOnOverflow", indent + 1)
        line("$pad)")
    }

    private fun emitUnstring(stmt: StatementIr.UnstringStmt, indent: Int) {
        val pad = "    ".repeat(indent)
        line("${pad}unstring(")
        line("$pad    source = ${renderExpr(stmt.source)},")
        if (stmt.delimiters.isNotEmpty()) {
            useImport("kobalt26.runtime.ops.UnstringDelimiter")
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
        emitHandlerPair(stmt.overflow, "onOverflow", "notOnOverflow", indent + 1)
        line("$pad)")
    }

    private fun emitInspect(stmt: StatementIr.InspectStmt, indent: Int) {
        val pad = "    ".repeat(indent)
        val target = renderFieldRef(stmt.target)
        for (t in stmt.tallying) {
            useImport("kobalt26.runtime.ops.InspectMode")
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
            useImport("kobalt26.runtime.ops.InspectMode")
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

    private fun emitSearch(stmt: StatementIr.Search, indent: Int) {
        val pad = "    ".repeat(indent)
        line("${pad}search(")
        line("$pad    table = ${renderFieldRef(stmt.table)},")
        line("$pad    index = ${renderFieldRef(requireNotNull(stmt.index))},")
        if (stmt.varying != null) {
            line("$pad    varying = ${renderFieldRef(stmt.varying)},")
        }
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

    private fun emitEvaluate(stmt: StatementIr.Evaluate, indent: Int) {
        val pad = "    ".repeat(indent)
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

    private fun emitPerform(stmt: StatementIr.Perform, indent: Int) {
        val target = "::${IdentifierMapper.toKotlinIdentifier(stmt.target)}"
        val thruPart = stmt.thru?.let {
            ", thru = ::${IdentifierMapper.toKotlinIdentifier(it)}"
        } ?: ""
        emitPerformControl(
            stmt.control,
            targetArg = "$target$thruPart",
            body = null,
            indent = indent,
        )
    }

    private fun emitInlinePerform(stmt: StatementIr.InlinePerform, indent: Int) {
        emitPerformControl(stmt.control, targetArg = null, body = stmt.body, indent = indent)
    }

    private fun emitPerformControl(
        ctrl: PerformControlIr,
        targetArg: String?,
        body: List<StatementIr>?,
        indent: Int,
    ) {
        val pad = "    ".repeat(indent)
        fun closeCall() {
            if (body != null) {
                line("$pad) {")
                for (s in body) emitStatement(s, indent + 1)
                line("$pad}")
            } else {
                line("$pad)")
            }
        }
        when {
            ctrl.varying.size == 1 -> {
                val v = ctrl.varying.single()
                val lazy = needsLazyVarying(v)
                line("${pad}performVarying(")
                if (targetArg != null) line("$pad    $targetArg,")
                line("$pad    variable = ${wrapIfLazy(renderFieldRef(v.variable), lazy)},")
                line("$pad    from = ${wrapIfLazy(renderExpr(v.from), lazy)},")
                line("$pad    by = ${wrapIfLazy(renderExpr(v.by), lazy)},")
                if (ctrl.testAfter) line("$pad    testAfter = true,")
                line("$pad    until = { ${renderExpr(v.until)} },")
                closeCall()
            }
            ctrl.varying.size > 1 -> {
                line("${pad}performVarying(")
                if (targetArg != null) line("$pad    $targetArg,")
                emitVaryingClauses(ctrl.varying, pad)
                if (ctrl.testAfter) line("$pad    testAfter = true,")
                closeCall()
            }
            ctrl.until != null -> {
                val untilCode = renderExpr(ctrl.until)
                if (body != null) {
                    val testAfterArg = if (ctrl.testAfter) "testAfter = true, " else ""
                    line("${pad}performUntil(${testAfterArg}until = { $untilCode }) {")
                    for (s in body) emitStatement(s, indent + 1)
                    line("$pad}")
                } else {
                    val testAfterPart = if (ctrl.testAfter) ", testAfter = true" else ""
                    line("${pad}performUntil($targetArg$testAfterPart, until = { $untilCode })")
                }
            }
            ctrl.times != null -> {
                val timesCode = renderExpr(ctrl.times)
                if (body != null) {
                    line("${pad}performTimes($timesCode) {")
                    for (s in body) emitStatement(s, indent + 1)
                    line("$pad}")
                } else {
                    line("${pad}performTimes($targetArg, times = $timesCode)")
                }
            }
            body != null -> {
                for (s in body) emitStatement(s, indent)
            }
            else -> line("${pad}perform($targetArg)")
        }
    }

    private fun needsLazyVarying(v: VaryingIr): Boolean =
        v.variable.subscripts.isNotEmpty() || v.variable.refMod != null
            || hasDynamicRef(v.from) || hasDynamicRef(v.by)

    private fun hasDynamicRef(expr: ExprIr): Boolean = when (expr) {
        is ExprIr.Ref -> expr.ref.subscripts.isNotEmpty() || expr.ref.refMod != null
        is ExprIr.Unary -> hasDynamicRef(expr.operand)
        is ExprIr.Binary -> hasDynamicRef(expr.left) || hasDynamicRef(expr.right)
        else -> false
    }

    private fun wrapIfLazy(code: String, lazy: Boolean): String = if (lazy) "{ $code }" else code

    private fun emitVaryingClauses(clauses: List<VaryingIr>, pad: String) {
        line("$pad    clauses = listOf(")
        for (v in clauses) {
            val lazy = needsLazyVarying(v)
            val vRef = wrapIfLazy(renderFieldRef(v.variable), lazy)
            val vFrom = wrapIfLazy(renderExpr(v.from), lazy)
            val vBy = wrapIfLazy(renderExpr(v.by), lazy)
            val vUntil = renderExpr(v.until)
            val clause = "varying($vRef, from = $vFrom, by = $vBy, until = { $vUntil }),"
            line("$pad        $clause")
        }
        line("$pad    ),")
    }

    private fun emitRead(stmt: StatementIr.Read, indent: Int) {
        val pad = "    ".repeat(indent)
        val fileRef = IdentifierMapper.toKotlinIdentifier(stmt.fileName)
        val intoPart = stmt.into?.let { ", into = ${renderFieldRef(it)}" } ?: ""
        if (stmt.atEnd.isEmpty) {
            line("${pad}read($fileRef$intoPart)")
        } else {
            line("${pad}read(")
            line("$pad    $fileRef$intoPart,")
            emitHandlerPair(stmt.atEnd, "atEnd", "notAtEnd", indent + 1)
            line("$pad)")
        }
    }

    private fun renderArithTarget(t: ArithTargetIr): String =
        if (t.rounded) "target(${renderFieldRef(t.ref)}, rounded = true)"
        else "target(${renderFieldRef(t.ref)})"

    private fun emitHandlerPair(
        handlers: HandlerPairIr,
        onName: String,
        notOnName: String,
        indent: Int,
    ) {
        val pad = "    ".repeat(indent)
        if (handlers.on.isNotEmpty()) {
            line("$pad$onName = {")
            for (s in handlers.on) emitStatement(s, indent + 1)
            line("$pad},")
        }
        if (handlers.notOn.isNotEmpty()) {
            line("$pad$notOnName = {")
            for (s in handlers.notOn) emitStatement(s, indent + 1)
            line("$pad},")
        }
    }

    private fun emitCallWithSizeError(
        verb: String,
        baseArgs: List<String>,
        rounded: Boolean,
        sizeError: HandlerPairIr,
        indent: Int,
    ) {
        val pad = "    ".repeat(indent)
        val args = baseArgs.toMutableList()
        if (rounded) args.add("rounded = true")
        if (sizeError.isEmpty) {
            line("$pad$verb(${args.joinToString(", ")})")
        } else {
            line("$pad$verb(")
            for (a in args) line("$pad    $a,")
            emitHandlerPair(sizeError, "onSizeError", "notOnSizeError", indent + 1)
            line("$pad)")
        }
    }

    fun renderFieldRef(ref: FieldRefIr): String {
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

    fun renderFigurative(name: String): String = when (name) {
        "SPACES" -> {
            useImport("kobalt26.runtime.data.SPACES")
            "SPACES"
        }
        "ZEROS" -> {
            useImport("kobalt26.runtime.data.ZEROS")
            "ZEROS"
        }
        "QUOTES" -> {
            useImport("kobalt26.runtime.data.QUOTES")
            "QUOTES"
        }
        "LOW-VALUES" -> {
            useImport("kobalt26.runtime.data.LOW_VALUES")
            "LOW_VALUES"
        }
        "HIGH-VALUES" -> {
            useImport("kobalt26.runtime.data.HIGH_VALUES")
            "HIGH_VALUES"
        }
        else -> error("Unsupported figurative constant '$name'")
    }

    fun renderAllLiteral(text: String): String {
        useImport("kobalt26.runtime.data.allOf")
        return "allOf(\"${escapeKotlinString(text)}\")"
    }

    fun renderExpr(expr: ExprIr): String = when (expr) {
        is ExprIr.Ref -> renderFieldRef(expr.ref)
        is ExprIr.StringLit -> "\"${escapeKotlinString(expr.text)}\""
        is ExprIr.AllLit -> renderAllLiteral(expr.text)
        is ExprIr.NumberLit -> renderNumberLiteral(expr.text)
        is ExprIr.Figurative -> when (expr.name) {
            "TRUE" -> "true"
            "FALSE" -> "false"
            else -> renderFigurative(expr.name)
        }
        is ExprIr.Unary -> when (expr.op) {
            "NOT" -> {
                val inner = renderExpr(expr.operand)
                if (expr.operand is ExprIr.Ref) "!$inner" else "!($inner)"
            }
            "-", "+" -> {
                val opd = expr.operand
                if (opd is ExprIr.NumberLit
                    && !opd.text.startsWith('+')
                    && !opd.text.startsWith('-')
                ) {
                    renderNumberLiteral(expr.op + opd.text)
                } else {
                    "${expr.op}(${renderExpr(opd)})"
                }
            }
            else -> error("Unsupported unary operator '${expr.op}'")
        }
        is ExprIr.Binary -> when (expr.op) {
            "=" -> "${renderReceiver(expr.left)}.isEqualTo(${renderExpr(expr.right)})"
            "<>" -> "!${renderReceiver(expr.left)}.isEqualTo(${renderExpr(expr.right)})"
            "AND" -> "(${renderExpr(expr.left)} && ${renderExpr(expr.right)})"
            "OR" -> "(${renderExpr(expr.left)} || ${renderExpr(expr.right)})"
            else -> "${renderExpr(expr.left)} ${expr.op} ${renderExpr(expr.right)}"
        }
    }

    private fun renderReceiver(expr: ExprIr): String {
        val rendered = renderExpr(expr)
        return if (expr is ExprIr.Binary || expr is ExprIr.Unary) "($rendered)" else rendered
    }
}

internal fun escapeKotlinString(s: String): String =
    s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
