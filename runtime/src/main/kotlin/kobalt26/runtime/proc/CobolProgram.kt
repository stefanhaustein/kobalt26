package kobalt26.runtime.proc

import kobalt26.runtime.data.CobolConditionDelegate
import kobalt26.runtime.data.AllLiteral
import kobalt26.runtime.data.CobolField
import kobalt26.runtime.data.CobolGroup
import kobalt26.runtime.data.CobolIndex
import kobalt26.runtime.data.CobolItem
import kobalt26.runtime.data.CobolTable
import kobalt26.runtime.data.CobolTableCondition
import kobalt26.runtime.data.CobolVaryingTarget
import kobalt26.runtime.data.FigurativeConstant
import kobalt26.runtime.data.PicCategory
import kobalt26.runtime.data.PicSpec
import kobalt26.runtime.data.Usage
import kobalt26.runtime.data.toCobolDecimal
import kobalt26.runtime.data.toConditionMatcher
import kobalt26.runtime.encoding.CobolEncoding
import kobalt26.runtime.io.CobolFile
import kobalt26.runtime.io.CobolFileSystem
import kobalt26.runtime.io.FileOrganization
import kobalt26.runtime.io.LocalCobolFileSystem
import kobalt26.runtime.io.OpenMode
import kobalt26.runtime.ops.CobolStringOps
import kobalt26.runtime.ops.InspectMode
import kobalt26.runtime.ops.StringPart
import kobalt26.runtime.ops.UnstringDelimiter
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KFunction0
import kotlin.reflect.KProperty

class Paragraph internal constructor(
    val index: Int,
    val name: String,
    internal val body: () -> Unit,
    val isSection: Boolean = false,
)

data class ArithTarget(
    val field: CobolField,
    val rounded: Boolean = false,
)

private class GoToSignal(val target: Paragraph) : Throwable(null, null, false, false)

private object StopRunSignal : Throwable(null, null, false, false) {
    private fun readResolve(): Any = StopRunSignal
}

private object GoBackSignal : Throwable(null, null, false, false) {
    private fun readResolve(): Any = GoBackSignal
}

abstract class CobolProgram(
    val encoding: CobolEncoding = CobolEncoding.ASCII_IBM,
    private val output: Appendable = System.out,
    val fileSystem: CobolFileSystem = LocalCobolFileSystem(),
) {
    private val topLevelRecords = mutableListOf<TopLevelRecord>()
    private val linkageRecords = mutableListOf<CobolItem>()
    private val files = mutableListOf<CobolFile<*>>()
    private val recordToFile = mutableMapOf<CobolItem, CobolFile<*>>()
    private val paragraphs = mutableListOf<Paragraph>()
    private val paragraphsByRef = mutableMapOf<KFunction0<Unit>, Paragraph>()
    private val calledPrograms = mutableMapOf<Any, CobolProgram>()
    private var initialized = false
    private var procedureRegistered = false

    private data class TopLevelRecord(
        val item: CobolItem,
        val redefinesTarget: CobolItem? = null,
    )

    // --- Data division delegates ---

    protected fun pic(
        picture: String,
        usage: Usage = Usage.DISPLAY,
        value: Any? = null,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolField> {
        val spec = PicSpec.parse(picture, usage, blankWhenZero, justifiedRight)
        val field = CobolField(spec, value)
        topLevelRecords.add(TopLevelRecord(field))
        return CobolGroup.ItemDelegateProvider(field)
    }

    protected fun <T : CobolGroup> group(
        factory: () -> T,
        value: Any? = null,
    ): CobolGroup.ItemDelegateProvider<T> {
        val child = factory()
        child.initialValue = value
        topLevelRecords.add(TopLevelRecord(child))
        return CobolGroup.ItemDelegateProvider(child)
    }

    protected fun <T : CobolGroup> redefines(
        target: CobolItem,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<T> {
        val child = factory()
        topLevelRecords.add(TopLevelRecord(child, redefinesTarget = target))
        return CobolGroup.ItemDelegateProvider(child)
    }

    protected fun redefines(
        target: CobolItem,
        picture: String,
        usage: Usage = Usage.DISPLAY,
        value: Any? = null,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolField> {
        val spec = PicSpec.parse(picture, usage, blankWhenZero, justifiedRight)
        val field = CobolField(spec, value)
        topLevelRecords.add(TopLevelRecord(field, redefinesTarget = target))
        return CobolGroup.ItemDelegateProvider(field)
    }

    protected fun <T : CobolGroup> occurs(
        times: Int,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<CobolTable<T>> {
        require(times > 0) { "OCCURS count must be positive: $times" }
        val table = CobolTable(List(times) { factory() })
        topLevelRecords.add(TopLevelRecord(table))
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun occurs(
        times: Int,
        picture: String,
        usage: Usage = Usage.DISPLAY,
        value: Any? = null,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        require(times > 0) { "OCCURS count must be positive: $times" }
        val spec = PicSpec.parse(picture, usage, blankWhenZero, justifiedRight)
        val table = CobolTable(List(times) { CobolField(spec, value) })
        topLevelRecords.add(TopLevelRecord(table))
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun <T : CobolGroup> redefinesOccurs(
        target: CobolItem,
        times: Int,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<CobolTable<T>> {
        require(times > 0) { "OCCURS count must be positive: $times" }
        val table = CobolTable(List(times) { factory() })
        topLevelRecords.add(TopLevelRecord(table, redefinesTarget = target))
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun redefinesOccurs(
        target: CobolItem,
        times: Int,
        picture: String,
        usage: Usage = Usage.DISPLAY,
        value: Any? = null,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        require(times > 0) { "OCCURS count must be positive: $times" }
        val spec = PicSpec.parse(picture, usage, blankWhenZero, justifiedRight)
        val table = CobolTable(List(times) { CobolField(spec, value) })
        topLevelRecords.add(TopLevelRecord(table, redefinesTarget = target))
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun cond88(
        target: CobolItem,
        vararg values: Any,
        falseValue: Any? = null,
    ): CobolConditionDelegate = CobolConditionDelegate(
        target = target,
        matchers = values.map(::toConditionMatcher),
        falseMatcher = falseValue?.let(::toConditionMatcher),
    )

    protected fun cond88(
        target: CobolTable<*>,
        vararg values: Any,
        falseValue: Any? = null,
    ): CobolTableCondition = CobolTableCondition(
        target = target,
        matchers = values.map(::toConditionMatcher),
        falseMatcher = falseValue?.let(::toConditionMatcher),
    )

    protected fun cobolIndex(): CobolGroup.IndexDelegateProvider =
        CobolGroup.IndexDelegateProvider(CobolIndex())

    // --- Linkage section delegates ---

    protected fun linkagePic(
        picture: String,
        usage: Usage = Usage.DISPLAY,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolField> {
        val field = CobolField(PicSpec.parse(picture, usage, blankWhenZero, justifiedRight))
        linkageRecords.add(field)
        return CobolGroup.ItemDelegateProvider(field)
    }

    protected fun <T : CobolGroup> linkageGroup(
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<T> {
        val child = factory()
        linkageRecords.add(child)
        return CobolGroup.ItemDelegateProvider(child)
    }

    protected fun <T : CobolGroup> linkageOccurs(
        times: Int,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<CobolTable<T>> {
        require(times > 0) { "OCCURS count must be positive: $times" }
        val table = CobolTable(List(times) { factory() })
        linkageRecords.add(table)
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun linkageOccurs(
        times: Int,
        picture: String,
        usage: Usage = Usage.DISPLAY,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        require(times > 0) { "OCCURS count must be positive: $times" }
        val spec = PicSpec.parse(picture, usage, blankWhenZero, justifiedRight)
        val table = CobolTable(List(times) { CobolField(spec) })
        linkageRecords.add(table)
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected open fun linkageParams(): List<CobolItem> = linkageRecords

    // --- File section delegates ---

    protected fun <R : CobolItem> cobolFile(
        assignTo: String,
        record: R,
        organization: FileOrganization = FileOrganization.SEQUENTIAL,
        fileStatus: (() -> CobolField)? = null,
        altRecords: List<CobolItem> = emptyList(),
    ): FileDelegateProvider<R> =
        FileDelegateProvider(assignTo, record, organization, fileStatus, altRecords)

    inner class FileDelegateProvider<R : CobolItem>(
        private val assignTo: String,
        private val record: R,
        private val organization: FileOrganization,
        private val fileStatus: (() -> CobolField)?,
        private val altRecords: List<CobolItem>,
    ) {
        operator fun provideDelegate(
            thisRef: Any?,
            property: KProperty<*>,
        ): ReadOnlyProperty<Any?, CobolFile<R>> {
            val file = CobolFile(
                name = property.name,
                assignTo = assignTo,
                record = record,
                organization = organization,
                fileStatusProvider = fileStatus,
            )
            files.add(file)
            recordToFile[record] = file
            for (alt in altRecords) {
                recordToFile[alt] = file
            }
            return ReadOnlyProperty { _, _ -> file }
        }
    }

    // --- Procedure division registration ---

    protected open fun registerProcedure() {}

    protected fun section(fn: KFunction0<Unit>, name: String? = null): Paragraph =
        registerEntry(fn, name, isSection = true)

    protected fun paragraph(fn: KFunction0<Unit>, name: String? = null): Paragraph =
        registerEntry(fn, name, isSection = false)

    private fun registerEntry(
        fn: KFunction0<Unit>,
        name: String?,
        isSection: Boolean,
    ): Paragraph {
        val para = Paragraph(
            index = paragraphs.size,
            name = name ?: fn.name,
            body = { fn.invoke() },
            isSection = isSection,
        )
        paragraphs.add(para)
        paragraphsByRef[fn] = para
        return para
    }

    fun paragraphName(fn: KFunction0<Unit>): String = resolveParagraph(fn).name

    private fun resolveParagraph(fn: KFunction0<Unit>): Paragraph =
        paragraphsByRef[fn] ?: throw IllegalStateException(
            "Paragraph '${fn.name}' is not registered in registerProcedure()"
        )

    private fun resolveThruIndex(fn: KFunction0<Unit>): Int {
        val para = resolveParagraph(fn)
        if (!para.isSection) return para.index
        var end = para.index
        while (end + 1 < paragraphs.size && !paragraphs[end + 1].isSection) {
            end++
        }
        return end
    }

    // --- Lifecycle and execution ---

    fun initialize() {
        val backingSizes = mutableMapOf<CobolItem, Int>()
        for (rec in topLevelRecords) {
            val root = rec.redefinesTarget ?: rec.item
            val currentMax = backingSizes[root] ?: 0
            backingSizes[root] = maxOf(currentMax, rec.item.byteLength)
        }
        val buffers = mutableMapOf<CobolItem, ByteArray>()
        for (rec in topLevelRecords) {
            val root = rec.redefinesTarget ?: rec.item
            val buf = buffers.getOrPut(root) {
                ByteArray(backingSizes.getValue(root)) { encoding.spaceByte }
            }
            rec.item.bindTo(buf, 0, encoding)
        }
        for (rec in topLevelRecords) {
            if (rec.redefinesTarget == null) {
                rec.item.applyInitialValues()
            }
        }
        if (!procedureRegistered) {
            procedureRegistered = true
            registerProcedure()
        }
        initialized = true
    }

    fun run() {
        if (!initialized) {
            initialize()
        }
        if (paragraphs.isEmpty()) return
        try {
            executeRange(startIndex = 0, thruIndex = -1)
        } catch (_: StopRunSignal) {
            // Normal termination via STOP RUN
        } catch (_: GoBackSignal) {
            // Normal termination of top-level program via GOBACK
        }
    }

    fun invokeSubprogram(vararg args: CobolItem) {
        if (!initialized) {
            initialize()
        }
        val params = linkageParams()
        require(args.size >= params.size) {
            "Subprogram ${this::class.simpleName} expects ${params.size} USING args, " +
                "got ${args.size}"
        }
        for (i in params.indices) {
            val arg = args[i]
            arg.ensureBound()
            params[i].bindTo(arg.buffer, arg.absoluteOffset, arg.encoding)
        }
        if (paragraphs.isEmpty()) return
        try {
            executeRange(startIndex = 0, thruIndex = -1)
        } catch (_: GoBackSignal) {
            // Normal return to caller via GOBACK
        }
    }

    protected fun <T : CobolProgram> callSubprogram(
        key: Any,
        factory: (CobolEncoding, Appendable) -> T,
        vararg args: CobolItem,
    ) {
        val callee = calledPrograms.getOrPut(key) { factory(encoding, output) }
        callee.invokeSubprogram(*args)
    }

    protected fun <T : CobolProgram> callSubprogramWithFs(
        key: Any,
        factory: (CobolEncoding, Appendable, CobolFileSystem) -> T,
        vararg args: CobolItem,
    ) {
        val callee = calledPrograms.getOrPut(key) { factory(encoding, output, fileSystem) }
        callee.invokeSubprogram(*args)
    }

    protected inline fun <reified T : CobolProgram> call(
        noinline factory: (CobolEncoding, Appendable) -> T,
        vararg args: CobolItem,
    ) {
        callSubprogram(T::class, factory, *args)
    }

    protected inline fun <reified T : CobolProgram> call(
        noinline factory: (CobolEncoding, Appendable, CobolFileSystem) -> T,
        vararg args: CobolItem,
    ) {
        callSubprogramWithFs(T::class, factory, *args)
    }

    private fun executeRange(startIndex: Int, thruIndex: Int) {
        var pc = startIndex
        while (pc < paragraphs.size) {
            val current = paragraphs[pc]
            try {
                current.body()
                if (pc == thruIndex) return
                pc++
            } catch (jump: GoToSignal) {
                pc = jump.target.index
            }
        }
    }

    // --- Control-flow verbs ---

    protected fun perform(target: KFunction0<Unit>, thru: KFunction0<Unit> = target) {
        executeRange(
            startIndex = resolveParagraph(target).index,
            thruIndex = resolveThruIndex(thru),
        )
    }

    protected fun performTimes(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        times: Int,
    ) {
        val start = resolveParagraph(target).index
        val end = resolveThruIndex(thru)
        repeat(times) {
            executeRange(startIndex = start, thruIndex = end)
        }
    }

    protected fun performTimes(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        times: CobolField,
    ) {
        performTimes(target, thru, times.intValue())
    }

    protected fun performTimes(times: Int, body: () -> Unit) {
        repeat(times) { body() }
    }

    protected fun performTimes(times: CobolField, body: () -> Unit) {
        repeat(times.intValue()) { body() }
    }

    protected class VaryingClause internal constructor(
        internal val variable: () -> CobolVaryingTarget,
        internal val from: () -> Any,
        internal val by: () -> Any,
        internal val until: () -> Boolean,
    )

    protected fun varying(
        variable: CobolField,
        from: Any,
        by: Any,
        until: () -> Boolean,
    ): VaryingClause = VaryingClause({ variable }, { from }, { by }, until)

    protected fun varying(
        variable: CobolIndex,
        from: Any,
        by: Any,
        until: () -> Boolean,
    ): VaryingClause = VaryingClause({ variable }, { from }, { by }, until)

    protected fun varying(
        variable: () -> CobolVaryingTarget,
        from: () -> Any,
        by: () -> Any,
        until: () -> Boolean,
    ): VaryingClause = VaryingClause(variable, from, by, until)

    protected fun performUntil(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        testAfter: Boolean = false,
        until: () -> Boolean,
    ) {
        val start = resolveParagraph(target).index
        val end = resolveThruIndex(thru)
        performUntil(testAfter = testAfter, until = until) {
            executeRange(startIndex = start, thruIndex = end)
        }
    }

    protected fun performUntil(
        testAfter: Boolean = false,
        until: () -> Boolean,
        body: () -> Unit,
    ) {
        if (testAfter) {
            do {
                body()
            } while (!until())
        } else {
            while (!until()) {
                body()
            }
        }
    }

    protected fun performVarying(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        variable: CobolField,
        from: Any,
        by: Any,
        testAfter: Boolean = false,
        until: () -> Boolean,
    ) {
        val start = resolveParagraph(target).index
        val end = resolveThruIndex(thru)
        val clause = VaryingClause({ variable }, { from }, { by }, until)
        executePerformVarying(listOf(clause), testAfter) {
            executeRange(startIndex = start, thruIndex = end)
        }
    }

    protected fun performVarying(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        variable: CobolIndex,
        from: Any,
        by: Any,
        testAfter: Boolean = false,
        until: () -> Boolean,
    ) {
        val start = resolveParagraph(target).index
        val end = resolveThruIndex(thru)
        val clause = VaryingClause({ variable }, { from }, { by }, until)
        executePerformVarying(listOf(clause), testAfter) {
            executeRange(startIndex = start, thruIndex = end)
        }
    }

    protected fun performVarying(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        variable: () -> CobolVaryingTarget,
        from: () -> Any,
        by: () -> Any,
        testAfter: Boolean = false,
        until: () -> Boolean,
    ) {
        val start = resolveParagraph(target).index
        val end = resolveThruIndex(thru)
        val clause = VaryingClause(variable, from, by, until)
        executePerformVarying(listOf(clause), testAfter) {
            executeRange(startIndex = start, thruIndex = end)
        }
    }

    protected fun performVarying(
        variable: CobolField,
        from: Any,
        by: Any,
        testAfter: Boolean = false,
        until: () -> Boolean,
        body: () -> Unit,
    ) {
        val clause = VaryingClause({ variable }, { from }, { by }, until)
        executePerformVarying(listOf(clause), testAfter, body)
    }

    protected fun performVarying(
        variable: CobolIndex,
        from: Any,
        by: Any,
        testAfter: Boolean = false,
        until: () -> Boolean,
        body: () -> Unit,
    ) {
        val clause = VaryingClause({ variable }, { from }, { by }, until)
        executePerformVarying(listOf(clause), testAfter, body)
    }

    protected fun performVarying(
        variable: () -> CobolVaryingTarget,
        from: () -> Any,
        by: () -> Any,
        testAfter: Boolean = false,
        until: () -> Boolean,
        body: () -> Unit,
    ) {
        executePerformVarying(listOf(VaryingClause(variable, from, by, until)), testAfter, body)
    }

    protected fun performVarying(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        clauses: List<VaryingClause>,
        testAfter: Boolean = false,
    ) {
        val start = resolveParagraph(target).index
        val end = resolveThruIndex(thru)
        executePerformVarying(clauses, testAfter) {
            executeRange(startIndex = start, thruIndex = end)
        }
    }

    protected fun performVarying(
        clauses: List<VaryingClause>,
        testAfter: Boolean = false,
        body: () -> Unit,
    ) {
        executePerformVarying(clauses, testAfter, body)
    }

    private fun executePerformVarying(
        clauses: List<VaryingClause>,
        testAfter: Boolean,
        body: () -> Unit,
    ) {
        require(clauses.isNotEmpty()) { "PERFORM VARYING requires at least one clause" }
        for (c in clauses) {
            initVarying(c.variable(), c.from())
        }
        if (testAfter) {
            while (true) {
                body()
                var level = clauses.lastIndex
                while (level >= 0 && clauses[level].until()) {
                    level--
                }
                if (level < 0) return
                stepVarying(clauses[level].variable(), clauses[level].by())
                for (i in (level + 1)..clauses.lastIndex) {
                    initVarying(clauses[i].variable(), clauses[i].from())
                }
            }
        } else {
            var level = 0
            while (true) {
                if (clauses[level].until()) {
                    if (level == 0) return
                    level--
                    stepVarying(clauses[level].variable(), clauses[level].by())
                    for (i in (level + 1)..clauses.lastIndex) {
                        initVarying(clauses[i].variable(), clauses[i].from())
                    }
                } else if (level < clauses.lastIndex) {
                    level++
                } else {
                    body()
                    stepVarying(clauses[level].variable(), clauses[level].by())
                }
            }
        }
    }

    private fun initVarying(variable: CobolVaryingTarget, from: Any) {
        when (variable) {
            is CobolIndex -> variable.value = CobolIndexOps.asIndexInt(from)
            is CobolField -> when (from) {
                is Number -> move(from, to = variable)
                is CobolField -> move(from, to = variable)
                is CobolIndex -> move(from.value, to = variable)
                is FigurativeConstant -> move(from, to = variable)
                else -> throw IllegalArgumentException("Unsupported VARYING FROM value: $from")
            }
        }
    }

    private fun stepVarying(variable: CobolVaryingTarget, by: Any) {
        when (variable) {
            is CobolIndex -> variable.value += CobolIndexOps.asIndexInt(by)
            is CobolField -> when (by) {
                is Number -> add(by, to = variable)
                is CobolField -> add(by, to = variable)
                is CobolIndex -> add(by.value, to = variable)
                is FigurativeConstant -> add(by, to = variable)
                else -> throw IllegalArgumentException("Unsupported VARYING BY value: $by")
            }
        }
    }

    protected fun goTo(target: KFunction0<Unit>): Nothing {
        throw GoToSignal(resolveParagraph(target))
    }

    protected fun exit() {
        // Explicit no-op matching COBOL EXIT paragraph
    }

    protected fun goback(): Nothing {
        throw GoBackSignal
    }

    protected fun stopRun(): Nothing {
        throw StopRunSignal
    }

    // --- Data movement verbs ---

    protected fun move(source: CobolItem, to: CobolItem) {
        source.ensureBound()
        to.ensureBound()
        if (source is CobolField && to is CobolField) {
            when {
                source.pic.category == PicCategory.NUMERIC
                    && (to.pic.category == PicCategory.NUMERIC
                    || to.pic.category == PicCategory.NUMERIC_EDITED) -> {
                    to.assignDecimal(source.decimal())
                }
                source.pic.category == PicCategory.NUMERIC_EDITED
                    && (to.pic.category == PicCategory.NUMERIC
                    || to.pic.category == PicCategory.NUMERIC_EDITED) -> {
                    to.assignDecimal(source.pic.parseEdited(source.stringValue()))
                }
                to.pic.category == PicCategory.ALPHANUMERIC_EDITED -> {
                    val text = if (source.pic.category == PicCategory.NUMERIC) {
                        source.decimal().toBigInteger().abs().toString()
                            .padStart(source.pic.integerDigits, '0')
                    } else {
                        source.stringValue()
                    }
                    to.assignString(text)
                }
                (source.pic.category == PicCategory.ALPHANUMERIC
                    || source.pic.category == PicCategory.ALPHANUMERIC_EDITED
                    || source.pic.category == PicCategory.NUMERIC_EDITED)
                    && to.pic.category == PicCategory.ALPHANUMERIC -> {
                    to.writeAlphanumericBytes(
                        source.buffer, source.absoluteOffset, source.byteLength,
                    )
                }
                source.pic.category == PicCategory.NUMERIC
                    && to.pic.category == PicCategory.ALPHANUMERIC -> {
                    val intPart = source.decimal().toBigInteger().abs().toString()
                        .padStart(source.pic.integerDigits, '0')
                    to.assignString(intPart)
                }
                else -> {
                    to.assignString(source.stringValue())
                }
            }
        } else {
            to.writeRawBytes(source.buffer, source.absoluteOffset, source.byteLength)
        }
    }

    protected fun move(source: String, to: CobolItem) {
        to.ensureBound()
        if (to is CobolField) {
            to.assignString(source)
        } else {
            val encoded = encoding.encode(source)
            to.writeRawBytes(encoded, 0, encoded.size)
        }
    }

    protected fun move(source: Number, to: CobolItem) {
        to.ensureBound()
        val dec = source.toCobolDecimal()
        if (to is CobolField) {
            to.assignDecimal(dec)
        } else {
            val encoded = encoding.encode(dec.abs().toPlainString())
            to.writeRawBytes(encoded, 0, encoded.size)
        }
    }

    protected fun move(source: FigurativeConstant, to: CobolItem) {
        to.ensureBound()
        if (to is CobolField) {
            to.assignFigurative(source)
        } else {
            val fill = when (source) {
                FigurativeConstant.SPACES -> encoding.spaceByte
                FigurativeConstant.ZEROS -> encoding.zeroByte
                FigurativeConstant.QUOTES -> encoding.quoteByte
                FigurativeConstant.LOW_VALUES -> 0x00.toByte()
                FigurativeConstant.HIGH_VALUES -> 0xFF.toByte()
            }
            to.fillByte(fill)
        }
    }

    protected fun move(source: AllLiteral, to: CobolItem) {
        to.ensureBound()
        if (to is CobolField) {
            to.assignAll(source)
        } else {
            to.fillAll(source)
        }
    }

    protected fun initialize(vararg items: CobolItem) {
        for (item in items) {
            item.initializeDefault()
        }
    }

    // --- Arithmetic verbs ---

    protected fun target(field: CobolField, rounded: Boolean = false): ArithTarget =
        ArithTarget(field, rounded)

    protected fun add(
        value: CobolField,
        to: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        to, to.decimal().add(value.decimal()), rounded, onSizeError, notOnSizeError,
    )

    protected fun add(
        value: Number,
        to: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        to, to.decimal().add(value.toCobolDecimal()), rounded, onSizeError, notOnSizeError,
    )

    protected fun add(
        value: FigurativeConstant,
        to: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        to,
        to.decimal().add(CobolArithmetic.figurativeToDecimal(value)),
        rounded,
        onSizeError,
        notOnSizeError,
    )

    protected fun add(
        a: Any,
        b: Any,
        giving: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        giving,
        CobolArithmetic.asDecimal(a).add(CobolArithmetic.asDecimal(b)),
        rounded,
        onSizeError,
        notOnSizeError,
    )

    protected fun add(
        values: List<Any>,
        to: List<ArithTarget>? = null,
        giving: List<ArithTarget>? = null,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.addMany(values, to, giving, onSizeError, notOnSizeError)

    protected fun subtract(
        value: CobolField,
        from: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        from, from.decimal().subtract(value.decimal()), rounded, onSizeError, notOnSizeError,
    )

    protected fun subtract(
        value: Number,
        from: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        from, from.decimal().subtract(value.toCobolDecimal()), rounded, onSizeError, notOnSizeError,
    )

    protected fun subtract(
        value: FigurativeConstant,
        from: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        from,
        from.decimal().subtract(CobolArithmetic.figurativeToDecimal(value)),
        rounded,
        onSizeError,
        notOnSizeError,
    )

    protected fun subtract(
        value: Any,
        from: Any,
        giving: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        giving,
        CobolArithmetic.asDecimal(from).subtract(CobolArithmetic.asDecimal(value)),
        rounded,
        onSizeError,
        notOnSizeError,
    )

    protected fun subtract(
        values: List<Any>,
        from: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.subtractMany(values, from, onSizeError, notOnSizeError)

    protected fun subtract(
        values: List<Any>,
        from: Any,
        giving: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.subtractGivingMany(values, from, giving, onSizeError, notOnSizeError)

    protected fun multiply(
        value: CobolField,
        by: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        by, value.decimal().multiply(by.decimal()), rounded, onSizeError, notOnSizeError,
    )

    protected fun multiply(
        value: Number,
        by: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        by, value.toCobolDecimal().multiply(by.decimal()), rounded, onSizeError, notOnSizeError,
    )

    protected fun multiply(
        value: FigurativeConstant,
        by: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        by,
        CobolArithmetic.figurativeToDecimal(value).multiply(by.decimal()),
        rounded,
        onSizeError,
        notOnSizeError,
    )

    protected fun multiply(
        value: CobolField,
        by: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.multiplyMany(value.decimal(), by, onSizeError, notOnSizeError)

    protected fun multiply(
        value: Number,
        by: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.multiplyMany(value.toCobolDecimal(), by, onSizeError, notOnSizeError)

    protected fun multiply(
        value: FigurativeConstant,
        by: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.multiplyMany(
        CobolArithmetic.figurativeToDecimal(value), by, onSizeError, notOnSizeError,
    )

    protected fun multiply(
        value: Any,
        by: Any,
        giving: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.assignSingle(
        giving,
        CobolArithmetic.asDecimal(value).multiply(CobolArithmetic.asDecimal(by)),
        rounded,
        onSizeError,
        notOnSizeError,
    )

    protected fun multiply(
        value: Any,
        by: Any,
        giving: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val product = CobolArithmetic.asDecimal(value).multiply(CobolArithmetic.asDecimal(by))
        CobolArithmetic.assignMany(giving, { product }, onSizeError, notOnSizeError)
    }

    protected fun divide(
        divisor: CobolField,
        into: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivide(
        into.decimal(), divisor.decimal(), into, null, rounded, onSizeError, notOnSizeError,
    )

    protected fun divide(
        divisor: Number,
        into: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivide(
        into.decimal(), divisor.toCobolDecimal(), into, null, rounded, onSizeError, notOnSizeError,
    )

    protected fun divide(
        divisor: FigurativeConstant,
        into: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivide(
        into.decimal(),
        CobolArithmetic.figurativeToDecimal(divisor),
        into,
        null,
        rounded,
        onSizeError,
        notOnSizeError,
    )

    protected fun divide(
        divisor: CobolField,
        into: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivideMany(
        divisor.decimal(), into, null, onSizeError, notOnSizeError,
    )

    protected fun divide(
        divisor: Number,
        into: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivideMany(
        divisor.toCobolDecimal(), into, null, onSizeError, notOnSizeError,
    )

    protected fun divide(
        divisor: FigurativeConstant,
        into: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivideMany(
        CobolArithmetic.figurativeToDecimal(divisor), into, null, onSizeError, notOnSizeError,
    )

    protected fun divide(
        divisor: Any,
        into: Any,
        giving: CobolField,
        remainder: (() -> CobolField)? = null,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivide(
        CobolArithmetic.asDecimal(into),
        CobolArithmetic.asDecimal(divisor),
        giving,
        remainder,
        rounded,
        onSizeError,
        notOnSizeError,
    )

    protected fun divide(
        divisor: Any,
        into: Any,
        giving: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivideMany(
        CobolArithmetic.asDecimal(divisor),
        giving,
        CobolArithmetic.asDecimal(into),
        onSizeError,
        notOnSizeError,
    )

    protected fun divideBy(
        dividend: Any,
        by: Any,
        giving: CobolField,
        remainder: (() -> CobolField)? = null,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivide(
        CobolArithmetic.asDecimal(dividend),
        CobolArithmetic.asDecimal(by),
        giving,
        remainder,
        rounded,
        onSizeError,
        notOnSizeError,
    )

    protected fun divideBy(
        dividend: Any,
        by: Any,
        giving: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) = CobolArithmetic.executeDivideMany(
        CobolArithmetic.asDecimal(by),
        giving,
        CobolArithmetic.asDecimal(dividend),
        onSizeError,
        notOnSizeError,
    )

    protected fun compute(
        target: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
        expression: () -> BigDecimal,
    ) = CobolArithmetic.assignSingle(target, expression(), rounded, onSizeError, notOnSizeError)

    protected fun compute(
        targets: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
        expression: () -> BigDecimal,
    ) {
        val value = expression()
        CobolArithmetic.assignMany(targets, { value }, onSizeError, notOnSizeError)
    }

    protected operator fun Number.plus(other: CobolField): BigDecimal =
        this.toCobolDecimal().add(other.decimal())

    protected operator fun Number.minus(other: CobolField): BigDecimal =
        this.toCobolDecimal().subtract(other.decimal())

    protected operator fun Number.times(other: CobolField): BigDecimal =
        this.toCobolDecimal().multiply(other.decimal())

    protected operator fun Number.div(other: CobolField): BigDecimal =
        this.toCobolDecimal().divide(other.decimal(), 18, RoundingMode.HALF_UP)

    protected operator fun CobolField.unaryMinus(): BigDecimal = this.decimal().negate()
    protected operator fun CobolField.unaryPlus(): BigDecimal = this.decimal()
    protected operator fun BigDecimal.unaryPlus(): BigDecimal = this

    // --- Sequential file I/O verbs ---

    protected fun openInput(vararg targetFiles: CobolFile<*>) {
        for (f in targetFiles) f.open(OpenMode.INPUT, fileSystem)
    }

    protected fun openOutput(vararg targetFiles: CobolFile<*>) {
        for (f in targetFiles) f.open(OpenMode.OUTPUT, fileSystem)
    }

    protected fun openExtend(vararg targetFiles: CobolFile<*>) {
        for (f in targetFiles) f.open(OpenMode.EXTEND, fileSystem)
    }

    protected fun read(
        file: CobolFile<*>,
        into: CobolItem? = null,
        atEnd: (() -> Unit)? = null,
        notAtEnd: (() -> Unit)? = null,
    ) {
        val ok = file.readRecord(encoding)
        if (ok) {
            if (into != null) {
                move(file.record, to = into)
            }
            notAtEnd?.invoke()
        } else {
            atEnd?.invoke()
        }
    }

    protected fun write(record: CobolItem, from: CobolItem? = null) {
        val file = recordToFile[record]
            ?: throw IllegalStateException("No FD file registered for record '${record.cobolName}'")
        if (from != null) {
            move(from, to = record)
        }
        file.writeRecord(encoding)
    }

    protected fun write(record: CobolItem, from: String) {
        val file = recordToFile[record]
            ?: throw IllegalStateException("No FD file registered for record '${record.cobolName}'")
        move(from, to = record)
        file.writeRecord(encoding)
    }

    protected fun close(vararg targetFiles: CobolFile<*>) {
        for (f in targetFiles) f.close()
    }

    // --- String and table verbs ---

    protected fun string(
        vararg parts: StringPart,
        into: CobolItem,
        pointer: CobolField? = null,
        onOverflow: (() -> Unit)? = null,
        notOnOverflow: (() -> Unit)? = null,
    ) {
        CobolStringOps.executeString(
            parts = parts.toList(),
            into = into,
            encoding = encoding,
            pointer = pointer,
            onOverflow = onOverflow,
            notOnOverflow = notOnOverflow,
        )
    }

    protected fun unstring(
        source: CobolItem,
        delimiters: List<UnstringDelimiter> = emptyList(),
        into: List<CobolField>,
        pointer: CobolField? = null,
        tallying: CobolField? = null,
        onOverflow: (() -> Unit)? = null,
        notOnOverflow: (() -> Unit)? = null,
    ) {
        CobolStringOps.executeUnstring(
            source = source,
            delimiters = delimiters,
            into = into,
            encoding = encoding,
            pointer = pointer,
            tallying = tallying,
            onOverflow = onOverflow,
            notOnOverflow = notOnOverflow,
        )
    }

    protected fun inspectTallying(
        target: CobolItem,
        counter: CobolField,
        mode: InspectMode,
        pattern: Any? = null,
        before: Any? = null,
        after: Any? = null,
    ) {
        CobolStringOps.executeInspectTallying(
            target, counter, mode, pattern, before, after, encoding,
        )
    }

    protected fun inspectReplacing(
        target: CobolItem,
        mode: InspectMode,
        pattern: Any? = null,
        by: Any,
        before: Any? = null,
        after: Any? = null,
    ) {
        CobolStringOps.executeInspectReplacing(target, mode, pattern, by, before, after, encoding)
    }

    protected fun inspectConverting(
        target: CobolItem,
        from: Any,
        to: Any,
        before: Any? = null,
        after: Any? = null,
    ) {
        CobolStringOps.executeInspectConverting(target, from, to, before, after, encoding)
    }

    protected fun setIndex(index: CobolIndex, to: Any) {
        index.value = CobolIndexOps.asIndexInt(to)
    }

    protected fun setIndex(field: CobolField, to: Any) {
        field.assignDecimal(BigDecimal.valueOf(CobolIndexOps.asIndexInt(to).toLong()))
    }

    protected fun setIndex(targets: List<Any>, to: Any) = CobolIndexOps.setTargets(targets, to)

    protected fun setIndexUp(index: CobolIndex, by: Any) {
        index.value += CobolIndexOps.asIndexInt(by)
    }

    protected fun setIndexUp(field: CobolField, by: Any) {
        val delta = CobolIndexOps.asIndexInt(by).toLong()
        field.assignDecimal(field.decimal().add(BigDecimal.valueOf(delta)))
    }

    protected fun setIndexUp(targets: List<Any>, by: Any) =
        CobolIndexOps.adjustTargets(targets, CobolIndexOps.asIndexInt(by), "SET UP")

    protected fun setIndexDown(index: CobolIndex, by: Any) {
        index.value -= CobolIndexOps.asIndexInt(by)
    }

    protected fun setIndexDown(field: CobolField, by: Any) {
        val delta = CobolIndexOps.asIndexInt(by).toLong()
        field.assignDecimal(field.decimal().subtract(BigDecimal.valueOf(delta)))
    }

    protected fun setIndexDown(targets: List<Any>, by: Any) =
        CobolIndexOps.adjustTargets(targets, -CobolIndexOps.asIndexInt(by), "SET DOWN")

    // --- Symmetric literal comparison helpers ---

    protected operator fun String.compareTo(other: CobolItem): Int = -other.compareTo(this)
    protected operator fun Number.compareTo(other: CobolItem): Int = -other.compareTo(this)
    protected operator fun Number.compareTo(other: Number): Int =
        this.toCobolDecimal().compareTo(other.toCobolDecimal())
    protected operator fun Number.compareTo(other: FigurativeConstant): Int {
        require(other == FigurativeConstant.ZEROS) { "Cannot compare number to $other" }
        return this.toCobolDecimal().compareTo(BigDecimal.ZERO)
    }
    protected operator fun Int.compareTo(other: CobolIndex): Int = -other.compareTo(this)

    protected fun String.isEqualTo(other: CobolItem): Boolean = other.isEqualTo(this)
    protected fun Number.isEqualTo(other: CobolItem): Boolean = other.isEqualTo(this)
    protected fun Number.isEqualTo(other: Number): Boolean =
        this.toCobolDecimal().compareTo(other.toCobolDecimal()) == 0
    protected fun Number.isEqualTo(other: FigurativeConstant): Boolean =
        other == FigurativeConstant.ZEROS && this.toCobolDecimal().compareTo(BigDecimal.ZERO) == 0
    protected fun Int.isEqualTo(other: CobolIndex): Boolean = other.isEqualTo(this)

    protected fun search(
        table: CobolTable<*>,
        index: CobolIndex,
        atEnd: (() -> Unit)? = null,
        whenBranches: List<Pair<() -> Boolean, () -> Unit>>,
    ) = CobolIndexOps.executeSearch(table, index, null, atEnd, whenBranches)

    protected fun search(
        table: CobolTable<*>,
        index: CobolIndex,
        varying: CobolField,
        atEnd: (() -> Unit)? = null,
        whenBranches: List<Pair<() -> Boolean, () -> Unit>>,
    ) = CobolIndexOps.executeSearch(table, index, varying, atEnd, whenBranches)

    protected fun search(
        table: CobolTable<*>,
        index: CobolIndex,
        varying: CobolIndex,
        atEnd: (() -> Unit)? = null,
        whenBranches: List<Pair<() -> Boolean, () -> Unit>>,
    ) = CobolIndexOps.executeSearch(table, index, varying, atEnd, whenBranches)

    // --- Output ---

    protected fun display(vararg items: Any) {
        for (item in items) {
            when (item) {
                is CobolItem -> output.append(item.displayString())
                is AllLiteral -> output.append(item.pattern)
                else -> output.append(item.toString())
            }
        }
        output.append('\n')
    }
}
