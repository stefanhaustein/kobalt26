package kobalt26.transpiler.ir

class SymbolResolver(private val program: CobolProgramIr) {
    private val pathsByName = mutableMapOf<String, MutableList<List<String>>>()
    private val occursPaths = mutableSetOf<List<String>>()
    private val tableDefaultIndex = mutableMapOf<List<String>, String>()
    private val allIndices = mutableListOf<String>()
    private val mutableConditions = mutableSetOf<List<String>>()

    init {
        for (fd in program.fileDescs) {
            for (rec in fd.recordItems) {
                indexItem(rec, emptyList())
            }
        }
        for (item in program.dataItems) {
            indexItem(item, emptyList())
        }
        for (item in program.linkageItems) {
            indexItem(item, emptyList())
        }
    }

    private fun indexItem(item: DataItemIr, ancestors: List<String>) {
        if (item.isFiller) return
        val path = ancestors + item.name
        pathsByName.getOrPut(item.name) { mutableListOf() }.add(path)
        if (item.occurs != null) {
            occursPaths.add(path)
            if (item.indexedBy.isNotEmpty()) {
                tableDefaultIndex[path] = item.indexedBy.first()
                for (idxName in item.indexedBy) {
                    if (idxName !in allIndices) {
                        allIndices.add(idxName)
                    }
                    pathsByName.getOrPut(idxName) { mutableListOf() }.add(listOf(idxName))
                }
            }
        }
        for (child in item.children) {
            // Level-88 conditions live in the same enclosing group as their parent field
            val childAncestors = if (child.isCondition) ancestors else path
            indexItem(child, childAncestors)
        }
    }

    fun resolve(): CobolProgramIr {
        val resolvedSelects = program.fileSelects.map { sel ->
            sel.copy(fileStatus = sel.fileStatus?.let(::resolveRef))
        }
        val resolvedParagraphs = program.paragraphs.map { para ->
            para.copy(statements = para.statements.map(::resolveStatement))
        }
        return program.copy(
            fileSelects = resolvedSelects,
            paragraphs = resolvedParagraphs,
            mutableConditions = mutableConditions.toSet(),
            indices = allIndices.toList(),
        )
    }

    private fun resolveRef(ref: FieldRefIr): FieldRefIr {
        val candidates = pathsByName[ref.name]
            ?: throw IllegalArgumentException("Unresolved COBOL data item '${ref.name}'")
        val matching = if (ref.qualifiers.isEmpty()) {
            candidates
        } else {
            candidates.filter { path -> matchesQualifiers(path, ref.qualifiers) }
        }
        require(matching.size == 1) {
            if (matching.isEmpty()) {
                "Unresolved COBOL data item '${ref.name}' with qualifiers ${ref.qualifiers}"
            } else {
                "Ambiguous COBOL data item '${ref.name}': $matching"
            }
        }
        val resolvedPath = matching.single()
        val occursDepths = if (ref.subscripts.isNotEmpty()) {
            val found = (0 until resolvedPath.size).filter { d ->
                resolvedPath.subList(0, d + 1) in occursPaths
            }
            if (found.isNotEmpty()) found else listOf(resolvedPath.lastIndex)
        } else {
            emptyList()
        }
        return ref.copy(
            subscripts = ref.subscripts.map(::resolveExpr),
            refMod = ref.refMod?.let { rm ->
                rm.copy(start = resolveExpr(rm.start), length = rm.length?.let(::resolveExpr))
            },
            resolvedPath = resolvedPath,
            occursDepths = occursDepths,
        )
    }

    private fun resolveTarget(t: ArithTargetIr): ArithTargetIr = t.copy(ref = resolveRef(t.ref))

    private fun matchesQualifiers(path: List<String>, qualifiers: List<String>): Boolean {
        // COBOL qualifiers go innermost to outermost: A OF B OF C -> path contains C ... B ... A
        var searchIdx = path.size - 2
        for (q in qualifiers) {
            var found = false
            while (searchIdx >= 0) {
                if (path[searchIdx] == q) {
                    found = true
                    searchIdx--
                    break
                }
                searchIdx--
            }
            if (!found) return false
        }
        return true
    }

    private fun resolveExpr(expr: ExprIr): ExprIr = when (expr) {
        is ExprIr.Ref -> ExprIr.Ref(resolveRef(expr.ref))
        is ExprIr.StringLit, is ExprIr.AllLit, is ExprIr.NumberLit, is ExprIr.Figurative -> expr
        is ExprIr.Unary -> expr.copy(operand = resolveExpr(expr.operand))
        is ExprIr.Binary -> expr.copy(
            left = resolveExpr(expr.left),
            right = resolveExpr(expr.right),
        )
    }

    private fun resolveStatement(stmt: StatementIr): StatementIr = when (stmt) {
        is StatementIr.Move -> stmt.copy(
            source = resolveExpr(stmt.source),
            targets = stmt.targets.map(::resolveRef),
        )
        is StatementIr.Add -> stmt.copy(
            sources = stmt.sources.map(::resolveExpr),
            toTargets = stmt.toTargets.map(::resolveTarget),
            toOperand = stmt.toOperand?.let(::resolveExpr),
            giving = stmt.giving.map(::resolveTarget),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
            notOnSizeError = stmt.notOnSizeError.map(::resolveStatement),
        )
        is StatementIr.Subtract -> stmt.copy(
            sources = stmt.sources.map(::resolveExpr),
            fromTargets = stmt.fromTargets.map(::resolveTarget),
            fromOperand = stmt.fromOperand?.let(::resolveExpr),
            giving = stmt.giving.map(::resolveTarget),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
            notOnSizeError = stmt.notOnSizeError.map(::resolveStatement),
        )
        is StatementIr.Multiply -> stmt.copy(
            source = resolveExpr(stmt.source),
            byTargets = stmt.byTargets.map(::resolveTarget),
            byOperand = stmt.byOperand?.let(::resolveExpr),
            giving = stmt.giving.map(::resolveTarget),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
            notOnSizeError = stmt.notOnSizeError.map(::resolveStatement),
        )
        is StatementIr.Divide -> stmt.copy(
            first = resolveExpr(stmt.first),
            secondTargets = stmt.secondTargets.map(::resolveTarget),
            secondOperand = stmt.secondOperand?.let(::resolveExpr),
            giving = stmt.giving.map(::resolveTarget),
            remainder = stmt.remainder?.let(::resolveRef),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
            notOnSizeError = stmt.notOnSizeError.map(::resolveStatement),
        )
        is StatementIr.Initialize -> stmt.copy(targets = stmt.targets.map(::resolveRef))
        is StatementIr.Compute -> stmt.copy(
            targets = stmt.targets.map(::resolveTarget),
            expression = resolveExpr(stmt.expression),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
            notOnSizeError = stmt.notOnSizeError.map(::resolveStatement),
        )
        is StatementIr.SetTrue -> {
            val resolved = stmt.targets.map(::resolveRef)
            for (r in resolved) mutableConditions.add(r.resolvedPath)
            stmt.copy(targets = resolved)
        }
        is StatementIr.SetIndex -> stmt.copy(
            indices = stmt.indices.map(::resolveRef),
            value = resolveExpr(stmt.value),
        )
        is StatementIr.StringStmt -> stmt.copy(
            parts = stmt.parts.map { p ->
                p.copy(
                    value = resolveExpr(p.value),
                    delimitedBy = p.delimitedBy?.let(::resolveExpr),
                )
            },
            into = resolveRef(stmt.into),
            pointer = stmt.pointer?.let(::resolveRef),
            onOverflow = stmt.onOverflow.map(::resolveStatement),
            notOnOverflow = stmt.notOnOverflow.map(::resolveStatement),
        )
        is StatementIr.UnstringStmt -> stmt.copy(
            source = resolveExpr(stmt.source),
            delimiters = stmt.delimiters.map { d -> d.copy(value = resolveExpr(d.value)) },
            into = stmt.into.map(::resolveRef),
            pointer = stmt.pointer?.let(::resolveRef),
            tallying = stmt.tallying?.let(::resolveRef),
            onOverflow = stmt.onOverflow.map(::resolveStatement),
            notOnOverflow = stmt.notOnOverflow.map(::resolveStatement),
        )
        is StatementIr.InspectStmt -> stmt.copy(
            target = resolveRef(stmt.target),
            tallying = stmt.tallying.map { t ->
                t.copy(
                    counter = resolveRef(t.counter),
                    pattern = t.pattern?.let(::resolveExpr),
                    before = t.before?.let(::resolveExpr),
                    after = t.after?.let(::resolveExpr),
                )
            },
            replacing = stmt.replacing.map { r ->
                r.copy(
                    pattern = r.pattern?.let(::resolveExpr),
                    by = resolveExpr(r.by),
                    before = r.before?.let(::resolveExpr),
                    after = r.after?.let(::resolveExpr),
                )
            },
            converting = stmt.converting?.let { c ->
                c.copy(
                    from = resolveExpr(c.from),
                    to = resolveExpr(c.to),
                    before = c.before?.let(::resolveExpr),
                    after = c.after?.let(::resolveExpr),
                )
            },
        )
        is StatementIr.Search -> {
            val resolvedTable = resolveRef(stmt.table)
            val resolvedIndex = if (stmt.index != null) {
                resolveRef(stmt.index)
            } else {
                val defaultIdxName = tableDefaultIndex[resolvedTable.resolvedPath]
                    ?: throw IllegalArgumentException(
                        "SEARCH table '${stmt.table.name}' has no INDEXED BY index"
                    )
                FieldRefIr(name = defaultIdxName, resolvedPath = listOf(defaultIdxName))
            }
            stmt.copy(
                table = resolvedTable,
                index = resolvedIndex,
                atEnd = stmt.atEnd.map(::resolveStatement),
                whenBranches = stmt.whenBranches.map { b ->
                    b.copy(match = resolveExpr(b.match), body = b.body.map(::resolveStatement))
                },
            )
        }
        is StatementIr.If -> stmt.copy(
            condition = resolveExpr(stmt.condition),
            thenBranch = stmt.thenBranch.map(::resolveStatement),
            elseBranch = stmt.elseBranch.map(::resolveStatement),
        )
        is StatementIr.Evaluate -> stmt.copy(
            subject = resolveExpr(stmt.subject),
            branches = stmt.branches.map { branch ->
                branch.copy(
                    match = resolveExpr(branch.match),
                    body = branch.body.map(::resolveStatement),
                )
            },
            otherBranch = stmt.otherBranch.map(::resolveStatement),
        )
        is StatementIr.Perform -> stmt.copy(
            times = stmt.times?.let(::resolveExpr),
            varying = stmt.varying.map { v ->
                v.copy(
                    variable = resolveRef(v.variable),
                    from = resolveExpr(v.from),
                    by = resolveExpr(v.by),
                    until = resolveExpr(v.until),
                )
            },
            until = stmt.until?.let(::resolveExpr),
        )
        is StatementIr.InlinePerform -> stmt.copy(
            times = stmt.times?.let(::resolveExpr),
            varying = stmt.varying.map { v ->
                v.copy(
                    variable = resolveRef(v.variable),
                    from = resolveExpr(v.from),
                    by = resolveExpr(v.by),
                    until = resolveExpr(v.until),
                )
            },
            until = stmt.until?.let(::resolveExpr),
            body = stmt.body.map(::resolveStatement),
        )
        is StatementIr.Open, is StatementIr.Close -> stmt
        is StatementIr.Read -> stmt.copy(
            into = stmt.into?.let(::resolveRef),
            atEnd = stmt.atEnd.map(::resolveStatement),
            notAtEnd = stmt.notAtEnd.map(::resolveStatement),
        )
        is StatementIr.Write -> stmt.copy(
            record = resolveRef(stmt.record),
            from = stmt.from?.let(::resolveExpr),
        )
        is StatementIr.Call -> stmt.copy(usingArgs = stmt.usingArgs.map(::resolveRef))
        is StatementIr.GoTo, StatementIr.Exit, StatementIr.GoBack, StatementIr.StopRun -> stmt
        is StatementIr.Display -> stmt.copy(items = stmt.items.map(::resolveExpr))
    }
}
