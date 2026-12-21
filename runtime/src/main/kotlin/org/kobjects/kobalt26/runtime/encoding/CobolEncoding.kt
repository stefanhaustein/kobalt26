package org.kobjects.kobalt26.runtime.encoding

import org.kobjects.kobalt26.runtime.data.FigurativeConstant
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class AlphabetAlso internal constructor(internal val items: List<Any>)

class AlphabetThru internal constructor(internal val from: Any, internal val to: Any)

fun also(vararg items: Any): AlphabetAlso = AlphabetAlso(items.toList())

fun alphabetThru(from: Any, to: Any): AlphabetThru = AlphabetThru(from, to)

enum class ZonedSignConvention {
    EBCDIC,
    ASCII_IBM,
    ASCII_MF,
}

class CobolEncoding(
    val charset: Charset,
    val zonedSign: ZonedSignConvention = defaultZonedSign(charset),
    private val collatingTable: IntArray? = null,
    lowValueOverride: Byte? = null,
    highValueOverride: Byte? = null,
) {
    init {
        require(collatingTable == null || collatingTable.size == 256) {
            "Collating table must have 256 entries, got ${collatingTable?.size}"
        }
    }

    val spaceByte: Byte = " ".toByteArray(charset)[0]
    val zeroByte: Byte = "0".toByteArray(charset)[0]
    val quoteByte: Byte = "\"".toByteArray(charset)[0]
    val plusByte: Byte = "+".toByteArray(charset)[0]
    val minusByte: Byte = "-".toByteArray(charset)[0]
    val lowValueByte: Byte = lowValueOverride
        ?: (collatingTable?.indices?.minBy { collatingTable[it] } ?: 0x00).toByte()
    val highValueByte: Byte = highValueOverride
        ?: (collatingTable?.indices?.maxBy { collatingTable[it] } ?: 0xFF).toByte()

    fun fillByte(constant: FigurativeConstant, native: Boolean = false): Byte = when (constant) {
        FigurativeConstant.SPACES -> spaceByte
        FigurativeConstant.ZEROS -> zeroByte
        FigurativeConstant.QUOTES -> quoteByte
        FigurativeConstant.LOW_VALUES -> if (native) 0x00.toByte() else lowValueByte
        FigurativeConstant.HIGH_VALUES -> if (native) 0xFF.toByte() else highValueByte
    }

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

    fun isUnsignedDigit(byte: Byte): Boolean {
        val u = byte.toInt() and 0xFF
        return when (zonedSign) {
            ZonedSignConvention.EBCDIC -> (u and 0xF0) == 0xF0 && (u and 0x0F) in 0..9
            ZonedSignConvention.ASCII_IBM, ZonedSignConvention.ASCII_MF -> u in 0x30..0x39
        }
    }

    fun isSignedDigit(byte: Byte): Boolean {
        val u = byte.toInt() and 0xFF
        return when (zonedSign) {
            ZonedSignConvention.EBCDIC -> {
                val zone = u and 0xF0
                (u and 0x0F) in 0..9 && (zone == 0xC0 || zone == 0xD0 || zone == 0xF0
                    || zone == 0xA0 || zone == 0xE0)
            }
            ZonedSignConvention.ASCII_IBM -> {
                val ch = u.toChar()
                ch in '0'..'9' || ch == '{' || ch in 'A'..'I' || ch == '}' || ch in 'J'..'R'
            }
            ZonedSignConvention.ASCII_MF -> u in 0x30..0x39 || u in 0x70..0x79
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
        val table = collatingTable
        for (i in 0 until maxLen) {
            val ab = (if (i < aLength) a[aOffset + i] else spaceByte).toInt() and 0xFF
            val bb = (if (i < bLength) b[bOffset + i] else spaceByte).toInt() and 0xFF
            val av = table?.get(ab) ?: ab
            val bv = table?.get(bb) ?: bb
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

    private fun resolveAlphabetByte(item: Any): Int = when (item) {
        is Int -> {
            require(item in 1..256) { "ALPHABET/CLASS ordinal out of range 1..256: $item" }
            item - 1
        }
        is String -> {
            val encoded = encode(item)
            require(encoded.size == 1) { "Expected 1-char ALPHABET/CLASS item, got '$item'" }
            encoded[0].toInt() and 0xFF
        }
        is FigurativeConstant -> fillByte(item, native = true).toInt() and 0xFF
        else -> throw IllegalArgumentException("Unsupported ALPHABET/CLASS item: $item")
    }

    fun buildClassSet(vararg entries: Any): BooleanArray {
        val allowed = BooleanArray(256)
        for (entry in entries) {
            when (entry) {
                is AlphabetThru -> {
                    val start = resolveAlphabetByte(entry.from)
                    val end = resolveAlphabetByte(entry.to)
                    val lo = minOf(start, end)
                    val hi = maxOf(start, end)
                    for (b in lo..hi) allowed[b] = true
                }
                is String -> {
                    for (b in encode(entry)) allowed[b.toInt() and 0xFF] = true
                }
                else -> allowed[resolveAlphabetByte(entry)] = true
            }
        }
        return allowed
    }

    fun withAlphabet(vararg entries: Any): CobolEncoding {
        val ranks = IntArray(256) { -1 }
        var nextRank = 0
        var firstLowByte: Int? = null
        var lastHighByte: Int? = null

        fun assignByte(b: Int, rank: Int) {
            if (ranks[b] < 0) {
                ranks[b] = rank
                if (firstLowByte == null) firstLowByte = b
                lastHighByte = b
            }
        }

        for (entry in entries) {
            when (entry) {
                is AlphabetAlso -> {
                    val r = nextRank++
                    for (sub in entry.items) {
                        if (sub is String) {
                            for (b in encode(sub)) assignByte(b.toInt() and 0xFF, r)
                        } else {
                            assignByte(resolveAlphabetByte(sub), r)
                        }
                    }
                }
                is AlphabetThru -> {
                    val start = resolveAlphabetByte(entry.from)
                    val end = resolveAlphabetByte(entry.to)
                    val step = if (start <= end) 1 else -1
                    var b = start
                    while (true) {
                        assignByte(b, nextRank++)
                        if (b == end) break
                        b += step
                    }
                }
                is String -> {
                    for (b in encode(entry)) assignByte(b.toInt() and 0xFF, nextRank++)
                }
                else -> assignByte(resolveAlphabetByte(entry), nextRank++)
            }
        }
        for (b in 0..255) {
            if (ranks[b] < 0) {
                ranks[b] = nextRank++
                if (firstLowByte == null) firstLowByte = b
                lastHighByte = b
            }
        }
        return CobolEncoding(
            charset = charset,
            zonedSign = zonedSign,
            collatingTable = ranks,
            lowValueOverride = (firstLowByte ?: 0x00).toByte(),
            highValueOverride = (lastHighByte ?: 0xFF).toByte(),
        )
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
