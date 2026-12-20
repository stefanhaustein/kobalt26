package kobalt26.transpiler.ir

class SymbolResolver(private val program: CobolProgramIr) {
    private val pathsByName = mutableMapOf<String, MutableList<List<String>>>()
    private val mutableConditions = mutableSetOf<List<String>>()

    init {
        for (fd in program.fileDescs) {
            indexItem(fd.recordItem, emptyList())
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
        return ref.copy(
            subscript = ref.subscript?.let(::resolveExpr),
            resolvedPath = matching.single(),
        )
    }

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
        is ExprIr.StringLit, is ExprIr.NumberLit, is ExprIr.Figurative -> expr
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
            source = resolveExpr(stmt.source),
            target = stmt.target?.let(::resolveRef),
            toOperand = stmt.toOperand?.let(::resolveExpr),
            giving = stmt.giving?.let(::resolveRef),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
        )
        is StatementIr.Subtract -> stmt.copy(
            source = resolveExpr(stmt.source),
            target = stmt.target?.let(::resolveRef),
            fromOperand = stmt.fromOperand?.let(::resolveExpr),
            giving = stmt.giving?.let(::resolveRef),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
        )
        is StatementIr.Multiply -> stmt.copy(
            source = resolveExpr(stmt.source),
            byOperand = resolveExpr(stmt.byOperand),
            giving = stmt.giving?.let(::resolveRef),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
        )
        is StatementIr.Divide -> stmt.copy(
            first = resolveExpr(stmt.first),
            second = resolveExpr(stmt.second),
            giving = stmt.giving?.let(::resolveRef),
            remainder = stmt.remainder?.let(::resolveRef),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
        )
        is StatementIr.Initialize -> stmt.copy(targets = stmt.targets.map(::resolveRef))
        is StatementIr.Compute -> stmt.copy(
            target = resolveRef(stmt.target),
            expression = resolveExpr(stmt.expression),
            onSizeError = stmt.onSizeError.map(::resolveStatement),
        )
        is StatementIr.SetTrue -> {
            val resolved = resolveRef(stmt.target)
            mutableConditions.add(resolved.resolvedPath)
            stmt.copy(target = resolved)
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
            varying = stmt.varying?.let { v ->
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
            varying = stmt.varying?.let { v ->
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
