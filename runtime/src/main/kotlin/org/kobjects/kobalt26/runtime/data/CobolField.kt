package org.kobjects.kobalt26.runtime.data

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

class CobolField(
    val pic: PicSpec,
    internal val initialValue: Any? = null,
) : CobolItem(), CobolVaryingTarget {

    override val byteLength: Int = pic.byteLength

    override fun applyInitialValues() {
        val init = initialValue ?: return
        when (init) {
            is FigurativeConstant -> assignFigurative(init)
            is AllLiteral -> assignAll(init)
            is String -> if (pic.isNumeric) assignString(init) else writeEncoded(init)
            is Number -> assignDecimal(init.toCobolDecimal())
            else -> throw IllegalArgumentException("Unsupported initial value: $init")
        }
    }

    override fun initializeDefault() {
        ensureBound()
        if (pic.isNumericOrEdited) {
            assignDecimal(BigDecimal.ZERO)
        } else {
            assignFigurative(FigurativeConstant.SPACES)
        }
    }

    override fun initializeReplacing(
        replacements: Map<InitializeCategory, Any>,
        assign: (CobolField, Any) -> Unit,
    ) {
        ensureBound()
        val category = when (pic.category) {
            PicCategory.ALPHANUMERIC -> {
                if (pic.isAlphabetic) InitializeCategory.ALPHABETIC
                else InitializeCategory.ALPHANUMERIC
            }
            PicCategory.ALPHANUMERIC_EDITED -> InitializeCategory.ALPHANUMERIC_EDITED
            PicCategory.NUMERIC -> InitializeCategory.NUMERIC
            PicCategory.NUMERIC_EDITED -> InitializeCategory.NUMERIC_EDITED
        }
        val replacement = replacements[category] ?: return
        assign(this, replacement)
    }

    fun stringValue(): String = rawText()

    fun decimal(): BigDecimal {
        ensureBound()
        require(pic.isNumeric) {
            "Field '$cobolName' (PIC ${pic.raw}) is not numeric"
        }
        return when (pic.usage) {
            Usage.DISPLAY -> readDisplayNumeric()
            Usage.COMP_3 -> readComp3()
            Usage.COMP -> readComp()
        }
    }

    fun intValue(): Int = decimal().toInt()

    fun longValue(): Long = decimal().toLong()

    fun writeAlphanumericBytes(
        source: ByteArray,
        srcOffset: Int = 0,
        srcLength: Int = source.size - srcOffset,
    ) {
        ensureBound()
        if (!pic.justifiedRight) {
            writeRawBytes(source, srcOffset, srcLength)
            return
        }
        if (srcLength >= byteLength) {
            val start = srcOffset + (srcLength - byteLength)
            System.arraycopy(source, start, buffer, absoluteOffset, byteLength)
        } else {
            val padLen = byteLength - srcLength
            buffer.fill(encoding.spaceByte, absoluteOffset, absoluteOffset + padLen)
            System.arraycopy(source, srcOffset, buffer, absoluteOffset + padLen, srcLength)
        }
    }

    override fun assignString(value: String) {
        ensureBound()
        when (pic.category) {
            PicCategory.ALPHANUMERIC -> {
                val encoded = encoding.encode(value)
                writeAlphanumericBytes(encoded, 0, encoded.size)
            }
            PicCategory.ALPHANUMERIC_EDITED -> {
                writeEncoded(pic.formatAlphanumericEdited(value))
            }
            PicCategory.NUMERIC, PicCategory.NUMERIC_EDITED -> {
                val trimmed = value.trim()
                val dec = if (trimmed.isEmpty()) BigDecimal.ZERO else BigDecimal(trimmed)
                assignDecimal(dec)
            }
        }
    }

    override fun assignFigurative(constant: FigurativeConstant) {
        ensureBound()
        if (pic.category == PicCategory.ALPHANUMERIC_EDITED) {
            val fill = figurativeFillByte(constant)
            val slashByte = encoding.encode("/")[0]
            for ((i, sym) in pic.alphaEditMask.withIndex()) {
                buffer[absoluteOffset + i] = when (sym) {
                    'B' -> encoding.spaceByte
                    '0' -> encoding.zeroByte
                    '/' -> slashByte
                    else -> fill
                }
            }
            return
        }
        if (constant == FigurativeConstant.ZEROS && pic.isNumericOrEdited) {
            assignDecimal(BigDecimal.ZERO)
            return
        }
        super.assignFigurative(constant)
    }

    override fun assignAll(all: AllLiteral) {
        ensureBound()
        val len = if (pic.isNumeric) pic.totalDigits else byteLength
        assignString(all.expandTo(len))
    }

    fun assignDecimal(
        value: BigDecimal,
        rounded: Boolean = false,
        onSizeError: (() -> Unit)? = null,
    ): Boolean {
        ensureBound()
        if (pic.isAlphanumericOrEdited) {
            assignString(value.toPlainString())
            return false
        }
        if (pic.category == PicCategory.NUMERIC_EDITED) {
            val formatted = pic.formatEdited(value, rounded, onSizeError) ?: return true
            writeEncoded(formatted)
            return false
        }

        val (unscaled, negative) = pic.scaleNumeric(value, rounded, onSizeError) ?: return true

        when (pic.usage) {
            Usage.DISPLAY -> writeDisplayNumeric(unscaled, negative)
            Usage.COMP_3 -> writeComp3(unscaled, negative)
            Usage.COMP -> writeComp(unscaled, negative)
        }
        return false
    }

    override fun displayString(): String {
        ensureBound()
        if (!pic.isNumeric) {
            return stringValue()
        }
        if (pic.usage == Usage.DISPLAY && pic.signed
            && (pic.signMode == SignMode.LEADING_SEPARATE
                || pic.signMode == SignMode.TRAILING_SEPARATE)
        ) {
            return stringValue()
        }
        val d = decimal()
        val negative = d.signum() < 0
        val displayWidth = if (pic.usage == Usage.COMP) {
            when (byteLength) {
                2 -> 5
                4 -> 10
                else -> 20
            }
        } else {
            pic.totalDigits
        }
        val digits = d.unscaledValue().abs().toString().padStart(displayWidth, '0')
        if (!pic.signed) {
            return digits
        }
        val sign = if (negative) "-" else "+"
        return when {
            pic.usage != Usage.DISPLAY -> sign + digits
            pic.signMode == SignMode.LEADING -> sign + digits
            else -> digits + sign
        }
    }

    internal fun unsignedIntegerString(minWidth: Int = pic.integerDigits): String =
        decimal().toBigInteger().abs().toString().padStart(minWidth, '0')

    internal fun compareToNonNumeric(otherBytes: ByteArray, otherOff: Int, otherLen: Int): Int {
        ensureBound()
        if (pic.usage == Usage.DISPLAY && !pic.signed) {
            return encoding.compareBytes(
                buffer, absoluteOffset, byteLength,
                otherBytes, otherOff, otherLen,
            )
        }
        val width = maxOf(pic.integerDigits - minOf(pic.decimalScale, 0), pic.totalDigits)
        val encoded = encoding.encode(unsignedIntegerString(width))
        return encoding.compareBytes(encoded, 0, encoded.size, otherBytes, otherOff, otherLen)
    }

    override operator fun compareTo(other: CobolItem): Int {
        ensureBound()
        other.ensureBound()
        val thisNum = this.pic.isNumeric
        val otherField = other as? CobolField
        val otherNum = otherField != null && otherField.pic.isNumeric
        if (thisNum && otherNum) {
            return this.decimal().compareTo(otherField.decimal())
        }
        if (thisNum) {
            return compareToNonNumeric(other.buffer, other.absoluteOffset, other.byteLength)
        }
        if (otherNum) {
            return -otherField.compareToNonNumeric(buffer, absoluteOffset, byteLength)
        }
        return encoding.compareBytes(
            buffer, absoluteOffset, byteLength,
            other.buffer, other.absoluteOffset, other.byteLength,
        )
    }

    override operator fun compareTo(other: String): Int {
        ensureBound()
        if (pic.isNumeric) {
            val encoded = encoding.encode(other)
            return compareToNonNumeric(encoded, 0, encoded.size)
        }
        return super.compareTo(other)
    }

    override operator fun compareTo(other: Number): Int =
        if (pic.isNumeric) {
            decimal().compareTo(other.toCobolDecimal())
        } else {
            super.compareTo(other)
        }

    operator fun compareTo(other: CobolIndex): Int =
        decimal().compareTo(BigDecimal.valueOf(other.value.toLong()))

    override operator fun compareTo(other: FigurativeConstant): Int {
        ensureBound()
        if (other == FigurativeConstant.ZEROS && pic.isNumeric) {
            return decimal().compareTo(BigDecimal.ZERO)
        }
        return super.compareTo(other)
    }

    fun isEqualTo(other: CobolIndex): Boolean = compareTo(other) == 0

    override fun isNumeric(): Boolean {
        ensureBound()
        if (!pic.isNumeric) return super.isNumeric()
        return when (pic.usage) {
            Usage.COMP -> true
            Usage.COMP_3 -> isValidComp3()
            Usage.DISPLAY -> isValidDisplayNumeric()
        }
    }

    private fun isValidDisplayNumeric(): Boolean {
        if (!pic.signed) return super.isNumeric()
        return when (pic.signMode) {
            SignMode.TRAILING -> {
                (0 until pic.totalDigits - 1).all {
                    encoding.isUnsignedDigit(buffer[absoluteOffset + it])
                } && encoding.isSignedDigit(buffer[absoluteOffset + pic.totalDigits - 1])
            }
            SignMode.LEADING -> {
                encoding.isSignedDigit(buffer[absoluteOffset]) && (1 until pic.totalDigits).all {
                    encoding.isUnsignedDigit(buffer[absoluteOffset + it])
                }
            }
            SignMode.TRAILING_SEPARATE -> {
                val sign = buffer[absoluteOffset + pic.totalDigits]
                (sign == encoding.plusByte || sign == encoding.minusByte)
                    && (0 until pic.totalDigits).all {
                        encoding.isUnsignedDigit(buffer[absoluteOffset + it])
                    }
            }
            SignMode.LEADING_SEPARATE -> {
                val sign = buffer[absoluteOffset]
                (sign == encoding.plusByte || sign == encoding.minusByte)
                    && (0 until pic.totalDigits).all {
                        encoding.isUnsignedDigit(buffer[absoluteOffset + 1 + it])
                    }
            }
        }
    }

    private fun isValidComp3(): Boolean {
        for (b in 0 until byteLength - 1) {
            val raw = buffer[absoluteOffset + b].toInt() and 0xFF
            if (((raw ushr 4) and 0x0F) !in 0..9 || (raw and 0x0F) !in 0..9) return false
        }
        val last = buffer[absoluteOffset + byteLength - 1].toInt() and 0xFF
        val lastDigit = (last ushr 4) and 0x0F
        val signNibble = last and 0x0F
        if (lastDigit !in 0..9) return false
        return if (pic.signed) signNibble in 0x0A..0x0F else signNibble == 0x0F
    }

    operator fun plus(other: CobolField): BigDecimal = decimal().add(other.decimal())
    operator fun plus(other: Number): BigDecimal = decimal().add(other.toCobolDecimal())

    operator fun minus(other: CobolField): BigDecimal = decimal().subtract(other.decimal())
    operator fun minus(other: Number): BigDecimal = decimal().subtract(other.toCobolDecimal())

    operator fun times(other: CobolField): BigDecimal = decimal().multiply(other.decimal())
    operator fun times(other: Number): BigDecimal = decimal().multiply(other.toCobolDecimal())

    operator fun div(other: CobolField): BigDecimal =
        decimal().divide(other.decimal(), INTERMEDIATE_DIVIDE_SCALE, RoundingMode.HALF_UP)

    operator fun div(other: Number): BigDecimal =
        decimal().divide(other.toCobolDecimal(), INTERMEDIATE_DIVIDE_SCALE, RoundingMode.HALF_UP)

    private fun writeDisplayNumeric(unscaled: BigInteger, negative: Boolean) {
        val digits = unscaled.toString().padStart(pic.totalDigits, '0')
        if (!pic.signed) {
            for (i in 0 until pic.totalDigits) {
                buffer[absoluteOffset + i] = encoding.encodeUnsignedDigit(digits[i] - '0')
            }
            return
        }
        when (pic.signMode) {
            SignMode.TRAILING -> {
                for (i in 0 until pic.totalDigits - 1) {
                    buffer[absoluteOffset + i] = encoding.encodeUnsignedDigit(digits[i] - '0')
                }
                val lastDigit = digits[pic.totalDigits - 1] - '0'
                buffer[absoluteOffset + pic.totalDigits - 1] =
                    encoding.encodeSignedDigit(lastDigit, negative)
            }
            SignMode.LEADING -> {
                val firstDigit = digits[0] - '0'
                buffer[absoluteOffset] = encoding.encodeSignedDigit(firstDigit, negative)
                for (i in 1 until pic.totalDigits) {
                    buffer[absoluteOffset + i] = encoding.encodeUnsignedDigit(digits[i] - '0')
                }
            }
            SignMode.TRAILING_SEPARATE -> {
                for (i in 0 until pic.totalDigits) {
                    buffer[absoluteOffset + i] = encoding.encodeUnsignedDigit(digits[i] - '0')
                }
                buffer[absoluteOffset + pic.totalDigits] =
                    if (negative) encoding.minusByte else encoding.plusByte
            }
            SignMode.LEADING_SEPARATE -> {
                buffer[absoluteOffset] = if (negative) encoding.minusByte else encoding.plusByte
                for (i in 0 until pic.totalDigits) {
                    buffer[absoluteOffset + 1 + i] = encoding.encodeUnsignedDigit(digits[i] - '0')
                }
            }
        }
    }

    private fun readDisplayNumeric(): BigDecimal {
        val sb = StringBuilder(pic.totalDigits)
        var negative = false
        if (!pic.signed) {
            for (i in 0 until pic.totalDigits) {
                sb.append(encoding.decodeUnsignedDigit(buffer[absoluteOffset + i]))
            }
        } else {
            when (pic.signMode) {
                SignMode.TRAILING -> {
                    for (i in 0 until pic.totalDigits - 1) {
                        sb.append(encoding.decodeUnsignedDigit(buffer[absoluteOffset + i]))
                    }
                    val lastByte = buffer[absoluteOffset + pic.totalDigits - 1]
                    val (lastDigit, neg) = encoding.decodeSignedDigit(lastByte)
                    sb.append(lastDigit)
                    negative = neg
                }
                SignMode.LEADING -> {
                    val (firstDigit, neg) = encoding.decodeSignedDigit(buffer[absoluteOffset])
                    sb.append(firstDigit)
                    negative = neg
                    for (i in 1 until pic.totalDigits) {
                        sb.append(encoding.decodeUnsignedDigit(buffer[absoluteOffset + i]))
                    }
                }
                SignMode.TRAILING_SEPARATE -> {
                    for (i in 0 until pic.totalDigits) {
                        sb.append(encoding.decodeUnsignedDigit(buffer[absoluteOffset + i]))
                    }
                    negative = decodeSeparateSign(buffer[absoluteOffset + pic.totalDigits])
                }
                SignMode.LEADING_SEPARATE -> {
                    negative = decodeSeparateSign(buffer[absoluteOffset])
                    for (i in 0 until pic.totalDigits) {
                        sb.append(encoding.decodeUnsignedDigit(buffer[absoluteOffset + 1 + i]))
                    }
                }
            }
        }
        var unscaled = BigInteger(sb.toString())
        if (negative && unscaled != BigInteger.ZERO) {
            unscaled = unscaled.negate()
        }
        return BigDecimal(unscaled, pic.decimalScale)
    }

    private fun decodeSeparateSign(byte: Byte): Boolean = when (byte) {
        encoding.minusByte -> true
        encoding.plusByte -> false
        else -> {
            val hex = (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
            throw IllegalArgumentException("Invalid separate sign byte 0x$hex in '$cobolName'")
        }
    }

    private fun writeComp3(unscaled: BigInteger, negative: Boolean) {
        val digitNibbles = byteLength * 2 - 1
        val digits = unscaled.toString().padStart(digitNibbles, '0')
        val signNibble = when {
            !pic.signed -> 0x0F
            negative -> 0x0D
            else -> 0x0C
        }
        for (b in 0 until byteLength - 1) {
            val hi = digits[b * 2] - '0'
            val lo = digits[b * 2 + 1] - '0'
            buffer[absoluteOffset + b] = ((hi shl 4) or lo).toByte()
        }
        val lastDigit = digits[digitNibbles - 1] - '0'
        buffer[absoluteOffset + byteLength - 1] = ((lastDigit shl 4) or signNibble).toByte()
    }

    private fun readComp3(): BigDecimal {
        val sb = StringBuilder(byteLength * 2)
        for (b in 0 until byteLength - 1) {
            val raw = buffer[absoluteOffset + b].toInt() and 0xFF
            val hi = (raw ushr 4) and 0x0F
            val lo = raw and 0x0F
            require(hi in 0..9 && lo in 0..9) {
                "Invalid COMP-3 byte 0x${raw.toString(16).padStart(2, '0')} in '$cobolName'"
            }
            sb.append(hi).append(lo)
        }
        val last = buffer[absoluteOffset + byteLength - 1].toInt() and 0xFF
        val lastDigit = (last ushr 4) and 0x0F
        val signNibble = last and 0x0F
        require(lastDigit in 0..9) {
            "Invalid COMP-3 last digit in '$cobolName'"
        }
        sb.append(lastDigit)
        val negative = when (signNibble) {
            0x0D, 0x0B -> true
            0x0C, 0x0F, 0x0A, 0x0E -> false
            else -> throw IllegalArgumentException(
                "Invalid COMP-3 sign nibble 0x${signNibble.toString(16)} in '$cobolName'"
            )
        }
        var unscaled = BigInteger(sb.toString())
        if (negative && unscaled != BigInteger.ZERO) {
            unscaled = unscaled.negate()
        }
        return BigDecimal(unscaled, pic.decimalScale)
    }

    private fun writeComp(unscaled: BigInteger, negative: Boolean) {
        val raw = if (negative) -unscaled.toLong() else unscaled.toLong()
        for (i in 0 until byteLength) {
            val shift = (byteLength - 1 - i) * 8
            buffer[absoluteOffset + i] = ((raw ushr shift) and 0xFF).toByte()
        }
    }

    private fun readComp(): BigDecimal {
        var raw = 0L
        for (i in 0 until byteLength) {
            val b = buffer[absoluteOffset + i].toLong() and 0xFFL
            raw = (raw shl 8) or b
        }
        if (pic.signed) {
            val signBit = 1L shl (byteLength * 8 - 1)
            if ((raw and signBit) != 0L) {
                val mask = if (byteLength == 8) -1L else (1L shl (byteLength * 8)) - 1L
                raw = raw or mask.inv()
            }
        }
        return BigDecimal.valueOf(raw, pic.decimalScale)
    }
}

internal const val INTERMEDIATE_DIVIDE_SCALE = 18

internal fun Number.toCobolDecimal(): BigDecimal = when (this) {
    is BigDecimal -> this
    is Int -> BigDecimal.valueOf(this.toLong())
    is Long -> BigDecimal.valueOf(this)
    is Short -> BigDecimal.valueOf(this.toLong())
    is Byte -> BigDecimal.valueOf(this.toLong())
    is Double -> BigDecimal.valueOf(this)
    is Float -> BigDecimal.valueOf(this.toDouble())
    else -> BigDecimal(this.toString())
}
