package org.kobjects.kobalt26.runtime.proc

import org.kobjects.kobalt26.runtime.data.CobolConditionDelegate
import org.kobjects.kobalt26.runtime.data.AllLiteral
import org.kobjects.kobalt26.runtime.data.CobolField
import org.kobjects.kobalt26.runtime.data.CobolGroup
import org.kobjects.kobalt26.runtime.data.CobolIndex
import org.kobjects.kobalt26.runtime.data.CobolItem
import org.kobjects.kobalt26.runtime.data.CobolTable
import org.kobjects.kobalt26.runtime.data.CobolTableCondition
import org.kobjects.kobalt26.runtime.data.CobolVaryingTarget
import org.kobjects.kobalt26.runtime.data.FigurativeConstant
import org.kobjects.kobalt26.runtime.data.INTERMEDIATE_DIVIDE_SCALE
import org.kobjects.kobalt26.runtime.data.InitializeCategory
import org.kobjects.kobalt26.runtime.data.PicCategory
import org.kobjects.kobalt26.runtime.data.PicSpec
import org.kobjects.kobalt26.runtime.data.SignMode
import org.kobjects.kobalt26.runtime.data.Usage
import org.kobjects.kobalt26.runtime.data.addVaryingDelta
import org.kobjects.kobalt26.runtime.data.buildCobolField
import org.kobjects.kobalt26.runtime.data.buildCobolTable
import org.kobjects.kobalt26.runtime.data.setVaryingValue
import org.kobjects.kobalt26.runtime.data.toCobolDecimal
import org.kobjects.kobalt26.runtime.data.toConditionMatcher
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.kobjects.kobalt26.runtime.io.CobolFile
import org.kobjects.kobalt26.runtime.io.CobolFileSystem
import org.kobjects.kobalt26.runtime.io.FileOrganization
import org.kobjects.kobalt26.runtime.io.LocalCobolFileSystem
import org.kobjects.kobalt26.runtime.io.OpenMode
import org.kobjects.kobalt26.runtime.ops.CobolStringOps
import org.kobjects.kobalt26.runtime.ops.InspectMode
import org.kobjects.kobalt26.runtime.ops.InspectReplaceClause
import org.kobjects.kobalt26.runtime.ops.InspectTallyClause
import org.kobjects.kobalt26.runtime.ops.StringPart
import org.kobjects.kobalt26.runtime.ops.UnstringDelimiter
import org.kobjects.kobalt26.runtime.ops.UnstringTarget
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.ZonedDateTime
import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KFunction0
import kotlin.reflect.KProperty

enum class AcceptSource {
    DATE,
    DATE_YYYYMMDD,
    DAY,
    DAY_YYYYDDD,
    DAY_OF_WEEK,
    TIME,
}

private const val ACCEPT_RECORD_WIDTH = 80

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
    private val switchStates = mutableMapOf<String, Boolean>()
    private var inputReader: BufferedReader? = null
    var clock: Clock = Clock.systemDefaultZone()
    private var initialized = false
    private var procedureRegistered = false

    fun setInput(reader: Reader) {
        inputReader = if (reader is BufferedReader) reader else BufferedReader(reader)
    }

    fun setInput(text: String) {
        setInput(StringReader(text))
    }

    fun setSwitch(systemName: String, value: Boolean) {
        switchStates[systemName.uppercase()] = value
    }

    protected fun switchState(systemName: String): Boolean =
        switchStates[systemName.uppercase()] ?: false

    protected fun cobolClass(vararg entries: Any): BooleanArray =
        encoding.buildClassSet(*entries)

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
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolField> {
        val field = buildCobolField(
            picture, usage, value, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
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
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolField> {
        val field = buildCobolField(
            picture, usage, value, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        topLevelRecords.add(TopLevelRecord(field, redefinesTarget = target))
        return CobolGroup.ItemDelegateProvider(field)
    }

    protected fun <T : CobolItem> occurs(
        times: Int,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(times, factory)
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
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        val spec = PicSpec.parse(
            picture, usage, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        return occurs(times) { CobolField(spec, value) }
    }

    protected fun <T : CobolItem> occurs(
        times: IntRange,
        dependingOn: () -> CobolField,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(
            times = times.last,
            factory = factory,
            minTimes = times.first,
            dependingOn = dependingOn,
        )
        topLevelRecords.add(TopLevelRecord(table))
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun occurs(
        times: IntRange,
        dependingOn: () -> CobolField,
        picture: String,
        usage: Usage = Usage.DISPLAY,
        value: Any? = null,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        val spec = PicSpec.parse(
            picture, usage, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        return occurs(times, dependingOn) { CobolField(spec, value) }
    }

    protected fun <T : CobolItem> redefinesOccurs(
        target: CobolItem,
        times: Int,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(times, factory)
        topLevelRecords.add(TopLevelRecord(table, redefinesTarget = target))
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun <T : CobolItem> redefinesOccurs(
        target: CobolItem,
        times: IntRange,
        dependingOn: () -> CobolField,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(
            times = times.last,
            factory = factory,
            minTimes = times.first,
            dependingOn = dependingOn,
        )
        topLevelRecords.add(TopLevelRecord(table, redefinesTarget = target))
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun redefinesOccurs(
        target: CobolItem,
        times: IntRange,
        dependingOn: () -> CobolField,
        picture: String,
        usage: Usage = Usage.DISPLAY,
        value: Any? = null,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        val spec = PicSpec.parse(
            picture, usage, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        return redefinesOccurs(target, times, dependingOn) { CobolField(spec, value) }
    }

    protected fun redefinesOccurs(
        target: CobolItem,
        times: Int,
        picture: String,
        usage: Usage = Usage.DISPLAY,
        value: Any? = null,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        val spec = PicSpec.parse(
            picture, usage, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        return redefinesOccurs(target, times) { CobolField(spec, value) }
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
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolField> {
        val field = buildCobolField(
            picture, usage, null, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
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

    protected fun <T : CobolItem> linkageOccurs(
        times: Int,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(times, factory)
        linkageRecords.add(table)
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun linkageOccurs(
        times: Int,
        picture: String,
        usage: Usage = Usage.DISPLAY,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        val spec = PicSpec.parse(
            picture, usage, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        return linkageOccurs(times) { CobolField(spec) }
    }

    protected fun <T : CobolItem> linkageOccurs(
        times: IntRange,
        dependingOn: () -> CobolField,
        factory: () -> T,
    ): CobolGroup.ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(
            times = times.last,
            factory = factory,
            minTimes = times.first,
            dependingOn = dependingOn,
        )
        linkageRecords.add(table)
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun linkageOccurs(
        times: IntRange,
        dependingOn: () -> CobolField,
        picture: String,
        usage: Usage = Usage.DISPLAY,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        val spec = PicSpec.parse(
            picture, usage, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        return linkageOccurs(times, dependingOn) { CobolField(spec) }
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
            backingSizes[root] = maxOf(currentMax, rec.item.maxByteLength)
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
        ensureInitialized()
        runProcedure(catchStopRun = true)
    }

    fun invokeSubprogram(vararg args: CobolItem) {
        ensureInitialized()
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
        runProcedure(catchStopRun = false)
    }

    private fun ensureInitialized() {
        if (!initialized) {
            initialize()
        }
    }

    private fun runProcedure(catchStopRun: Boolean) {
        if (paragraphs.isEmpty()) return
        try {
            executeRange(startIndex = 0, thruIndex = -1)
        } catch (e: StopRunSignal) {
            if (!catchStopRun) throw e
        } catch (_: GoBackSignal) {
            // Normal termination / return to caller via GOBACK
        }
    }

    protected fun <T : CobolProgram> callSubprogram(
        key: Any,
        factory: (CobolEncoding, Appendable, CobolFileSystem) -> T,
        vararg args: CobolItem,
    ) {
        val callee = calledPrograms.getOrPut(key) { factory(encoding, output, fileSystem) }
        callee.clock = clock
        inputReader?.let { callee.inputReader = it }
        callee.invokeSubprogram(*args)
    }

    protected inline fun <reified T : CobolProgram> call(
        noinline factory: (CobolEncoding, Appendable, CobolFileSystem) -> T,
        vararg args: CobolItem,
    ) {
        callSubprogram(T::class, factory, *args)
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
        variable: CobolVaryingTarget,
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
        variable: CobolVaryingTarget,
        from: Any,
        by: Any,
        testAfter: Boolean = false,
        until: () -> Boolean,
    ) {
        val clause = VaryingClause({ variable }, { from }, { by }, until)
        performVarying(target, thru, listOf(clause), testAfter)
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
        performVarying(target, thru, listOf(VaryingClause(variable, from, by, until)), testAfter)
    }

    protected fun performVarying(
        variable: CobolVaryingTarget,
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
            c.variable().setVaryingValue(c.from())
        }
        if (testAfter) {
            while (true) {
                body()
                var level = clauses.lastIndex
                while (level >= 0 && clauses[level].until()) {
                    level--
                }
                if (level < 0) return
                clauses[level].variable().addVaryingDelta(clauses[level].by())
                for (i in (level + 1)..clauses.lastIndex) {
                    clauses[i].variable().setVaryingValue(clauses[i].from())
                }
            }
        } else {
            var level = 0
            while (true) {
                if (clauses[level].until()) {
                    if (level == 0) return
                    level--
                    clauses[level].variable().addVaryingDelta(clauses[level].by())
                    for (i in (level + 1)..clauses.lastIndex) {
                        clauses[i].variable().setVaryingValue(clauses[i].from())
                    }
                } else if (level < clauses.lastIndex) {
                    level++
                } else {
                    body()
                    clauses[level].variable().addVaryingDelta(clauses[level].by())
                }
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
                source.pic.isNumeric && to.pic.isNumericOrEdited -> {
                    to.assignDecimal(source.decimal())
                }
                source.pic.category == PicCategory.NUMERIC_EDITED && to.pic.isNumericOrEdited -> {
                    to.assignDecimal(source.pic.parseEdited(source.stringValue()))
                }
                to.pic.category == PicCategory.ALPHANUMERIC_EDITED -> {
                    val text = if (source.pic.isNumeric) {
                        source.unsignedIntegerString()
                    } else {
                        source.stringValue()
                    }
                    to.assignString(text)
                }
                !source.pic.isNumeric && to.pic.category == PicCategory.ALPHANUMERIC -> {
                    to.writeAlphanumericBytes(
                        source.buffer, source.absoluteOffset, source.byteLength,
                    )
                }
                source.pic.isNumeric && to.pic.category == PicCategory.ALPHANUMERIC -> {
                    to.assignString(source.unsignedIntegerString())
                }
                else -> {
                    to.assignString(source.stringValue())
                }
            }
        } else if (to is CobolField && to.pic.category == PicCategory.ALPHANUMERIC) {
            to.writeAlphanumericBytes(source.buffer, source.absoluteOffset, source.byteLength)
        } else {
            to.writeRawBytes(source.buffer, source.absoluteOffset, source.byteLength)
        }
    }

    protected fun move(source: String, to: CobolItem) {
        to.assignString(source)
    }

    protected fun move(source: Number, to: CobolItem) {
        val dec = source.toCobolDecimal()
        if (to is CobolField) {
            to.assignDecimal(dec)
        } else {
            to.writeEncoded(dec.abs().toPlainString())
        }
    }

    protected fun move(source: FigurativeConstant, to: CobolItem) {
        to.assignFigurative(source)
    }

    protected fun move(source: AllLiteral, to: CobolItem) {
        to.assignAll(source)
    }

    protected fun initialize(vararg items: CobolItem) {
        for (item in items) {
            item.initializeDefault()
        }
    }

    protected fun initialize(
        vararg items: CobolItem,
        replacing: Map<InitializeCategory, Any>,
    ) {
        for (item in items) {
            item.initializeReplacing(replacing) { field, value ->
                when (value) {
                    is CobolItem -> move(value, to = field)
                    is String -> move(value, to = field)
                    is Number -> move(value, to = field)
                    is FigurativeConstant -> move(value, to = field)
                    is AllLiteral -> move(value, to = field)
                    else -> throw IllegalArgumentException(
                        "Unsupported INITIALIZE REPLACING value: $value"
                    )
                }
            }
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
        expression: () -> Any,
    ) {
        val value = try {
            CobolArithmetic.asDecimal(expression())
        } catch (e: ArithmeticException) {
            if (onSizeError != null || notOnSizeError != null) {
                onSizeError?.invoke()
                return
            }
            throw e
        }
        CobolArithmetic.assignSingle(target, value, rounded, onSizeError, notOnSizeError)
    }

    protected fun compute(
        targets: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
        expression: () -> Any,
    ) {
        val value = try {
            CobolArithmetic.asDecimal(expression())
        } catch (e: ArithmeticException) {
            if (onSizeError != null || notOnSizeError != null) {
                onSizeError?.invoke()
                return
            }
            throw e
        }
        CobolArithmetic.assignMany(targets, { value }, onSizeError, notOnSizeError)
    }

    protected operator fun Number.plus(other: CobolField): BigDecimal =
        this.toCobolDecimal().add(other.decimal())

    protected operator fun Number.minus(other: CobolField): BigDecimal =
        this.toCobolDecimal().subtract(other.decimal())

    protected operator fun Number.times(other: CobolField): BigDecimal =
        this.toCobolDecimal().multiply(other.decimal())

    protected operator fun Number.div(other: CobolField): BigDecimal =
        this.toCobolDecimal().divide(
            other.decimal(), INTERMEDIATE_DIVIDE_SCALE, RoundingMode.HALF_UP,
        )

    protected operator fun BigDecimal.plus(other: BigDecimal): BigDecimal = this.add(other)
    protected operator fun BigDecimal.minus(other: BigDecimal): BigDecimal = this.subtract(other)
    protected operator fun BigDecimal.times(other: BigDecimal): BigDecimal = this.multiply(other)
    protected operator fun BigDecimal.div(other: BigDecimal): BigDecimal =
        this.divide(other, INTERMEDIATE_DIVIDE_SCALE, RoundingMode.HALF_UP)

    protected operator fun BigDecimal.plus(other: Number): BigDecimal =
        this.add(other.toCobolDecimal())

    protected operator fun BigDecimal.minus(other: Number): BigDecimal =
        this.subtract(other.toCobolDecimal())

    protected operator fun BigDecimal.times(other: Number): BigDecimal =
        this.multiply(other.toCobolDecimal())

    protected operator fun BigDecimal.div(other: Number): BigDecimal =
        this.divide(other.toCobolDecimal(), INTERMEDIATE_DIVIDE_SCALE, RoundingMode.HALF_UP)

    protected operator fun Int.plus(other: BigDecimal): BigDecimal =
        this.toCobolDecimal().add(other)

    protected operator fun Int.minus(other: BigDecimal): BigDecimal =
        this.toCobolDecimal().subtract(other)

    protected operator fun Int.times(other: BigDecimal): BigDecimal =
        this.toCobolDecimal().multiply(other)

    protected operator fun Int.div(other: BigDecimal): BigDecimal =
        this.toCobolDecimal().divide(other, INTERMEDIATE_DIVIDE_SCALE, RoundingMode.HALF_UP)

    protected operator fun Long.plus(other: BigDecimal): BigDecimal =
        this.toCobolDecimal().add(other)

    protected operator fun Long.minus(other: BigDecimal): BigDecimal =
        this.toCobolDecimal().subtract(other)

    protected operator fun Long.times(other: BigDecimal): BigDecimal =
        this.toCobolDecimal().multiply(other)

    protected operator fun Long.div(other: BigDecimal): BigDecimal =
        this.toCobolDecimal().divide(other, INTERMEDIATE_DIVIDE_SCALE, RoundingMode.HALF_UP)

    protected operator fun FigurativeConstant.plus(other: Any): BigDecimal =
        CobolArithmetic.figurativeToDecimal(this).add(CobolArithmetic.asDecimal(other))

    protected operator fun FigurativeConstant.minus(other: Any): BigDecimal =
        CobolArithmetic.figurativeToDecimal(this).subtract(CobolArithmetic.asDecimal(other))

    protected operator fun FigurativeConstant.times(other: Any): BigDecimal =
        CobolArithmetic.figurativeToDecimal(this).multiply(CobolArithmetic.asDecimal(other))

    protected operator fun FigurativeConstant.div(other: Any): BigDecimal =
        CobolArithmetic.figurativeToDecimal(this).divide(
            CobolArithmetic.asDecimal(other), INTERMEDIATE_DIVIDE_SCALE, RoundingMode.HALF_UP,
        )

    protected operator fun CobolField.plus(other: FigurativeConstant): BigDecimal =
        decimal().add(CobolArithmetic.figurativeToDecimal(other))

    protected operator fun CobolField.minus(other: FigurativeConstant): BigDecimal =
        decimal().subtract(CobolArithmetic.figurativeToDecimal(other))

    protected operator fun CobolField.times(other: FigurativeConstant): BigDecimal =
        decimal().multiply(CobolArithmetic.figurativeToDecimal(other))

    protected operator fun CobolField.div(other: FigurativeConstant): BigDecimal =
        decimal().divide(
            CobolArithmetic.figurativeToDecimal(other),
            INTERMEDIATE_DIVIDE_SCALE,
            RoundingMode.HALF_UP,
        )

    protected operator fun Number.plus(other: FigurativeConstant): BigDecimal =
        this.toCobolDecimal().add(CobolArithmetic.figurativeToDecimal(other))

    protected operator fun Number.minus(other: FigurativeConstant): BigDecimal =
        this.toCobolDecimal().subtract(CobolArithmetic.figurativeToDecimal(other))

    protected operator fun Number.times(other: FigurativeConstant): BigDecimal =
        this.toCobolDecimal().multiply(CobolArithmetic.figurativeToDecimal(other))

    protected operator fun Number.div(other: FigurativeConstant): BigDecimal =
        this.toCobolDecimal().divide(
            CobolArithmetic.figurativeToDecimal(other),
            INTERMEDIATE_DIVIDE_SCALE,
            RoundingMode.HALF_UP,
        )

    protected fun pow(base: Any, exp: Any): BigDecimal {
        val b = CobolArithmetic.asDecimal(base)
        val e = CobolArithmetic.asDecimal(exp)
        val stripped = e.stripTrailingZeros()
        if (stripped.scale() <= 0) {
            val n = stripped.toBigIntegerExact().toInt()
            if (n >= 0) return b.pow(n)
        }
        return BigDecimal.valueOf(Math.pow(b.toDouble(), e.toDouble()))
    }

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

    private fun fileFor(record: CobolItem): CobolFile<*> = recordToFile[record]
        ?: throw IllegalStateException("No FD file registered for record '${record.cobolName}'")

    protected fun write(record: CobolItem, from: CobolItem? = null) {
        val file = fileFor(record)
        if (from != null) {
            move(from, to = record)
        }
        file.writeRecord(encoding)
    }

    protected fun write(record: CobolItem, from: String) {
        val file = fileFor(record)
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
        into: List<CobolItem>,
        pointer: CobolField? = null,
        tallying: CobolField? = null,
        onOverflow: (() -> Unit)? = null,
        notOnOverflow: (() -> Unit)? = null,
    ) {
        CobolStringOps.executeUnstring(
            source = source,
            delimiters = delimiters,
            into = into.map(::UnstringTarget),
            encoding = encoding,
            pointer = pointer,
            tallying = tallying,
            onOverflow = onOverflow,
            notOnOverflow = notOnOverflow,
        )
    }

    @JvmName("unstringTargets")
    protected fun unstring(
        source: CobolItem,
        delimiters: List<UnstringDelimiter> = emptyList(),
        into: List<UnstringTarget>,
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

    protected fun inspectTallying(
        target: CobolItem,
        clauses: List<InspectTallyClause>,
    ) {
        CobolStringOps.executeInspectTallying(target, clauses, encoding)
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

    protected fun inspectReplacing(
        target: CobolItem,
        clauses: List<InspectReplaceClause>,
    ) {
        CobolStringOps.executeInspectReplacing(target, clauses, encoding)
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

    protected fun setIndex(target: CobolVaryingTarget, to: Any) {
        target.setVaryingValue(CobolIndexOps.asIndexInt(to))
    }

    protected fun setIndex(targets: List<CobolVaryingTarget>, to: Any) =
        CobolIndexOps.setTargets(targets, to)

    protected fun setIndexUp(target: CobolVaryingTarget, by: Any) {
        target.addVaryingDelta(CobolIndexOps.asIndexInt(by))
    }

    protected fun setIndexUp(targets: List<CobolVaryingTarget>, by: Any) =
        CobolIndexOps.adjustTargets(targets, CobolIndexOps.asIndexInt(by))

    protected fun setIndexDown(target: CobolVaryingTarget, by: Any) {
        target.addVaryingDelta(-CobolIndexOps.asIndexInt(by))
    }

    protected fun setIndexDown(targets: List<CobolVaryingTarget>, by: Any) =
        CobolIndexOps.adjustTargets(targets, -CobolIndexOps.asIndexInt(by))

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
    protected fun String.isEqualTo(other: String): Boolean {
        val a = encoding.encode(this)
        val b = encoding.encode(other)
        return encoding.compareBytes(a, 0, a.size, b, 0, b.size) == 0
    }
    protected fun String.isEqualTo(other: FigurativeConstant): Boolean {
        val a = encoding.encode(this)
        val fill = encoding.fillByte(other)
        val b = ByteArray(maxOf(a.size, 1)) { fill }
        return encoding.compareBytes(a, 0, a.size, b, 0, b.size) == 0
    }
    protected fun String.isEqualTo(other: AllLiteral): Boolean {
        val a = encoding.encode(this)
        val b = encoding.encode(other.expandTo(maxOf(a.size, other.pattern.length)))
        return encoding.compareBytes(a, 0, a.size, b, 0, b.size) == 0
    }
    protected fun Number.isEqualTo(other: CobolItem): Boolean = other.isEqualTo(this)
    protected fun Number.isEqualTo(other: Number): Boolean =
        this.toCobolDecimal().compareTo(other.toCobolDecimal()) == 0
    protected fun Number.isEqualTo(other: FigurativeConstant): Boolean =
        other == FigurativeConstant.ZEROS && this.toCobolDecimal().compareTo(BigDecimal.ZERO) == 0
    protected fun Int.isEqualTo(other: CobolIndex): Boolean = other.isEqualTo(this)

    protected fun search(
        table: CobolTable<*>,
        index: CobolIndex,
        varying: CobolVaryingTarget? = null,
        atEnd: (() -> Unit)? = null,
        whenBranches: List<Pair<() -> Boolean, () -> Unit>>,
    ) = CobolIndexOps.executeSearch(table, index, varying, atEnd, whenBranches)

    protected fun searchAll(
        table: CobolTable<*>,
        index: CobolIndex,
        atEnd: (() -> Unit)? = null,
        compare: () -> Int,
        onFound: () -> Unit,
    ) = CobolIndexOps.executeSearchAll(table, index, atEnd, compare, onFound)

    // --- Input and Output ---

    protected fun accept(target: CobolItem) {
        target.ensureBound()
        val reader = inputReader ?: BufferedReader(
            InputStreamReader(System.`in`, encoding.charset),
        ).also { inputReader = it }
        val targetLen = target.receivingByteLength
        val sb = StringBuilder(targetLen)
        while (sb.length < targetLen) {
            val line = reader.readLine() ?: break
            val remaining = targetLen - sb.length
            if (line.length >= remaining) {
                sb.append(line, 0, remaining)
                break
            }
            sb.append(line)
            if (line.length < ACCEPT_RECORD_WIDTH) break
        }
        target.writeEncoded(sb.toString())
    }

    protected fun accept(target: CobolItem, from: AcceptSource) {
        target.ensureBound()
        val dt = ZonedDateTime.now(clock)
        val digits = when (from) {
            AcceptSource.DATE -> "%02d%02d%02d".format(
                dt.year % 100, dt.monthValue, dt.dayOfMonth,
            )
            AcceptSource.DATE_YYYYMMDD -> "%04d%02d%02d".format(
                dt.year, dt.monthValue, dt.dayOfMonth,
            )
            AcceptSource.DAY -> "%02d%03d".format(dt.year % 100, dt.dayOfYear)
            AcceptSource.DAY_YYYYDDD -> "%04d%03d".format(dt.year, dt.dayOfYear)
            AcceptSource.DAY_OF_WEEK -> dt.dayOfWeek.value.toString()
            AcceptSource.TIME -> "%02d%02d%02d%02d".format(
                dt.hour, dt.minute, dt.second, dt.nano / 10_000_000,
            )
        }
        if (target is CobolField && target.pic.isNumericOrEdited) {
            target.assignDecimal(BigDecimal(digits))
        } else {
            target.assignString(digits)
        }
    }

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
