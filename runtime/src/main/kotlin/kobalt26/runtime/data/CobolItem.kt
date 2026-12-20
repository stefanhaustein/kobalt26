package kobalt26.runtime.data

import kobalt26.runtime.encoding.CobolEncoding

enum class FigurativeConstant {
    SPACES,
    ZEROS,
    LOW_VALUES,
    HIGH_VALUES,
}

val SPACES: FigurativeConstant = FigurativeConstant.SPACES
val ZEROS: FigurativeConstant = FigurativeConstant.ZEROS
val ZERO: FigurativeConstant = FigurativeConstant.ZEROS
val LOW_VALUES: FigurativeConstant = FigurativeConstant.LOW_VALUES
val HIGH_VALUES: FigurativeConstant = FigurativeConstant.HIGH_VALUES

abstract class CobolItem {
    var cobolName: String = ""
        internal set

    var localOffset: Int = 0
        internal set

    abstract val byteLength: Int

    internal var bound: Boolean = false
    internal lateinit var buffer: ByteArray
    internal var absoluteOffset: Int = 0
    internal var encoding: CobolEncoding = CobolEncoding.ASCII_IBM

    internal abstract fun bindTo(buffer: ByteArray, baseOffset: Int, encoding: CobolEncoding)

    internal abstract fun applyInitialValues()

    internal abstract fun initializeDefault()

    open fun bind(encoding: CobolEncoding = CobolEncoding.ASCII_IBM) {
        val backing = ByteArray(byteLength) { encoding.spaceByte }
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

    fun writeRawBytes(source: ByteArray, srcOffset: Int = 0, srcLength: Int = source.size - srcOffset) {
        ensureBound()
        val copyLen = minOf(srcLength, byteLength)
        System.arraycopy(source, srcOffset, buffer, absoluteOffset, copyLen)
        if (copyLen < byteLength) {
            buffer.fill(encoding.spaceByte, absoluteOffset + copyLen, absoluteOffset + byteLength)
        }
    }

    fun fillByte(byte: Byte) {
        ensureBound()
        buffer.fill(byte, absoluteOffset, absoluteOffset + byteLength)
    }

    open fun displayString(): String {
        ensureBound()
        return encoding.decode(buffer, absoluteOffset, byteLength)
    }
}
