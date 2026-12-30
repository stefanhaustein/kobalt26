package org.kobjects.kobalt26.runtime.data

import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import java.math.BigDecimal

enum class InitializeCategory {
    ALPHABETIC,
    ALPHANUMERIC,
    NUMERIC,
    ALPHANUMERIC_EDITED,
    NUMERIC_EDITED,
}

enum class FigurativeConstant {
    SPACES,
    ZEROS,
    QUOTES,
    LOW_VALUES,
    HIGH_VALUES,
    ;

    operator fun compareTo(other: CobolItem): Int = -other.compareTo(this)

    fun isEqualTo(other: CobolItem): Boolean = other.isEqualTo(this)
}

val SPACES: FigurativeConstant = FigurativeConstant.SPACES
val ZEROS: FigurativeConstant = FigurativeConstant.ZEROS
val ZERO: FigurativeConstant = FigurativeConstant.ZEROS
val QUOTES: FigurativeConstant = FigurativeConstant.QUOTES
val QUOTE: FigurativeConstant = FigurativeConstant.QUOTES
val LOW_VALUES: FigurativeConstant = FigurativeConstant.LOW_VALUES
val HIGH_VALUES: FigurativeConstant = FigurativeConstant.HIGH_VALUES

data class AllLiteral(val pattern: String) {
    init {
        require(pattern.isNotEmpty()) { "ALL literal cannot be empty" }
    }

    fun expandTo(length: Int): String {
        if (length <= 0) return ""
        val sb = StringBuilder(length)
        while (sb.length < length) {
            val remaining = length - sb.length
            if (remaining >= pattern.length) {
                sb.append(pattern)
            } else {
                sb.append(pattern, 0, remaining)
            }
        }
        return sb.toString()
    }

    operator fun compareTo(other: CobolItem): Int = -other.compareTo(this)

    fun isEqualTo(other: CobolItem): Boolean = other.isEqualTo(this)
}

fun allOf(pattern: String): AllLiteral = AllLiteral(pattern)

abstract class CobolItem : Comparable<CobolItem> {
    var cobolName: String = ""
        internal set

    var localOffset: Int = 0
        internal set

    internal var isFiller: Boolean = false

    abstract val byteLength: Int

    open val maxByteLength: Int
        get() = byteLength

    internal open val hasVariableLength: Boolean
        get() = false

    internal open val receivingByteLength: Int
        get() = byteLength

    internal open fun collectDependingOnFields(out: MutableList<CobolField>) {}

    internal var bound: Boolean = false
    internal lateinit var buffer: ByteArray
    internal var absoluteOffset: Int = 0
    internal var encoding: CobolEncoding = CobolEncoding.ASCII_IBM

    internal fun bindTo(buffer: ByteArray, baseOffset: Int, encoding: CobolEncoding) {
        this.buffer = buffer
        this.absoluteOffset = baseOffset + localOffset
        this.encoding = encoding
        this.bound = true
        bindChildren(buffer, this.absoluteOffset, encoding)
    }

    protected open fun bindChildren(buffer: ByteArray, baseOffset: Int, encoding: CobolEncoding) {}

    internal abstract fun applyInitialValues()

    internal abstract fun initializeDefault()

    internal abstract fun initializeReplacing(
        replacements: Map<InitializeCategory, Any>,
        assign: (CobolField, Any) -> Unit,
    )

    open fun bind(encoding: CobolEncoding = CobolEncoding.ASCII_IBM) {
        val backing = ByteArray(maxByteLength) { encoding.spaceByte }
        bindTo(backing, 0, encoding)
        applyInitialValues()
    }

    internal fun ensureBound() {
        if (!bound) {
            bind()
        }
    }

    fun rawBytes(): ByteArray {
        ensureBound()
        return buffer.copyOfRange(absoluteOffset, absoluteOffset + byteLength)
    }

    fun writeRawBytes(
        source: ByteArray,
        srcOffset: Int = 0,
        srcLength: Int = source.size - srcOffset,
    ) {
        ensureBound()
        val targetLen = receivingByteLength
        val copyLen = minOf(srcLength, targetLen)
        if (copyLen > 0) {
            System.arraycopy(source, srcOffset, buffer, absoluteOffset, copyLen)
        }
        if (copyLen < targetLen) {
            buffer.fill(encoding.spaceByte, absoluteOffset + copyLen, absoluteOffset + targetLen)
        }
    }

    fun writeEncoded(text: String) {
        ensureBound()
        val encoded = encoding.encode(text)
        writeRawBytes(encoded, 0, encoded.size)
    }

    fun fillByte(byte: Byte) {
        ensureBound()
        val targetLen = receivingByteLength
        if (targetLen > 0) {
            buffer.fill(byte, absoluteOffset, absoluteOffset + targetLen)
        }
    }

    fun fillAll(all: AllLiteral) {
        ensureBound()
        writeEncoded(all.expandTo(receivingByteLength))
    }

    open fun assignString(value: String) {
        writeEncoded(value)
    }

    open fun assignFigurative(constant: FigurativeConstant) {
        ensureBound()
        fillByte(figurativeFillByte(constant))
    }

    open fun assignAll(all: AllLiteral) {
        fillAll(all)
    }

    fun rawText(): String {
        ensureBound()
        return encoding.decode(buffer, absoluteOffset, byteLength)
    }

    open fun displayString(): String = rawText()

    override operator fun compareTo(other: CobolItem): Int {
        ensureBound()
        other.ensureBound()
        if (other is CobolField && other.pic.isNumeric) {
            return -other.compareToNonNumeric(buffer, absoluteOffset, byteLength)
        }
        return encoding.compareBytes(
            buffer, absoluteOffset, byteLength,
            other.buffer, other.absoluteOffset, other.byteLength,
        )
    }

    open operator fun compareTo(other: String): Int {
        ensureBound()
        val encoded = encoding.encode(other)
        return encoding.compareBytes(buffer, absoluteOffset, byteLength, encoded, 0, encoded.size)
    }

    open operator fun compareTo(other: Number): Int {
        val str = if (other is BigDecimal) other.toPlainString() else other.toString()
        return compareTo(str)
    }

    open operator fun compareTo(other: FigurativeConstant): Int {
        ensureBound()
        val fill = figurativeFillByte(other)
        val expected = ByteArray(byteLength) { fill }
        return encoding.compareBytes(buffer, absoluteOffset, byteLength, expected, 0, expected.size)
    }

    open operator fun compareTo(other: AllLiteral): Int {
        ensureBound()
        val expected = encoding.encode(other.expandTo(byteLength))
        return encoding.compareBytes(buffer, absoluteOffset, byteLength, expected, 0, expected.size)
    }

    protected fun figurativeFillByte(constant: FigurativeConstant): Byte =
        encoding.fillByte(constant)

    open fun isEqualTo(other: CobolItem): Boolean = compareTo(other) == 0

    open fun isEqualTo(other: String): Boolean = compareTo(other) == 0

    open fun isEqualTo(other: Number): Boolean = compareTo(other) == 0

    open fun isEqualTo(other: FigurativeConstant): Boolean = compareTo(other) == 0

    open fun isEqualTo(other: AllLiteral): Boolean = compareTo(other) == 0

    open fun isNumeric(): Boolean {
        ensureBound()
        if (byteLength == 0) return false
        for (i in 0 until byteLength) {
            if (!encoding.isUnsignedDigit(buffer[absoluteOffset + i])) return false
        }
        return true
    }

    fun isAlphabetic(): Boolean {
        val text = rawText()
        return text.isNotEmpty() && text.all { it in 'A'..'Z' || it in 'a'..'z' || it == ' ' }
    }

    fun isAlphabeticLower(): Boolean {
        val text = rawText()
        return text.isNotEmpty() && text.all { it in 'a'..'z' || it == ' ' }
    }

    fun isAlphabeticUpper(): Boolean {
        val text = rawText()
        return text.isNotEmpty() && text.all { it in 'A'..'Z' || it == ' ' }
    }

    fun isInClass(allowed: BooleanArray): Boolean {
        ensureBound()
        if (byteLength == 0) return false
        for (i in 0 until byteLength) {
            if (!allowed[buffer[absoluteOffset + i].toInt() and 0xFF]) return false
        }
        return true
    }

    fun slice(start: Int, length: Int? = null): CobolField {
        ensureBound()
        require(start >= 1 && start <= byteLength) {
            "Reference modification start $start out of bounds 1..$byteLength for '$cobolName'"
        }
        val sliceLen = length ?: (byteLength - start + 1)
        require(sliceLen >= 1 && start - 1 + sliceLen <= byteLength) {
            "Reference modification ($start:$sliceLen) exceeds length $byteLength for '$cobolName'"
        }
        val view = CobolField(PicSpec.parse("X($sliceLen)"))
        view.cobolName = "$cobolName($start:$sliceLen)"
        view.bindTo(buffer, absoluteOffset + (start - 1), encoding)
        return view
    }

    fun slice(start: Any, length: Any? = null): CobolField =
        slice(toSliceInt(start), length?.let(::toSliceInt))

    private fun toSliceInt(value: Any): Int = when (value) {
        is Number -> value.toInt()
        is CobolField -> value.intValue()
        is CobolIndex -> value.value
        else -> throw IllegalArgumentException("Unsupported reference modification operand: $value")
    }
}
