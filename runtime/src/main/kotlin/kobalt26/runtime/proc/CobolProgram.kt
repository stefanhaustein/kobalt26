package kobalt26.runtime.proc

import kobalt26.runtime.data.CobolConditionDelegate
import kobalt26.runtime.data.CobolField
import kobalt26.runtime.data.CobolGroup
import kobalt26.runtime.data.CobolIndex
import kobalt26.runtime.data.CobolItem
import kobalt26.runtime.data.CobolTable
import kobalt26.runtime.data.FigurativeConstant
import kobalt26.runtime.data.PicCategory
import kobalt26.runtime.data.PicSpec
import kobalt26.runtime.data.Usage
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
    ): CobolGroup.ItemDelegateProvider<CobolField> {
        val field = CobolField(PicSpec.parse(picture, usage, blankWhenZero), value)
        topLevelRecords.add(TopLevelRecord(field))
        return CobolGroup.ItemDelegateProvider(field)
    }

    protected fun <T : CobolGroup> group(factory: () -> T): CobolGroup.ItemDelegateProvider<T> {
        val child = factory()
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
    ): CobolGroup.ItemDelegateProvider<CobolField> {
        val field = CobolField(PicSpec.parse(picture, usage, blankWhenZero), value)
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
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        require(times > 0) { "OCCURS count must be positive: $times" }
        val spec = PicSpec.parse(picture, usage, blankWhenZero)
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
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        require(times > 0) { "OCCURS count must be positive: $times" }
        val spec = PicSpec.parse(picture, usage, blankWhenZero)
        val table = CobolTable(List(times) { CobolField(spec, value) })
        topLevelRecords.add(TopLevelRecord(table, redefinesTarget = target))
        return CobolGroup.ItemDelegateProvider(table)
    }

    protected fun cond88(
        target: CobolField,
        vararg values: Any,
        falseValue: Any? = null,
    ): CobolConditionDelegate = CobolConditionDelegate(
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
    ): CobolGroup.ItemDelegateProvider<CobolField> {
        val field = CobolField(PicSpec.parse(picture, usage, blankWhenZero))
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
    ): CobolGroup.ItemDelegateProvider<CobolTable<CobolField>> {
        require(times > 0) { "OCCURS count must be positive: $times" }
        val spec = PicSpec.parse(picture, usage)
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

    protected fun paragraph(fn: KFunction0<Unit>, name: String? = null): Paragraph {
        val para = Paragraph(
            index = paragraphs.size,
            name = name ?: fn.name,
            body = { fn.invoke() },
        )
        paragraphs.add(para)
        paragraphsByRef[fn] = para
        return para
    }

    protected fun paragraph(
        name: String? = null,
        body: () -> Unit,
    ): ParagraphDelegateProvider = ParagraphDelegateProvider(name, body)

    private fun resolveParagraph(fn: KFunction0<Unit>): Paragraph =
        paragraphsByRef[fn] ?: throw IllegalStateException(
            "Paragraph '${fn.name}' is not registered in registerProcedure()"
        )

    inner class ParagraphDelegateProvider(
        private val explicitName: String?,
        private val body: () -> Unit,
    ) {
        operator fun provideDelegate(
            thisRef: Any?,
            property: KProperty<*>,
        ): ReadOnlyProperty<Any?, Paragraph> {
            val para = Paragraph(
                index = paragraphs.size,
                name = explicitName ?: property.name,
                body = body,
            )
            paragraphs.add(para)
            return ReadOnlyProperty { _, _ -> para }
        }
    }

    open inner class CobolSection {
        protected fun paragraph(
            name: String? = null,
            body: () -> Unit,
        ): ParagraphDelegateProvider = ParagraphDelegateProvider(name, body)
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
            "Subprogram ${this::class.simpleName} expects ${params.size} USING arguments, got ${args.size}"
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

    protected fun perform(target: Paragraph, thru: Paragraph = target) {
        executeRange(startIndex = target.index, thruIndex = thru.index)
    }

    protected fun perform(target: KFunction0<Unit>, thru: KFunction0<Unit> = target) {
        perform(resolveParagraph(target), resolveParagraph(thru))
    }

    protected fun performTimes(target: Paragraph, thru: Paragraph = target, times: Int) {
        repeat(times) {
            executeRange(startIndex = target.index, thruIndex = thru.index)
        }
    }

    protected fun performTimes(target: Paragraph, thru: Paragraph = target, times: CobolField) {
        performTimes(target, thru, times.intValue())
    }

    protected fun performTimes(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        times: Int,
    ) {
        performTimes(resolveParagraph(target), resolveParagraph(thru), times)
    }

    protected fun performTimes(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        times: CobolField,
    ) {
        performTimes(resolveParagraph(target), resolveParagraph(thru), times.intValue())
    }

    protected fun performUntil(
        target: Paragraph,
        thru: Paragraph = target,
        testAfter: Boolean = false,
        until: () -> Boolean,
    ) {
        if (testAfter) {
            do {
                executeRange(startIndex = target.index, thruIndex = thru.index)
            } while (!until())
        } else {
            while (!until()) {
                executeRange(startIndex = target.index, thruIndex = thru.index)
            }
        }
    }

    protected fun performUntil(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        testAfter: Boolean = false,
        until: () -> Boolean,
    ) {
        performUntil(resolveParagraph(target), resolveParagraph(thru), testAfter, until)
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
        target: Paragraph,
        thru: Paragraph = target,
        variable: CobolField,
        from: Int,
        by: Int,
        testAfter: Boolean = false,
        until: () -> Boolean,
    ) {
        move(from, to = variable)
        if (testAfter) {
            do {
                executeRange(startIndex = target.index, thruIndex = thru.index)
                add(by, to = variable)
            } while (!until())
        } else {
            while (!until()) {
                executeRange(startIndex = target.index, thruIndex = thru.index)
                add(by, to = variable)
            }
        }
    }

    protected fun performVarying(
        target: KFunction0<Unit>,
        thru: KFunction0<Unit> = target,
        variable: CobolField,
        from: Int,
        by: Int,
        testAfter: Boolean = false,
        until: () -> Boolean,
    ) {
        performVarying(resolveParagraph(target), resolveParagraph(thru), variable, from, by, testAfter, until)
    }

    protected fun performVarying(
        variable: CobolField,
        from: Int,
        by: Int,
        testAfter: Boolean = false,
        until: () -> Boolean,
        body: () -> Unit,
    ) {
        move(from, to = variable)
        if (testAfter) {
            do {
                body()
                add(by, to = variable)
            } while (!until())
        } else {
            while (!until()) {
                body()
                add(by, to = variable)
            }
        }
    }

    protected fun goTo(target: Paragraph): Nothing {
        throw GoToSignal(target)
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
                    to.writeRawBytes(source.buffer, source.absoluteOffset, source.byteLength)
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

    protected fun move(source: Int, to: CobolItem) {
        moveNumber(BigDecimal.valueOf(source.toLong()), to)
    }

    protected fun move(source: Long, to: CobolItem) {
        moveNumber(BigDecimal.valueOf(source), to)
    }

    protected fun move(source: Double, to: CobolItem) {
        moveNumber(BigDecimal.valueOf(source), to)
    }

    protected fun move(source: BigDecimal, to: CobolItem) {
        moveNumber(source, to)
    }

    private fun moveNumber(source: BigDecimal, to: CobolItem) {
        to.ensureBound()
        if (to is CobolField) {
            to.assignDecimal(source)
        } else {
            val encoded = encoding.encode(source.abs().toPlainString())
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

    protected fun initialize(vararg items: CobolItem) {
        for (item in items) {
            item.initializeDefault()
        }
    }

    // --- Arithmetic verbs ---

    protected fun target(field: CobolField, rounded: Boolean = false): ArithTarget =
        ArithTarget(field, rounded)

    private fun asDecimal(value: Any): BigDecimal = when (value) {
        is CobolField -> value.decimal()
        is BigDecimal -> value
        is Int -> BigDecimal.valueOf(value.toLong())
        is Long -> BigDecimal.valueOf(value)
        is Double -> BigDecimal.valueOf(value)
        is String -> BigDecimal(value)
        FigurativeConstant.ZEROS -> BigDecimal.ZERO
        else -> throw IllegalArgumentException("Expected numeric operand, got $value")
    }

    private fun assignSingle(
        target: CobolField,
        value: BigDecimal,
        rounded: Boolean,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        val hadError = target.assignDecimal(value, rounded, onSizeError)
        if (!hadError) {
            notOnSizeError?.invoke()
        }
    }

    private fun assignMany(
        targets: List<ArithTarget>,
        valueForTarget: (CobolField) -> BigDecimal,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        // Compute all values before mutating any target (preserves COBOL simultaneous reads)
        val computed = targets.map { it to valueForTarget(it.field) }
        var anyError = false
        val trapError: (() -> Unit)? = if (onSizeError != null || notOnSizeError != null) {
            { anyError = true }
        } else {
            null
        }
        for ((t, v) in computed) {
            if (t.field.assignDecimal(v, t.rounded, trapError)) {
                anyError = true
            }
        }
        if (anyError) {
            onSizeError?.invoke()
        } else {
            notOnSizeError?.invoke()
        }
    }

    protected fun add(
        a: Any,
        b: Any,
        giving: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(giving, asDecimal(a).add(asDecimal(b)), rounded, onSizeError, notOnSizeError)
    }

    protected fun add(
        values: List<Any>,
        to: List<ArithTarget>? = null,
        giving: List<ArithTarget>? = null,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val sum = values.fold(BigDecimal.ZERO) { acc, v -> acc.add(asDecimal(v)) }
        when {
            giving != null -> assignMany(giving, { sum }, onSizeError, notOnSizeError)
            to != null -> assignMany(to, { field -> field.decimal().add(sum) }, onSizeError, notOnSizeError)
            else -> throw IllegalArgumentException("add requires either 'to' or 'giving' targets")
        }
    }

    protected fun subtract(
        value: Any,
        from: Any,
        giving: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(
            giving,
            asDecimal(from).subtract(asDecimal(value)),
            rounded,
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun subtract(
        values: List<Any>,
        from: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val subtrahend = values.fold(BigDecimal.ZERO) { acc, v -> acc.add(asDecimal(v)) }
        assignMany(from, { field -> field.decimal().subtract(subtrahend) }, onSizeError, notOnSizeError)
    }

    protected fun subtract(
        values: List<Any>,
        from: Any,
        giving: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val subtrahend = values.fold(BigDecimal.ZERO) { acc, v -> acc.add(asDecimal(v)) }
        val result = asDecimal(from).subtract(subtrahend)
        assignMany(giving, { result }, onSizeError, notOnSizeError)
    }

    protected fun multiply(
        value: Any,
        by: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(by, asDecimal(value).multiply(by.decimal()), rounded, onSizeError, notOnSizeError)
    }

    protected fun multiply(
        value: Any,
        by: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val factor = asDecimal(value)
        assignMany(by, { field -> factor.multiply(field.decimal()) }, onSizeError, notOnSizeError)
    }

    protected fun multiply(
        value: Any,
        by: Any,
        giving: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(
            giving,
            asDecimal(value).multiply(asDecimal(by)),
            rounded,
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun multiply(
        value: Any,
        by: Any,
        giving: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val product = asDecimal(value).multiply(asDecimal(by))
        assignMany(giving, { product }, onSizeError, notOnSizeError)
    }

    protected fun divide(
        divisor: Any,
        into: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val d = asDecimal(divisor)
        if (d.compareTo(BigDecimal.ZERO) == 0) {
            if (onSizeError != null || notOnSizeError != null) {
                onSizeError?.invoke()
                return
            }
            throw ArithmeticException("COBOL division by zero")
        }
        val q = into.decimal().divide(d, into.pic.fractionalDigits + 6, RoundingMode.DOWN)
        assignSingle(into, q, rounded, onSizeError, notOnSizeError)
    }

    protected fun divide(
        divisor: Any,
        into: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val d = asDecimal(divisor)
        if (d.compareTo(BigDecimal.ZERO) == 0) {
            if (onSizeError != null || notOnSizeError != null) {
                onSizeError?.invoke()
                return
            }
            throw ArithmeticException("COBOL division by zero")
        }
        assignMany(
            into,
            { field -> field.decimal().divide(d, field.pic.fractionalDigits + 6, RoundingMode.DOWN) },
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun divide(
        divisor: Any,
        into: Any,
        giving: CobolField,
        remainder: CobolField? = null,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        executeDivide(
            asDecimal(into),
            asDecimal(divisor),
            giving,
            remainder,
            rounded,
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun divide(
        divisor: Any,
        into: Any,
        giving: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val d = asDecimal(divisor)
        val dividend = asDecimal(into)
        if (d.compareTo(BigDecimal.ZERO) == 0) {
            if (onSizeError != null || notOnSizeError != null) {
                onSizeError?.invoke()
                return
            }
            throw ArithmeticException("COBOL division by zero")
        }
        assignMany(
            giving,
            { field -> dividend.divide(d, field.pic.fractionalDigits + 6, RoundingMode.DOWN) },
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun divideBy(
        dividend: Any,
        by: Any,
        giving: CobolField,
        remainder: CobolField? = null,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        executeDivide(
            asDecimal(dividend),
            asDecimal(by),
            giving,
            remainder,
            rounded,
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun divideBy(
        dividend: Any,
        by: Any,
        giving: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        val d = asDecimal(by)
        val num = asDecimal(dividend)
        if (d.compareTo(BigDecimal.ZERO) == 0) {
            if (onSizeError != null || notOnSizeError != null) {
                onSizeError?.invoke()
                return
            }
            throw ArithmeticException("COBOL division by zero")
        }
        assignMany(
            giving,
            { field -> num.divide(d, field.pic.fractionalDigits + 6, RoundingMode.DOWN) },
            onSizeError,
            notOnSizeError,
        )
    }

    private fun executeDivide(
        dividend: BigDecimal,
        divisor: BigDecimal,
        giving: CobolField,
        remainder: CobolField?,
        rounded: Boolean,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        if (divisor.compareTo(BigDecimal.ZERO) == 0) {
            if (onSizeError != null || notOnSizeError != null) {
                onSizeError?.invoke()
                return
            }
            throw ArithmeticException("COBOL division by zero")
        }
        val rawQuotient = dividend.divide(divisor, giving.pic.fractionalDigits + 6, RoundingMode.DOWN)
        var hadError = false
        val trapError: (() -> Unit)? = if (onSizeError != null || notOnSizeError != null) {
            { hadError = true }
        } else {
            null
        }
        val qErr = giving.assignDecimal(rawQuotient, rounded, trapError)
        if (qErr) hadError = true
        if (!hadError && remainder != null) {
            val truncatedQuotient = rawQuotient.setScale(giving.pic.fractionalDigits, RoundingMode.DOWN)
            val rem = dividend.subtract(truncatedQuotient.multiply(divisor))
            if (remainder.assignDecimal(rem, rounded = false, onSizeError = trapError)) {
                hadError = true
            }
        }
        if (hadError) {
            onSizeError?.invoke()
        } else {
            notOnSizeError?.invoke()
        }
    }

    protected fun add(
        value: CobolField,
        to: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(to, to.decimal().add(value.decimal()), rounded, onSizeError, notOnSizeError)
    }

    protected fun add(
        value: Int,
        to: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(
            to,
            to.decimal().add(BigDecimal.valueOf(value.toLong())),
            rounded,
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun add(
        value: Double,
        to: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(
            to,
            to.decimal().add(BigDecimal.valueOf(value)),
            rounded,
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun add(
        value: BigDecimal,
        to: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(to, to.decimal().add(value), rounded, onSizeError, notOnSizeError)
    }

    protected fun subtract(
        value: CobolField,
        from: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(
            from,
            from.decimal().subtract(value.decimal()),
            rounded,
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun subtract(
        value: Int,
        from: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(
            from,
            from.decimal().subtract(BigDecimal.valueOf(value.toLong())),
            rounded,
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun subtract(
        value: Double,
        from: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(
            from,
            from.decimal().subtract(BigDecimal.valueOf(value)),
            rounded,
            onSizeError,
            notOnSizeError,
        )
    }

    protected fun subtract(
        value: BigDecimal,
        from: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
    ) {
        assignSingle(from, from.decimal().subtract(value), rounded, onSizeError, notOnSizeError)
    }

    protected fun compute(
        target: CobolField,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
        expression: () -> BigDecimal,
    ) {
        assignSingle(target, expression(), rounded, onSizeError, notOnSizeError)
    }

    protected fun compute(
        targets: List<ArithTarget>,
        onSizeError: (() -> Unit)? = null,
        notOnSizeError: (() -> Unit)? = null,
        expression: () -> BigDecimal,
    ) {
        val value = expression()
        assignMany(targets, { value }, onSizeError, notOnSizeError)
    }

    protected operator fun Int.plus(other: CobolField): BigDecimal =
        BigDecimal.valueOf(this.toLong()).add(other.decimal())

    protected operator fun Int.minus(other: CobolField): BigDecimal =
        BigDecimal.valueOf(this.toLong()).subtract(other.decimal())

    protected operator fun Int.times(other: CobolField): BigDecimal =
        BigDecimal.valueOf(this.toLong()).multiply(other.decimal())

    protected operator fun Int.div(other: CobolField): BigDecimal =
        BigDecimal.valueOf(this.toLong()).divide(other.decimal(), 18, RoundingMode.HALF_UP)

    protected operator fun Double.plus(other: CobolField): BigDecimal =
        BigDecimal.valueOf(this).add(other.decimal())

    protected operator fun Double.minus(other: CobolField): BigDecimal =
        BigDecimal.valueOf(this).subtract(other.decimal())

    protected operator fun Double.times(other: CobolField): BigDecimal =
        BigDecimal.valueOf(this).multiply(other.decimal())

    protected operator fun Double.div(other: CobolField): BigDecimal =
        BigDecimal.valueOf(this).divide(other.decimal(), 18, RoundingMode.HALF_UP)

    protected operator fun BigDecimal.plus(other: CobolField): BigDecimal =
        this.add(other.decimal())

    protected operator fun BigDecimal.minus(other: CobolField): BigDecimal =
        this.subtract(other.decimal())

    protected operator fun BigDecimal.times(other: CobolField): BigDecimal =
        this.multiply(other.decimal())

    protected operator fun BigDecimal.div(other: CobolField): BigDecimal =
        this.divide(other.decimal(), 18, RoundingMode.HALF_UP)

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
        CobolStringOps.executeInspectTallying(target, counter, mode, pattern, before, after, encoding)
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
        index.value = asIndexInt(to)
    }

    protected fun setIndex(field: CobolField, to: Any) {
        field.assignDecimal(BigDecimal.valueOf(asIndexInt(to).toLong()))
    }

    protected fun setIndex(targets: List<Any>, to: Any) {
        val v = asIndexInt(to)
        for (t in targets) {
            when (t) {
                is CobolIndex -> t.value = v
                is CobolField -> t.assignDecimal(BigDecimal.valueOf(v.toLong()))
                else -> throw IllegalArgumentException("Unsupported SET target: $t")
            }
        }
    }

    protected fun setIndexUp(index: CobolIndex, by: Any) {
        index.value += asIndexInt(by)
    }

    protected fun setIndexUp(field: CobolField, by: Any) {
        field.assignDecimal(field.decimal().add(BigDecimal.valueOf(asIndexInt(by).toLong())))
    }

    protected fun setIndexUp(targets: List<Any>, by: Any) {
        val delta = asIndexInt(by)
        for (t in targets) {
            when (t) {
                is CobolIndex -> t.value += delta
                is CobolField -> t.assignDecimal(t.decimal().add(BigDecimal.valueOf(delta.toLong())))
                else -> throw IllegalArgumentException("Unsupported SET UP target: $t")
            }
        }
    }

    protected fun setIndexDown(index: CobolIndex, by: Any) {
        index.value -= asIndexInt(by)
    }

    protected fun setIndexDown(field: CobolField, by: Any) {
        field.assignDecimal(field.decimal().subtract(BigDecimal.valueOf(asIndexInt(by).toLong())))
    }

    protected fun setIndexDown(targets: List<Any>, by: Any) {
        val delta = asIndexInt(by)
        for (t in targets) {
            when (t) {
                is CobolIndex -> t.value -= delta
                is CobolField -> t.assignDecimal(t.decimal().subtract(BigDecimal.valueOf(delta.toLong())))
                else -> throw IllegalArgumentException("Unsupported SET DOWN target: $t")
            }
        }
    }

    private fun asIndexInt(value: Any): Int = when (value) {
        is Int -> value
        is BigDecimal -> value.toInt()
        is CobolField -> value.intValue()
        is CobolIndex -> value.value
        else -> throw IllegalArgumentException("Expected index value, got $value")
    }

    // --- Symmetric literal comparison helpers ---

    protected operator fun String.compareTo(other: CobolItem): Int = -other.compareTo(this)
    protected operator fun Int.compareTo(other: CobolField): Int = -other.compareTo(this)
    protected operator fun Int.compareTo(other: CobolIndex): Int = -other.compareTo(this)
    protected operator fun BigDecimal.compareTo(other: CobolField): Int = -other.compareTo(this)

    protected fun String.isEqualTo(other: CobolItem): Boolean = other.isEqualTo(this)
    protected fun Int.isEqualTo(other: CobolField): Boolean = other.isEqualTo(this)
    protected fun Int.isEqualTo(other: CobolIndex): Boolean = other.isEqualTo(this)
    protected fun BigDecimal.isEqualTo(other: CobolField): Boolean = other.isEqualTo(this)

    protected fun search(
        table: CobolTable<*>,
        index: CobolIndex,
        atEnd: (() -> Unit)? = null,
        whenBranches: List<Pair<() -> Boolean, () -> Unit>>,
    ) {
        while (index.value <= table.size) {
            for ((cond, body) in whenBranches) {
                if (cond()) {
                    body()
                    return
                }
            }
            index.value++
        }
        atEnd?.invoke()
    }

    // --- Output ---

    protected fun display(vararg items: Any) {
        for (item in items) {
            when (item) {
                is CobolItem -> output.append(item.displayString())
                else -> output.append(item.toString())
            }
        }
        output.append('\n')
    }
}
