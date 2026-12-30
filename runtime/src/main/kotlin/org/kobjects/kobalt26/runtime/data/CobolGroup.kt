package org.kobjects.kobalt26.runtime.data

import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import java.math.BigDecimal
import kotlin.properties.ReadOnlyProperty
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

sealed interface CobolVaryingTarget

internal fun CobolVaryingTarget.setVaryingValue(value: Any) {
    when (this) {
        is CobolIndex -> this.value = toIndexInt(value)
        is CobolField -> when (value) {
            is Number -> assignDecimal(value.toCobolDecimal())
            is CobolField -> assignDecimal(value.decimal())
            is CobolIndex -> assignDecimal(BigDecimal.valueOf(value.value.toLong()))
            is FigurativeConstant -> assignFigurative(value)
            else -> throw IllegalArgumentException("Unsupported VARYING FROM value: $value")
        }
    }
}

internal fun CobolVaryingTarget.addVaryingDelta(delta: Any) {
    when (this) {
        is CobolIndex -> this.value += toIndexInt(delta)
        is CobolField -> {
            val step = when (delta) {
                is Number -> delta.toCobolDecimal()
                is CobolField -> delta.decimal()
                is CobolIndex -> BigDecimal.valueOf(delta.value.toLong())
                is FigurativeConstant -> {
                    require(delta == FigurativeConstant.ZEROS) {
                        "Expected ZEROS as numeric figurative operand, got $delta"
                    }
                    BigDecimal.ZERO
                }
                else -> throw IllegalArgumentException("Unsupported VARYING BY value: $delta")
            }
            assignDecimal(decimal().add(step))
        }
    }
}

internal fun toIndexInt(value: Any): Int = when (value) {
    is Number -> value.toInt()
    is CobolField -> value.intValue()
    is CobolIndex -> value.value
    else -> throw IllegalArgumentException("Expected index value, got $value")
}

class CobolIndex(
    var value: Int = 1,
) : CobolVaryingTarget {
    var cobolName: String = ""
        internal set

    operator fun plus(offset: Int): Int = value + offset
    operator fun minus(offset: Int): Int = value - offset
    operator fun plus(offset: CobolField): Int = value + offset.intValue()
    operator fun minus(offset: CobolField): Int = value - offset.intValue()
    operator fun compareTo(other: Int): Int = value.compareTo(other)
    operator fun compareTo(other: CobolIndex): Int = value.compareTo(other.value)
    operator fun compareTo(other: CobolField): Int = value.compareTo(other.intValue())
    fun isEqualTo(other: Int): Boolean = value == other
    fun isEqualTo(other: CobolIndex): Boolean = value == other.value
    fun isEqualTo(other: CobolField): Boolean = value == other.intValue()
}

class CobolTable<T : CobolItem>(
    private val elements: List<T>,
    val minSize: Int = elements.size,
    private val dependingOn: (() -> CobolField)? = null,
) : CobolItem() {
    val maxSize: Int get() = elements.size

    val size: Int
        get() = dependingOn?.let { it().intValue().coerceIn(0, elements.size) } ?: elements.size

    private val elementByteLength: Int =
        elements.firstOrNull()?.maxByteLength ?: 0

    override val maxByteLength: Int = elements.sumOf { it.maxByteLength }

    override val byteLength: Int
        get() = if (dependingOn == null) maxByteLength else size * elementByteLength

    override val hasVariableLength: Boolean
        get() = dependingOn != null

    override fun collectDependingOnFields(out: MutableList<CobolField>) {
        dependingOn?.let { out.add(it()) }
    }

    init {
        require(elements.isNotEmpty()) { "OCCURS count must be positive: ${elements.size}" }
        require(minSize in 0..elements.size) {
            "OCCURS min ($minSize) out of bounds 0..${elements.size}"
        }
        var offset = 0
        for (el in elements) {
            el.localOffset = offset
            offset += el.maxByteLength
        }
    }

    operator fun get(index: Int): T {
        require(index in 1..elements.size) {
            "COBOL table '$cobolName' subscript $index out of bounds 1..${elements.size}"
        }
        return elements[index - 1]
    }

    operator fun get(index: CobolField): T = get(index.intValue())

    operator fun get(index: CobolIndex): T = get(index.value)

    operator fun get(index: BigDecimal): T = get(index.toInt())

    override fun bindChildren(buffer: ByteArray, baseOffset: Int, encoding: CobolEncoding) {
        for (el in elements) {
            el.bindTo(buffer, baseOffset, encoding)
        }
    }

    override fun applyInitialValues() {
        for (el in elements) {
            el.applyInitialValues()
        }
    }

    override fun initializeDefault() {
        for (el in elements) {
            el.initializeDefault()
        }
    }

    override fun initializeReplacing(
        replacements: Map<InitializeCategory, Any>,
        assign: (CobolField, Any) -> Unit,
    ) {
        for (el in elements) {
            el.initializeReplacing(replacements, assign)
        }
    }
}

sealed interface ConditionMatcher {
    fun matches(item: CobolItem): Boolean
    fun assignTrueValue(item: CobolItem)

    data class SingleString(val value: String) : ConditionMatcher {
        override fun matches(item: CobolItem): Boolean = item.compareTo(value) == 0
        override fun assignTrueValue(item: CobolItem) = item.assignString(value)
    }

    data class SingleNumber(val value: BigDecimal) : ConditionMatcher {
        override fun matches(item: CobolItem): Boolean = item.compareTo(value) == 0
        override fun assignTrueValue(item: CobolItem) {
            if (item is CobolField) {
                item.assignDecimal(value)
            } else {
                item.assignString(value.toPlainString())
            }
        }
    }

    data class NumberRange(val start: BigDecimal, val end: BigDecimal) : ConditionMatcher {
        override fun matches(item: CobolItem): Boolean =
            if (item is CobolField && item.pic.isNumeric) {
                val v = item.decimal()
                v >= start && v <= end
            } else {
                item.compareTo(start) >= 0 && item.compareTo(end) <= 0
            }

        override fun assignTrueValue(item: CobolItem) {
            if (item is CobolField) {
                item.assignDecimal(start)
            } else {
                item.assignString(start.toPlainString())
            }
        }
    }

    data class StringRange(val start: String, val end: String) : ConditionMatcher {
        override fun matches(item: CobolItem): Boolean =
            item.compareTo(start) >= 0 && item.compareTo(end) <= 0

        override fun assignTrueValue(item: CobolItem) = item.assignString(start)
    }

    data class SingleFigurative(val value: FigurativeConstant) : ConditionMatcher {
        override fun matches(item: CobolItem): Boolean = item.isEqualTo(value)

        override fun assignTrueValue(item: CobolItem) = item.assignFigurative(value)
    }

    data class SingleAll(val value: AllLiteral) : ConditionMatcher {
        override fun matches(item: CobolItem): Boolean = item.isEqualTo(value)

        override fun assignTrueValue(item: CobolItem) = item.assignAll(value)
    }

    data class BoundRange(val start: Any, val end: Any) : ConditionMatcher {
        override fun matches(item: CobolItem): Boolean =
            compareBound(item, start) >= 0 && compareBound(item, end) <= 0

        override fun assignTrueValue(item: CobolItem) {
            toConditionMatcher(start).assignTrueValue(item)
        }

        private fun compareBound(item: CobolItem, bound: Any): Int = when (bound) {
            is FigurativeConstant -> item.compareTo(bound)
            is AllLiteral -> item.compareTo(bound)
            is String -> item.compareTo(bound)
            is Number -> item.compareTo(bound)
            else -> throw IllegalArgumentException("Unsupported condition bound: $bound")
        }
    }
}

fun thru(start: Any, end: Any): ConditionMatcher = ConditionMatcher.BoundRange(start, end)

private fun assignConditionValue(
    target: CobolItem,
    matchers: List<ConditionMatcher>,
    falseMatcher: ConditionMatcher?,
    value: Boolean,
    label: String,
) {
    if (value) {
        matchers.first().assignTrueValue(target)
    } else {
        val fm = falseMatcher ?: throw IllegalStateException(
            "$label has no WHEN SET TO FALSE value"
        )
        fm.assignTrueValue(target)
    }
}

class CobolConditionDelegate(
    private val target: CobolItem,
    private val matchers: List<ConditionMatcher>,
    private val falseMatcher: ConditionMatcher? = null,
) : ReadWriteProperty<Any?, Boolean> {
    init {
        require(matchers.isNotEmpty()) { "Level-88 condition requires at least one value" }
    }

    override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean =
        matchers.any { it.matches(target) }

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
        assignConditionValue(
            target, matchers, falseMatcher, value, "Level-88 condition '${property.name}'",
        )
    }
}

class CobolTableCondition(
    private val target: CobolTable<*>,
    private val matchers: List<ConditionMatcher>,
    private val falseMatcher: ConditionMatcher? = null,
) : ReadOnlyProperty<Any?, CobolTableCondition> {
    init {
        require(matchers.isNotEmpty()) { "Level-88 condition requires at least one value" }
    }

    override fun getValue(thisRef: Any?, property: KProperty<*>): CobolTableCondition = this

    operator fun get(index: Int): Boolean {
        val element = target[index]
        return matchers.any { it.matches(element) }
    }

    operator fun get(index: CobolField): Boolean = get(index.intValue())

    operator fun get(index: CobolIndex): Boolean = get(index.value)

    operator fun get(index: BigDecimal): Boolean = get(index.toInt())

    operator fun set(index: Int, value: Boolean) {
        assignConditionValue(
            target[index], matchers, falseMatcher, value, "Level-88 table condition",
        )
    }

    operator fun set(index: CobolField, value: Boolean) = set(index.intValue(), value)

    operator fun set(index: CobolIndex, value: Boolean) = set(index.value, value)

    operator fun set(index: BigDecimal, value: Boolean) = set(index.toInt(), value)
}

internal fun toConditionMatcher(spec: Any): ConditionMatcher = when (spec) {
    is ConditionMatcher -> spec
    is FigurativeConstant -> ConditionMatcher.SingleFigurative(spec)
    is AllLiteral -> ConditionMatcher.SingleAll(spec)
    is String -> ConditionMatcher.SingleString(spec)
    is Number -> ConditionMatcher.SingleNumber(spec.toCobolDecimal())
    is IntRange -> ConditionMatcher.NumberRange(
        BigDecimal.valueOf(spec.first.toLong()),
        BigDecimal.valueOf(spec.last.toLong()),
    )
    is LongRange -> ConditionMatcher.NumberRange(
        BigDecimal.valueOf(spec.first),
        BigDecimal.valueOf(spec.last),
    )
    is ClosedRange<*> -> {
        val start = spec.start
        val end = spec.endInclusive
        when {
            start is String && end is String -> ConditionMatcher.StringRange(start, end)
            start is BigDecimal && end is BigDecimal -> ConditionMatcher.NumberRange(start, end)
            else -> throw IllegalArgumentException("Unsupported condition range: $spec")
        }
    }
    else -> throw IllegalArgumentException("Unsupported level-88 condition value: $spec")
}

internal fun buildCobolField(
    picture: String,
    usage: Usage,
    value: Any?,
    blankWhenZero: Boolean,
    justifiedRight: Boolean,
    signMode: SignMode,
    currencySymbol: Char = '$',
    decimalPointIsComma: Boolean = false,
): CobolField = CobolField(
    PicSpec.parse(
        picture, usage, blankWhenZero, justifiedRight, signMode,
        currencySymbol, decimalPointIsComma,
    ),
    value,
)

internal fun <T : CobolItem> buildCobolTable(
    times: Int,
    factory: () -> T,
    minTimes: Int = times,
    dependingOn: (() -> CobolField)? = null,
): CobolTable<T> {
    require(times > 0) { "OCCURS count must be positive: $times" }
    return CobolTable(
        elements = List(times) { factory() },
        minSize = minTimes,
        dependingOn = dependingOn,
    )
}

class CobolRenamesGroup(
    private val owner: CobolGroup,
    private val from: CobolItem,
    private val thru: CobolItem,
) : CobolItem() {
    private var resolvedByteLength: Int = -1

    override val byteLength: Int
        get() {
            if (resolvedByteLength < 0) owner.ensureBound()
            return resolvedByteLength
        }

    override fun bind(encoding: CobolEncoding) {
        owner.bind(encoding)
    }

    internal fun bindFromTargets(buffer: ByteArray, encoding: CobolEncoding) {
        val start = from.absoluteOffset
        val end = thru.absoluteOffset + thru.maxByteLength
        require(thru.absoluteOffset >= start && end > start) {
            "RENAMES '$cobolName' THRU range is invalid: " +
                "start=$start, thruStart=${thru.absoluteOffset}, end=$end"
        }
        this.buffer = buffer
        this.absoluteOffset = start
        this.encoding = encoding
        this.resolvedByteLength = end - start
        this.bound = true
    }

    override fun applyInitialValues() {}

    override fun initializeDefault() {
        assignFigurative(FigurativeConstant.SPACES)
    }

    override fun initializeReplacing(
        replacements: Map<InitializeCategory, Any>,
        assign: (CobolField, Any) -> Unit,
    ) {
        val replacement = replacements[InitializeCategory.ALPHANUMERIC] ?: return
        when (replacement) {
            is FigurativeConstant -> assignFigurative(replacement)
            is AllLiteral -> assignAll(replacement)
            is String -> assignString(replacement)
            is Number -> assignString(replacement.toCobolDecimal().toPlainString())
            is CobolItem -> {
                replacement.ensureBound()
                writeRawBytes(
                    replacement.buffer,
                    replacement.absoluteOffset,
                    replacement.byteLength,
                )
            }
        }
    }
}

open class CobolGroup : CobolItem() {
    internal var initialValue: Any? = null
    private val children = mutableListOf<ChildEntry>()
    private val renamesViews = mutableListOf<CobolRenamesGroup>()
    private var cursor: Int = 0
    private var maxEnd: Int = 0
    private var variableLength: Boolean = false

    private data class ChildEntry(val item: CobolItem, val isRedefines: Boolean)

    override val maxByteLength: Int
        get() = maxEnd

    override val hasVariableLength: Boolean
        get() = variableLength

    override val byteLength: Int
        get() {
            if (!variableLength) return maxEnd
            var end = 0
            for (entry in children) {
                val childEnd = entry.item.localOffset + entry.item.byteLength
                if (childEnd > end) end = childEnd
            }
            return end
        }

    override val receivingByteLength: Int
        get() {
            if (!variableLength) return maxEnd
            ensureBound()
            val deps = mutableListOf<CobolField>()
            collectDependingOnFields(deps)
            val containsOwnDep = deps.any { dep ->
                dep.ensureBound()
                dep.buffer === buffer
                    && dep.absoluteOffset >= absoluteOffset
                    && dep.absoluteOffset + dep.maxByteLength <= absoluteOffset + maxEnd
            }
            return if (containsOwnDep) maxEnd else byteLength
        }

    override fun collectDependingOnFields(out: MutableList<CobolField>) {
        if (!variableLength) return
        for (entry in children) {
            entry.item.collectDependingOnFields(out)
        }
    }

    protected fun pic(
        picture: String,
        usage: Usage = Usage.DISPLAY,
        value: Any? = null,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): ItemDelegateProvider<CobolField> {
        val field = buildCobolField(
            picture, usage, value, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        registerSequential(field)
        return ItemDelegateProvider(field)
    }

    protected fun filler(
        picture: String,
        usage: Usage = Usage.DISPLAY,
        value: Any? = null,
        blankWhenZero: Boolean = false,
        justifiedRight: Boolean = false,
        signMode: SignMode = SignMode.TRAILING,
        currencySymbol: Char = '$',
        decimalPointIsComma: Boolean = false,
    ): CobolField {
        val field = buildCobolField(
            picture, usage, value, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        field.cobolName = "FILLER"
        field.isFiller = true
        registerSequential(field)
        return field
    }

    protected fun <T : CobolGroup> group(
        factory: () -> T,
        value: Any? = null,
    ): ItemDelegateProvider<T> {
        val child = factory()
        child.initialValue = value
        registerSequential(child)
        return ItemDelegateProvider(child)
    }

    protected fun <T : CobolGroup> redefines(
        target: CobolItem,
        factory: () -> T,
    ): ItemDelegateProvider<T> {
        val child = factory()
        registerRedefines(target, child)
        return ItemDelegateProvider(child)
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
    ): ItemDelegateProvider<CobolField> {
        val field = buildCobolField(
            picture, usage, value, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        registerRedefines(target, field)
        return ItemDelegateProvider(field)
    }

    protected fun <T : CobolItem> occurs(
        times: Int,
        factory: () -> T,
    ): ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(times, factory)
        registerSequential(table)
        return ItemDelegateProvider(table)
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
    ): ItemDelegateProvider<CobolTable<CobolField>> {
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
    ): ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(
            times = times.last,
            factory = factory,
            minTimes = times.first,
            dependingOn = dependingOn,
        )
        registerSequential(table)
        return ItemDelegateProvider(table)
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
    ): ItemDelegateProvider<CobolTable<CobolField>> {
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
    ): ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(times, factory)
        registerRedefines(target, table)
        return ItemDelegateProvider(table)
    }

    protected fun <T : CobolItem> redefinesOccurs(
        target: CobolItem,
        times: IntRange,
        dependingOn: () -> CobolField,
        factory: () -> T,
    ): ItemDelegateProvider<CobolTable<T>> {
        val table = buildCobolTable(
            times = times.last,
            factory = factory,
            minTimes = times.first,
            dependingOn = dependingOn,
        )
        registerRedefines(target, table)
        return ItemDelegateProvider(table)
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
    ): ItemDelegateProvider<CobolTable<CobolField>> {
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
    ): ItemDelegateProvider<CobolTable<CobolField>> {
        val spec = PicSpec.parse(
            picture, usage, blankWhenZero, justifiedRight, signMode,
            currencySymbol, decimalPointIsComma,
        )
        return redefinesOccurs(target, times) { CobolField(spec, value) }
    }

    protected fun <T : CobolItem> renames(target: T): ReadOnlyProperty<Any?, T> =
        ReadOnlyProperty { _, _ -> target }

    protected fun renames(
        from: CobolItem,
        thru: CobolItem,
    ): ItemDelegateProvider<CobolRenamesGroup> {
        val view = CobolRenamesGroup(this, from, thru)
        renamesViews.add(view)
        return ItemDelegateProvider(view)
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

    protected fun cobolIndex(): IndexDelegateProvider = IndexDelegateProvider(CobolIndex())

    class IndexDelegateProvider(private val index: CobolIndex) {
        operator fun provideDelegate(
            thisRef: Any?,
            property: KProperty<*>,
        ): ReadOnlyProperty<Any?, CobolIndex> {
            index.cobolName = property.name
            return ReadOnlyProperty { _, _ -> index }
        }
    }

    internal fun registerSequential(item: CobolItem) {
        item.localOffset = cursor
        cursor += item.maxByteLength
        if (cursor > maxEnd) maxEnd = cursor
        if (item.hasVariableLength) variableLength = true
        children.add(ChildEntry(item, isRedefines = false))
    }

    internal fun registerRedefines(target: CobolItem, item: CobolItem) {
        item.localOffset = target.localOffset
        val end = item.localOffset + item.maxByteLength
        if (end > maxEnd) maxEnd = end
        if (item.hasVariableLength) variableLength = true
        children.add(ChildEntry(item, isRedefines = true))
    }

    override fun bindChildren(buffer: ByteArray, baseOffset: Int, encoding: CobolEncoding) {
        for (entry in children) {
            entry.item.bindTo(buffer, baseOffset, encoding)
        }
        for (view in renamesViews) {
            view.bindFromTargets(buffer, encoding)
        }
    }

    override fun applyInitialValues() {
        val init = initialValue
        if (init != null) {
            when (init) {
                is FigurativeConstant -> assignFigurative(init)
                is AllLiteral -> assignAll(init)
                is String -> assignString(init)
                is Number -> assignString(init.toCobolDecimal().toPlainString())
                else -> throw IllegalArgumentException("Unsupported group initial value: $init")
            }
            return
        }
        for (entry in children) {
            if (!entry.isRedefines) {
                entry.item.applyInitialValues()
            }
        }
    }

    override fun initializeDefault() {
        for (entry in children) {
            if (!entry.isRedefines && !entry.item.isFiller) {
                entry.item.initializeDefault()
            }
        }
    }

    override fun initializeReplacing(
        replacements: Map<InitializeCategory, Any>,
        assign: (CobolField, Any) -> Unit,
    ) {
        for (entry in children) {
            if (!entry.isRedefines && !entry.item.isFiller) {
                entry.item.initializeReplacing(replacements, assign)
            }
        }
    }

    class ItemDelegateProvider<T : CobolItem>(private val item: T) {
        operator fun provideDelegate(
            thisRef: Any?,
            property: KProperty<*>,
        ): ReadOnlyProperty<Any?, T> {
            item.cobolName = property.name
            return ReadOnlyProperty { _, _ -> item }
        }
    }
}
