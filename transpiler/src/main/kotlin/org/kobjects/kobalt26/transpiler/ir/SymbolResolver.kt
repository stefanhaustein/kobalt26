package org.kobjects.kobalt26.transpiler.ir

import org.kobjects.kobalt26.runtime.data.PicCategory
import org.kobjects.kobalt26.runtime.data.PicSpec

class SymbolResolver(private val program: CobolProgramIr) {
    private data class SymbolEntry(
        val qualifierPath: List<String>,
        val emitPath: List<String>,
    )

    private val entriesByName = mutableMapOf<String, MutableList<SymbolEntry>>()
    private val itemsByPath = mutableMapOf<List<String>, DataItemIr>()
    private val conditionsByEmitPath = mutableMapOf<List<String>, Pair<List<String>, DataItemIr>>()
    private val occursPaths = mutableSetOf<List<String>>()
    private val tableIndices = mutableMapOf<List<String>, List<String>>()
    private val allIndices = mutableListOf<String>()
    private val mutableConditions = mutableSetOf<List<String>>()
    private val switchSystemNameByAlias: Map<String, String>

    private val disambiguatedFileDescs: List<FileDescIr>
    private val disambiguatedDataItems: List<DataItemIr>
    private val disambiguatedLinkageItems: List<DataItemIr>

    init {
        val topUsed = mutableSetOf<String>()
        for (sel in program.fileSelects) topUsed.add(sel.fileName)
        for (uc in program.userClasses) topUsed.add(uc.name)
        val switchAliases = mutableMapOf<String, String>()
        for (sw in program.switches) {
            switchAliases[sw.systemName] = sw.systemName
            sw.mnemonicName?.let { switchAliases[it] = sw.systemName }
            sw.onStatusName?.let { name ->
                topUsed.add(name)
                val path = listOf(name)
                entriesByName.getOrPut(name) { mutableListOf() }.add(SymbolEntry(path, path))
            }
            sw.offStatusName?.let { name ->
                topUsed.add(name)
                val path = listOf(name)
                entriesByName.getOrPut(name) { mutableListOf() }.add(SymbolEntry(path, path))
            }
        }
        switchSystemNameByAlias = switchAliases
        collectTopLevelReserved(program.fileDescs.flatMap { it.recordItems }, topUsed)
        collectTopLevelReserved(program.dataItems, topUsed)
        collectTopLevelReserved(program.linkageItems, topUsed)

        val rawFileDescs = program.fileDescs.map { fd ->
            fd.copy(recordItems = disambiguateScope(fd.recordItems, topUsed))
        }
        val rawDataItems = disambiguateScope(program.dataItems, topUsed)
        val rawLinkageItems = disambiguateScope(program.linkageItems, topUsed)

        for (fd in rawFileDescs) {
            for (rec in fd.recordItems) {
                indexItem(rec, emptyList())
            }
        }
        for (item in rawDataItems) {
            indexItem(item, emptyList())
        }
        for (item in rawLinkageItems) {
            indexItem(item, emptyList())
        }

        disambiguatedFileDescs = rawFileDescs.map { fd ->
            fd.copy(recordItems = fd.recordItems.map(::resolveDataItemRefs))
        }
        disambiguatedDataItems = rawDataItems.map(::resolveDataItemRefs)
        disambiguatedLinkageItems = rawLinkageItems.map(::resolveDataItemRefs)
    }

    private fun resolveDataItemRefs(record: DataItemIr): DataItemIr {
        fun walk(item: DataItemIr, ancestors: List<String>, recordName: String): DataItemIr {
            val path = ancestors + item.name
            val resolvedDep = item.occursDependingOn?.let(::resolveRef)
            val resolvedRenamesTarget = if (item.isRenames) {
                resolveRenamesOperand(
                    requireNotNull(item.renamesTarget) {
                        "Level-66 '${item.name}' is missing RENAMES target"
                    },
                    recordName,
                )
            } else {
                item.renamesTarget
            }
            val resolvedRenamesThru = if (item.isRenames) {
                item.renamesThru?.let { resolveRenamesOperand(it, recordName) }
            } else {
                item.renamesThru
            }
            val resolvedChildren = if (item.children.isEmpty()) {
                item.children
            } else {
                item.children.map { child ->
                    if (child.isCondition) child else walk(child, path, recordName)
                }
            }
            val updated = if (resolvedDep == item.occursDependingOn
                && resolvedRenamesTarget == item.renamesTarget
                && resolvedRenamesThru == item.renamesThru
                && resolvedChildren == item.children
            ) {
                item
            } else {
                item.copy(
                    occursDependingOn = resolvedDep,
                    renamesTarget = resolvedRenamesTarget,
                    renamesThru = resolvedRenamesThru,
                    children = resolvedChildren,
                )
            }
            if (updated !== item && item.name != "FILLER") {
                itemsByPath[path] = updated
            }
            return updated
        }
        return walk(record, emptyList(), record.name)
    }

    private fun resolveRenamesOperand(ref: FieldRefIr, recordName: String): FieldRefIr {
        val candidates = entriesByName[ref.name]
            ?: throw IllegalArgumentException("Unresolved COBOL data item '${ref.name}'")
        val inRecord = candidates.filter { entry ->
            entry.qualifierPath.firstOrNull() == recordName
                && entry.qualifierPath.size > 1
                && (ref.qualifiers.isEmpty()
                    || matchesQualifiers(entry.qualifierPath, ref.qualifiers))
        }
        require(inRecord.size == 1) {
            if (inRecord.isEmpty()) {
                "Unresolved RENAMES target '${ref.name}' in record '$recordName'"
            } else {
                "Ambiguous RENAMES target '${ref.name}' in record '$recordName': " +
                    "${inRecord.map { it.qualifierPath }}"
            }
        }
        return ref.copy(resolvedPath = inRecord.single().emitPath)
    }

    private fun disambiguateScope(
        items: List<DataItemIr>,
        scopeUsed: MutableSet<String>,
    ): List<DataItemIr> = Companion.disambiguateScope(items, scopeUsed)

    private fun indexItem(item: DataItemIr, ancestors: List<String>) {
        if (item.name == "FILLER") return
        val path = ancestors + item.name
        itemsByPath[path] = item
        if (!item.isAnonymous) {
            entriesByName.getOrPut(item.name) { mutableListOf() }.add(SymbolEntry(path, path))
        }
        if (item.occurs != null) {
            occursPaths.add(path)
            if (item.indexedBy.isNotEmpty()) {
                tableIndices[path] = item.indexedBy
                for (idxName in item.indexedBy) {
                    if (idxName !in allIndices) {
                        allIndices.add(idxName)
                    }
                    val idxPath = listOf(idxName)
                    entriesByName.getOrPut(idxName) { mutableListOf() }
                        .add(SymbolEntry(idxPath, idxPath))
                }
            }
        }
        for (child in item.children) {
            if (child.isCondition) {
                // Qualifiers include parent field; emitted property lives in enclosing scope
                val emitPath = ancestors + child.kotlinName
                val entry = SymbolEntry(
                    qualifierPath = path + child.name,
                    emitPath = emitPath,
                )
                entriesByName.getOrPut(child.name) { mutableListOf() }.add(entry)
                conditionsByEmitPath[emitPath] = path to child
                if (item.occurs != null) {
                    occursPaths.add(emitPath)
                }
            } else {
                indexItem(child, path)
            }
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
            fileDescs = disambiguatedFileDescs,
            dataItems = disambiguatedDataItems,
            linkageItems = disambiguatedLinkageItems,
            paragraphs = resolvedParagraphs,
            mutableConditions = mutableConditions.toSet(),
            indices = allIndices.toList(),
        )
    }

    private fun resolveRef(ref: FieldRefIr): FieldRefIr {
        val candidates = entriesByName[ref.name]
            ?: throw IllegalArgumentException("Unresolved COBOL data item '${ref.name}'")
        val matching = if (ref.qualifiers.isEmpty()) {
            candidates
        } else {
            candidates.filter { entry -> matchesQualifiers(entry.qualifierPath, ref.qualifiers) }
        }
        require(matching.size == 1) {
            if (matching.isEmpty()) {
                "Unresolved COBOL data item '${ref.name}' with qualifiers ${ref.qualifiers}"
            } else {
                "Ambiguous COBOL data item '${ref.name}': ${matching.map { it.qualifierPath }}"
            }
        }
        val resolvedPath = matching.single().emitPath
        val occursDepths = if (ref.subscripts.isNotEmpty()) {
            resolvedPath.indices.filter { d ->
                resolvedPath.subList(0, d + 1) in occursPaths
            }.ifEmpty { listOf(resolvedPath.lastIndex) }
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

    private fun resolvePerformControl(ctrl: PerformControlIr): PerformControlIr = ctrl.copy(
        times = ctrl.times?.let(::resolveExpr),
        varying = ctrl.varying.map { v ->
            v.copy(
                variable = resolveRef(v.variable),
                from = resolveExpr(v.from),
                by = resolveExpr(v.by),
                until = resolveExpr(v.until),
            )
        },
        until = ctrl.until?.let(::resolveExpr),
    )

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

    private fun categoryOf(item: DataItemIr): PicCategory? =
        item.pic?.let {
            PicSpec.parse(
                it,
                blankWhenZero = item.blankWhenZero,
                currencySymbol = program.currencySymbol,
                decimalPointIsComma = program.decimalPointIsComma,
            ).category
        }

    private fun effectiveItem(item: DataItemIr): DataItemIr =
        if (item.isRenames && item.renamesThru == null) {
            item.renamesTarget?.let { itemsByPath[it.resolvedPath] } ?: item
        } else {
            item
        }

    private fun isNonNumericRef(expr: ExprIr): Boolean {
        val ref = (expr as? ExprIr.Ref)?.ref ?: return false
        if (ref.refMod != null) return true
        val raw = itemsByPath[ref.resolvedPath] ?: return false
        if (raw.isRenames && raw.renamesThru != null) return true
        val item = effectiveItem(raw)
        return item.isGroup || categoryOf(item) != PicCategory.NUMERIC
    }

    private fun integerLitAsString(expr: ExprIr): ExprIr {
        val raw = (expr as? LiteralIr.NumberLit)?.text ?: return expr
        val unsigned = if (raw.startsWith("+") || raw.startsWith("-")) raw.substring(1) else raw
        return if (unsigned.isNotEmpty() && unsigned.all(Char::isDigit)) {
            LiteralIr.StringLit(unsigned)
        } else {
            expr
        }
    }

    private fun resolveExpr(expr: ExprIr): ExprIr = when (expr) {
        is ExprIr.Ref -> ExprIr.Ref(resolveRef(expr.ref))
        is ExprIr.BoolLit, is LiteralIr -> expr
        is ExprIr.Unary -> expr.copy(operand = resolveExpr(expr.operand))
        is ExprIr.ClassTest -> expr.copy(target = resolveExpr(expr.target))
        is ExprIr.UserClassTest -> expr.copy(target = resolveExpr(expr.target))
        is ExprIr.Binary -> {
            val left = resolveExpr(expr.left)
            val right = resolveExpr(expr.right)
            if (expr.op.isComparison) {
                val adjLeft = if (isNonNumericRef(right)) integerLitAsString(left) else left
                val adjRight = if (isNonNumericRef(left)) integerLitAsString(right) else right
                expr.copy(left = adjLeft, right = adjRight)
            } else {
                expr.copy(left = left, right = right)
            }
        }
    }

    private fun resolveStatement(stmt: StatementIr): StatementIr = when (stmt) {
        is StatementIr.Move -> {
            val resolvedSrc = resolveExpr(stmt.source)
            val resolvedTargets = stmt.targets.map(::resolveRef)
            val preserveRaw = (resolvedSrc as? LiteralIr.NumberLit)?.text?.let { raw ->
                raw.isNotEmpty() && raw.all(Char::isDigit)
            } == true
            val rawTargets = if (preserveRaw) {
                resolvedTargets.mapIndexedNotNull { idx, tgt ->
                    val raw = itemsByPath[tgt.resolvedPath]
                    val isAlphaOrGroup = when {
                        raw == null -> false
                        raw.isRenames && raw.renamesThru != null -> true
                        else -> {
                            val item = effectiveItem(raw)
                            val cat = categoryOf(item)
                            item.isGroup
                                || cat == PicCategory.ALPHANUMERIC
                                || cat == PicCategory.ALPHANUMERIC_EDITED
                        }
                    }
                    if (isAlphaOrGroup) idx else null
                }.toSet()
            } else {
                emptySet()
            }
            stmt.copy(
                source = resolvedSrc,
                targets = resolvedTargets,
                rawLiteralTargets = rawTargets,
            )
        }
        is StatementIr.MoveCorresponding -> {
            val resolvedSrc = resolveRef(stmt.source)
            val resolvedTargets = stmt.targets.map(::resolveRef)
            val pairs = resolvedTargets.flatMap { tgt ->
                findCorrespondingPairs(resolvedSrc, tgt, numericOnly = false)
            }
            stmt.copy(source = resolvedSrc, targets = resolvedTargets, pairs = pairs)
        }
        is StatementIr.Arithmetic -> stmt.copy(
            sources = stmt.sources.map(::resolveExpr),
            inPlaceTargets = stmt.inPlaceTargets.map(::resolveTarget),
            givingOperand = stmt.givingOperand?.let(::resolveExpr),
            givingTargets = stmt.givingTargets.map(::resolveTarget),
            remainder = stmt.remainder?.let(::resolveRef),
            sizeError = stmt.sizeError.map(::resolveStatement),
        )
        is StatementIr.ArithCorresponding -> {
            val resolvedSrc = resolveRef(stmt.source)
            val resolvedTarget = resolveRef(stmt.target)
            stmt.copy(
                source = resolvedSrc,
                target = resolvedTarget,
                sizeError = stmt.sizeError.map(::resolveStatement),
                pairs = findCorrespondingPairs(resolvedSrc, resolvedTarget, numericOnly = true),
            )
        }
        is StatementIr.Initialize -> stmt.copy(
            targets = stmt.targets.map(::resolveRef),
            replacing = stmt.replacing.map { (cat, expr) -> cat to resolveExpr(expr) },
        )
        is StatementIr.Compute -> stmt.copy(
            targets = stmt.targets.map(::resolveTarget),
            expression = resolveExpr(stmt.expression),
            sizeError = stmt.sizeError.map(::resolveStatement),
        )
        is StatementIr.SetTrue -> {
            val resolved = stmt.targets.map(::resolveRef)
            for (r in resolved) mutableConditions.add(r.resolvedPath)
            stmt.copy(targets = resolved)
        }
        is StatementIr.SetSwitch -> stmt.copy(
            updates = stmt.updates.map { (name, isOn) ->
                val sysName = switchSystemNameByAlias[name]
                    ?: throw IllegalArgumentException("Unresolved COBOL switch '$name'")
                sysName to isOn
            },
        )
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
            overflow = stmt.overflow.map(::resolveStatement),
        )
        is StatementIr.UnstringStmt -> stmt.copy(
            source = resolveExpr(stmt.source),
            delimiters = stmt.delimiters.map { d -> d.copy(value = resolveExpr(d.value)) },
            into = stmt.into.map { t ->
                t.copy(
                    field = resolveRef(t.field),
                    delimiter = t.delimiter?.let(::resolveRef),
                    count = t.count?.let(::resolveRef),
                )
            },
            pointer = stmt.pointer?.let(::resolveRef),
            tallying = stmt.tallying?.let(::resolveRef),
            overflow = stmt.overflow.map(::resolveStatement),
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
            val (resolvedTable, ownIndices) = resolveSearchTable(stmt.table)
            val defaultIdxName = ownIndices.firstOrNull()
                ?: throw IllegalArgumentException(
                    "SEARCH table '${stmt.table.name}' has no INDEXED BY index"
                )
            val rawVarying = stmt.varying?.let(::resolveRef)
            val isOwnIndex = rawVarying != null
                && rawVarying.resolvedPath.size == 1
                && rawVarying.resolvedPath.single() in ownIndices
            val resolvedIndex = if (isOwnIndex) {
                rawVarying
            } else {
                FieldRefIr(name = defaultIdxName, resolvedPath = listOf(defaultIdxName))
            }
            val secondaryVarying = if (isOwnIndex) null else rawVarying
            stmt.copy(
                table = resolvedTable,
                index = resolvedIndex,
                varying = secondaryVarying,
                atEnd = stmt.atEnd.map(::resolveStatement),
                whenBranches = stmt.whenBranches.map { b ->
                    b.copy(match = resolveExpr(b.match), body = b.body.map(::resolveStatement))
                },
            )
        }
        is StatementIr.SearchAll -> {
            val (resolvedTable, ownIndices) = resolveSearchTable(stmt.table)
            val defaultIdxName = ownIndices.firstOrNull()
                ?: throw IllegalArgumentException(
                    "SEARCH ALL table '${stmt.table.name}' has no INDEXED BY index"
                )
            val resolvedIndex = FieldRefIr(
                name = defaultIdxName,
                resolvedPath = listOf(defaultIdxName),
            )
            val resolvedCond = resolveExpr(stmt.condition)
            val keyChecks = resolveSearchAllKeyChecks(resolvedTable.resolvedPath, resolvedCond)
            stmt.copy(
                table = resolvedTable,
                index = resolvedIndex,
                atEnd = stmt.atEnd.map(::resolveStatement),
                condition = resolvedCond,
                keyChecks = keyChecks,
                body = stmt.body.map(::resolveStatement),
            )
        }
        is StatementIr.If -> stmt.copy(
            condition = resolveExpr(stmt.condition),
            thenBranch = stmt.thenBranch.map(::resolveStatement),
            elseBranch = stmt.elseBranch.map(::resolveStatement),
        )
        is StatementIr.Evaluate -> {
            val resolvedSubjects = stmt.subjects.map { s -> s.copy(expr = resolveExpr(s.expr)) }
            stmt.copy(
                subjects = resolvedSubjects,
                branches = stmt.branches.map { branch ->
                    branch.copy(
                        clauses = branch.clauses.map { clause ->
                            clause.mapIndexed { idx, obj ->
                                val subj = resolvedSubjects.getOrNull(idx)?.expr
                                val nonNum = subj != null && isNonNumericRef(subj)
                                when (obj) {
                                    EvalObjectIr.AnyMatch -> obj
                                    is EvalObjectIr.ValueMatch -> {
                                        val v = resolveExpr(obj.value)
                                        val t = obj.thru?.let(::resolveExpr)
                                        obj.copy(
                                            value = if (nonNum) integerLitAsString(v) else v,
                                            thru = if (nonNum && t != null) {
                                                integerLitAsString(t)
                                            } else {
                                                t
                                            },
                                        )
                                    }
                                }
                            }
                        },
                        body = branch.body.map(::resolveStatement),
                    )
                },
                otherBranch = stmt.otherBranch.map(::resolveStatement),
            )
        }
        is StatementIr.Perform -> stmt.copy(control = resolvePerformControl(stmt.control))
        is StatementIr.InlinePerform -> stmt.copy(
            control = resolvePerformControl(stmt.control),
            body = stmt.body.map(::resolveStatement),
        )
        is StatementIr.Open, is StatementIr.Close -> stmt
        is StatementIr.Read -> stmt.copy(
            into = stmt.into?.let(::resolveRef),
            atEnd = stmt.atEnd.map(::resolveStatement),
        )
        is StatementIr.Write -> stmt.copy(
            record = resolveRef(stmt.record),
            from = stmt.from?.let(::resolveExpr),
        )
        is StatementIr.Call -> stmt.copy(usingArgs = stmt.usingArgs.map(::resolveRef))
        is StatementIr.GoToDepending -> stmt.copy(selector = resolveRef(stmt.selector))
        is StatementIr.SentenceBlock -> stmt.copy(
            statements = stmt.statements.map(::resolveStatement),
        )
        is StatementIr.GoTo,
        StatementIr.NextSentence,
        StatementIr.Continue,
        StatementIr.Exit,
        StatementIr.GoBack,
        StatementIr.StopRun,
        -> stmt
        is StatementIr.Accept -> stmt.copy(target = resolveRef(stmt.target))
        is StatementIr.Display -> stmt.copy(items = stmt.items.map(::resolveExpr))
    }

    private fun resolveSearchTable(tableRef: FieldRefIr): Pair<FieldRefIr, List<String>> {
        val baseTable = resolveRef(tableRef)
        val outerOccursDepths = (0 until baseTable.resolvedPath.lastIndex).filter { d ->
            baseTable.resolvedPath.subList(0, d + 1) in occursPaths
        }
        val resolvedTable = if (baseTable.subscripts.isEmpty() && outerOccursDepths.isNotEmpty()) {
            val outerSubs = outerOccursDepths.map { d ->
                val outerPath = baseTable.resolvedPath.subList(0, d + 1)
                val outerIdx = tableIndices[outerPath]?.firstOrNull()
                if (outerIdx != null) {
                    ExprIr.Ref(FieldRefIr(name = outerIdx, resolvedPath = listOf(outerIdx)))
                } else {
                    LiteralIr.NumberLit("1")
                }
            }
            baseTable.copy(subscripts = outerSubs, occursDepths = outerOccursDepths)
        } else {
            baseTable
        }
        val ownIndices = tableIndices[resolvedTable.resolvedPath].orEmpty()
        return resolvedTable to ownIndices
    }

    private fun resolveSearchAllKeyChecks(
        tablePath: List<String>,
        condition: ExprIr,
    ): List<SearchAllKeyCheckIr> {
        val tableItem = itemsByPath[tablePath]
            ?: throw IllegalArgumentException("Unresolved SEARCH ALL table '$tablePath'")
        require(tableItem.occursKeys.isNotEmpty()) {
            "SEARCH ALL table '${tableItem.name}' has no ASCENDING/DESCENDING KEY"
        }
        val keyMetaByPath = mutableMapOf<List<String>, Pair<Int, Boolean>>()
        tableItem.occursKeys.forEachIndexed { orderIdx, key ->
            val matches = entriesByName[key.name].orEmpty().filter { entry ->
                entry.emitPath == tablePath || (
                    entry.emitPath.size > tablePath.size
                        && entry.emitPath.subList(0, tablePath.size) == tablePath
                )
            }
            require(matches.size == 1) {
                "Unable to resolve OCCURS key '${key.name}' on table '${tableItem.name}'"
            }
            keyMetaByPath[matches.single().emitPath] = orderIdx to key.ascending
        }

        fun flattenAnd(expr: ExprIr): List<ExprIr> = when {
            expr is ExprIr.Binary && expr.op == BinaryOpIr.AND ->
                flattenAnd(expr.left) + flattenAnd(expr.right)
            else -> listOf(expr)
        }

        val orderedChecks = flattenAnd(condition).map { term ->
            when {
                term is ExprIr.Binary && term.op == BinaryOpIr.EQ -> {
                    val leftRef = (term.left as? ExprIr.Ref)?.ref
                    val rightRef = (term.right as? ExprIr.Ref)?.ref
                    val leftMeta = leftRef?.let { keyMetaByPath[it.resolvedPath] }
                    val rightMeta = rightRef?.let { keyMetaByPath[it.resolvedPath] }
                    when {
                        leftMeta != null -> leftMeta.first to SearchAllKeyCheckIr(
                            key = leftRef,
                            value = term.right,
                            ascending = leftMeta.second,
                        )
                        rightMeta != null -> rightMeta.first to SearchAllKeyCheckIr(
                            key = rightRef,
                            value = term.left,
                            ascending = rightMeta.second,
                        )
                        else -> throw IllegalArgumentException(
                            "SEARCH ALL WHEN comparison must reference a declared KEY " +
                                "of '${tableItem.name}'"
                        )
                    }
                }
                term is ExprIr.Ref -> {
                    val (parentPath, condItem) = conditionsByEmitPath[term.ref.resolvedPath]
                        ?: throw IllegalArgumentException(
                            "SEARCH ALL WHEN term '${term.ref.name}' is not a key condition"
                        )
                    val meta = keyMetaByPath[parentPath]
                        ?: throw IllegalArgumentException(
                            "Condition '${term.ref.name}' is not on a KEY of '${tableItem.name}'"
                        )
                    val entries = (condItem.value as? ValueSpecIr.ConditionValues)?.entries
                    val single = entries?.singleOrNull() as? ConditionEntryIr.Single
                        ?: throw IllegalArgumentException(
                            "SEARCH ALL condition '${term.ref.name}' must have a single VALUE"
                        )
                    val occursDepths = if (term.ref.subscripts.isNotEmpty()) {
                        parentPath.indices.filter { d ->
                            parentPath.subList(0, d + 1) in occursPaths
                        }.ifEmpty { listOf(parentPath.lastIndex) }
                    } else {
                        emptyList()
                    }
                    val keyRef = FieldRefIr(
                        name = parentPath.last(),
                        subscripts = term.ref.subscripts,
                        resolvedPath = parentPath,
                        occursDepths = occursDepths,
                    )
                    val valueExpr = if (isNonNumericRef(ExprIr.Ref(keyRef))) {
                        integerLitAsString(single.value)
                    } else {
                        single.value
                    }
                    meta.first to SearchAllKeyCheckIr(
                        key = keyRef,
                        value = valueExpr,
                        ascending = meta.second,
                    )
                }
                else -> throw IllegalArgumentException(
                    "Unsupported SEARCH ALL WHEN predicate on '${tableItem.name}': $term"
                )
            }
        }
        return orderedChecks.sortedBy { it.first }.map { it.second }
    }

    private fun findCorrespondingPairs(
        srcRef: FieldRefIr,
        dstRef: FieldRefIr,
        numericOnly: Boolean,
    ): List<CorrPairIr> {
        val srcGroup = itemsByPath[srcRef.resolvedPath]
            ?: throw IllegalArgumentException("Unresolved group '${srcRef.name}'")
        val dstGroup = itemsByPath[dstRef.resolvedPath]
            ?: throw IllegalArgumentException("Unresolved group '${dstRef.name}'")
        val pairs = mutableListOf<CorrPairIr>()

        fun isEligible(item: DataItemIr): Boolean =
            !item.isFiller && !item.isCondition && !item.isIndex && !item.isRenames
                && item.redefines == null && item.occurs == null

        fun isNumericElementary(item: DataItemIr): Boolean =
            categoryOf(item) == PicCategory.NUMERIC

        fun childRef(parent: FieldRefIr, relPath: List<String>): FieldRefIr = FieldRefIr(
            name = relPath.last(),
            subscripts = parent.subscripts,
            resolvedPath = parent.resolvedPath + relPath,
            occursDepths = parent.occursDepths,
        )

        fun walk(srcNode: DataItemIr, dstNode: DataItemIr, relPath: List<String>) {
            val dstByName = dstNode.children
                .filter(::isEligible)
                .associateBy { it.name }
            for (srcChild in srcNode.children) {
                if (!isEligible(srcChild)) continue
                val dstChild = dstByName[srcChild.name] ?: continue
                val childPath = relPath + srcChild.name
                when {
                    srcChild.isGroup && dstChild.isGroup -> walk(srcChild, dstChild, childPath)
                    numericOnly -> {
                        if (!srcChild.isGroup && !dstChild.isGroup
                            && isNumericElementary(srcChild) && isNumericElementary(dstChild)
                        ) {
                            pairs.add(
                                CorrPairIr(
                                    source = childRef(srcRef, childPath),
                                    target = childRef(dstRef, childPath),
                                )
                            )
                        }
                    }
                    else -> {
                        pairs.add(
                            CorrPairIr(
                                source = childRef(srcRef, childPath),
                                target = childRef(dstRef, childPath),
                            )
                        )
                    }
                }
            }
        }

        walk(srcGroup, dstGroup, emptyList())
        return pairs
    }

    companion object {
        internal fun disambiguateItems(items: List<DataItemIr>): List<DataItemIr> =
            SymbolResolver(
                CobolProgramIr(programId = "", dataItems = items, paragraphs = emptyList())
            ).resolve().dataItems

        private fun collectTopLevelReserved(items: List<DataItemIr>, used: MutableSet<String>) {
            fun walkIndices(item: DataItemIr) {
                used.addAll(item.indexedBy)
                for (c in item.children) walkIndices(c)
            }
            for (item in items) {
                if (!item.isFiller && !item.isCondition) used.add(item.name)
                walkIndices(item)
            }
        }

        private fun disambiguateScope(
            items: List<DataItemIr>,
            scopeUsed: MutableSet<String>,
        ): List<DataItemIr> {
            var fillerCounter = 1
            return items.map { rawItem ->
                val needsSynthetic = rawItem.name == "FILLER" && (
                    rawItem.isGroup || rawItem.occurs != null
                        || rawItem.redefines != null || rawItem.children.isNotEmpty()
                )
                val item = if (needsSynthetic) {
                    while (!scopeUsed.add("FILLER-$fillerCounter")) fillerCounter++
                    rawItem.copy(name = "FILLER-${fillerCounter++}", isAnonymous = true)
                } else {
                    rawItem
                }
                if (item.children.isEmpty()) return@map item
                val childScopeUsed = if (item.isGroup) {
                    item.children
                        .filter { !it.isFiller && !it.isCondition }
                        .mapTo(mutableSetOf()) { it.name }
                } else {
                    null
                }
                val nonCondChildren = item.children.filter { !it.isCondition }
                val disambiguatedNonCond = if (childScopeUsed != null) {
                    disambiguateScope(nonCondChildren, childScopeUsed).iterator()
                } else {
                    nonCondChildren.iterator()
                }
                val updatedChildren = item.children.map { child ->
                    if (child.isCondition) {
                        if (scopeUsed.add(child.name)) {
                            child
                        } else {
                            var n = 2
                            while (!scopeUsed.add("${child.name}-$n")) n++
                            child.copy(emitName = "${child.name}-$n")
                        }
                    } else {
                        disambiguatedNonCond.next()
                    }
                }
                item.copy(children = updatedChildren)
            }
        }
    }
}
