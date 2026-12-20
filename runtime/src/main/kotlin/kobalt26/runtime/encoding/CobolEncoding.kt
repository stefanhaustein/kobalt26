package kobalt26.runtime.encoding

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

enum class ZonedSignConvention {
    EBCDIC,
    ASCII_IBM,
    ASCII_MF,
}

class CobolEncoding(
    val charset: Charset,
    val zonedSign: ZonedSignConvention = defaultZonedSign(charset),
    val collatingOrder: ((Byte) -> Int)? = null,
) {
    val spaceByte: Byte = " ".toByteArray(charset)[0]
    val zeroByte: Byte = "0".toByteArray(charset)[0]
    val quoteByte: Byte = "\"".toByteArray(charset)[0]

    fun encode(text: String): ByteArray = text.toByteArray(charset)

    fun decode(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, charset)

    fun encodeUnsignedDigit(digit: Int): Byte {
        require(digit in 0..9) { "Digit out of range: $digit" }
        return when (zonedSign) {
            ZonedSignConvention.EBCDIC -> (0xF0 or digit).toByte()
            ZonedSignConvention.ASCII_IBM, ZonedSignConvention.ASCII_MF -> (0x30 + digit).toByte()
        }
    }

    fun encodeSignedDigit(digit: Int, negative: Boolean): Byte {
        require(digit in 0..9) { "Digit out of range: $digit" }
        return when (zonedSign) {
            ZonedSignConvention.EBCDIC -> {
                val zone = if (negative) 0xD0 else 0xC0
                (zone or digit).toByte()
            }
            ZonedSignConvention.ASCII_IBM -> {
                val ch = if (negative) {
                    if (digit == 0) '}' else ('J'.code + digit - 1).toChar()
                } else {
                    if (digit == 0) '{' else ('A'.code + digit - 1).toChar()
                }
                ch.code.toByte()
            }
            ZonedSignConvention.ASCII_MF -> {
                if (negative) (0x70 + digit).toByte() else (0x30 + digit).toByte()
            }
        }
    }

    fun decodeUnsignedDigit(byte: Byte): Int {
        val u = byte.toInt() and 0xFF
        val d = when (zonedSign) {
            ZonedSignConvention.EBCDIC -> {
                if ((u and 0xF0) == 0xF0) u and 0x0F else -1
            }
            ZonedSignConvention.ASCII_IBM, ZonedSignConvention.ASCII_MF -> {
                if (u in 0x30..0x39) u - 0x30 else -1
            }
        }
        require(d in 0..9) {
            "Invalid unsigned zoned digit byte: 0x${u.toString(16).padStart(2, '0')}"
        }
        return d
    }

    fun decodeSignedDigit(byte: Byte): Pair<Int, Boolean> {
        val u = byte.toInt() and 0xFF
        return when (zonedSign) {
            ZonedSignConvention.EBCDIC -> {
                val zone = u and 0xF0
                val digit = u and 0x0F
                require(digit in 0..9) {
                    "Invalid EBCDIC zoned digit byte: 0x${u.toString(16).padStart(2, '0')}"
                }
                when (zone) {
                    0xD0 -> digit to true
                    0xC0, 0xF0, 0xA0, 0xE0 -> digit to false
                    else -> throw IllegalArgumentException(
                        "Invalid EBCDIC zoned sign nibble: 0x${u.toString(16).padStart(2, '0')}"
                    )
                }
            }
            ZonedSignConvention.ASCII_IBM -> {
                val ch = u.toChar()
                when (ch) {
                    in '0'..'9' -> (ch - '0') to false
                    '{' -> 0 to false
                    in 'A'..'I' -> (ch - 'A' + 1) to false
                    '}' -> 0 to true
                    in 'J'..'R' -> (ch - 'J' + 1) to true
                    else -> throw IllegalArgumentException(
                        "Invalid ASCII IBM zoned digit byte: 0x${u.toString(16).padStart(2, '0')}"
                    )
                }
            }
            ZonedSignConvention.ASCII_MF -> {
                when (u) {
                    in 0x30..0x39 -> (u - 0x30) to false
                    in 0x70..0x79 -> (u - 0x70) to true
                    else -> throw IllegalArgumentException(
                        "Invalid ASCII MF zoned digit byte: 0x${u.toString(16).padStart(2, '0')}"
                    )
                }
            }
        }
    }

    fun compareBytes(
        a: ByteArray,
        aOffset: Int,
        aLength: Int,
        b: ByteArray,
        bOffset: Int,
        bLength: Int,
    ): Int {
        val maxLen = maxOf(aLength, bLength)
        for (i in 0 until maxLen) {
            val ab = if (i < aLength) a[aOffset + i] else spaceByte
            val bb = if (i < bLength) b[bOffset + i] else spaceByte
            val av = collatingOrder?.invoke(ab) ?: (ab.toInt() and 0xFF)
            val bv = collatingOrder?.invoke(bb) ?: (bb.toInt() and 0xFF)
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

    companion object {
        val ASCII_IBM = CobolEncoding(StandardCharsets.ISO_8859_1, ZonedSignConvention.ASCII_IBM)
        val EBCDIC_037 = CobolEncoding(Charset.forName("IBM037"), ZonedSignConvention.EBCDIC)
        val EBCDIC_1047 = CobolEncoding(Charset.forName("IBM1047"), ZonedSignConvention.EBCDIC)

        fun defaultZonedSign(charset: Charset): ZonedSignConvention {
            val name = charset.name().uppercase()
            return if (name.startsWith("IBM") || name.contains("EBCDIC") || name.startsWith("CP037")
                || name.startsWith("CP1047")
            ) {
                ZonedSignConvention.EBCDIC
            } else {
                ZonedSignConvention.ASCII_IBM
            }
        }
    }
}
