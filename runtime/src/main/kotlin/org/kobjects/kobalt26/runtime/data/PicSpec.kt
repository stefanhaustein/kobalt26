package org.kobjects.kobalt26.runtime.data

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

enum class Usage {
    DISPLAY,
    COMP,
    COMP_3,
}

val DISPLAY: Usage = Usage.DISPLAY
val COMP: Usage = Usage.COMP
val COMP_3: Usage = Usage.COMP_3

enum class SignMode {
    TRAILING,
    LEADING,
    TRAILING_SEPARATE,
    LEADING_SEPARATE,
}

enum class PicCategory {
    ALPHANUMERIC,
    ALPHANUMERIC_EDITED,
    NUMERIC,
    NUMERIC_EDITED,
}

enum class EditTokenKind {
    DIGIT_9,
    DIGIT_Z,
    DIGIT_STAR,
    FLOAT_LEAD,
    FLOAT_DIGIT,
    DECIMAL_POINT,
    IMPLIED_V,
    COMMA,
    SLASH,
    SPACE_B,
    ZERO_INSERT,
    FIXED_PLUS,
    FIXED_MINUS,
    FIXED_CURRENCY,
    CR,
    DB,
}

data class EditToken(
    val kind: EditTokenKind,
    val symbol: Char = ' ',
) {
    val width: Int
        get() = when (kind) {
            EditTokenKind.IMPLIED_V -> 0
            EditTokenKind.CR, EditTokenKind.DB -> 2
            else -> 1
        }
}

internal data class ScaledNumeric(
    val unscaled: BigInteger,
    val negative: Boolean,
)

data class PicSpec(
    val raw: String,
    val category: PicCategory,
    val usage: Usage,
    val signed: Boolean,
    val integerDigits: Int,
    val fractionalDigits: Int,
    val charLength: Int,
    val editTokens: List<EditToken> = emptyList(),
    val alphaEditMask: List<Char> = emptyList(),
    val decimalScale: Int = fractionalDigits,
    val floatingChar: Char? = null,
    val blankWhenZero: Boolean = false,
    val justifiedRight: Boolean = false,
    val signMode: SignMode = SignMode.TRAILING,
    val currencySymbol: Char = '$',
    val decimalPointIsComma: Boolean = false,
    val isAlphabetic: Boolean = false,
) {
    val totalDigits: Int get() = integerDigits + fractionalDigits
    val isNumeric: Boolean get() = category == PicCategory.NUMERIC
    val isNumericOrEdited: Boolean
        get() = category == PicCategory.NUMERIC || category == PicCategory.NUMERIC_EDITED
    val isAlphanumericOrEdited: Boolean
        get() = category == PicCategory.ALPHANUMERIC || category == PicCategory.ALPHANUMERIC_EDITED
    val isEdited: Boolean
        get() = category == PicCategory.ALPHANUMERIC_EDITED
            || category == PicCategory.NUMERIC_EDITED

    val byteLength: Int
        get() = when (category) {
            PicCategory.ALPHANUMERIC -> charLength
            PicCategory.ALPHANUMERIC_EDITED -> alphaEditMask.size
            PicCategory.NUMERIC_EDITED -> editTokens.sumOf { it.width }
            PicCategory.NUMERIC -> when (usage) {
                Usage.DISPLAY -> if (signed && (signMode == SignMode.LEADING_SEPARATE
                        || signMode == SignMode.TRAILING_SEPARATE)
                ) {
                    totalDigits + 1
                } else {
                    totalDigits
                }
                Usage.COMP_3 -> (totalDigits / 2) + 1
                Usage.COMP -> when (totalDigits) {
                    in 1..4 -> 2
                    in 5..9 -> 4
                    in 10..18 -> 8
                    else -> throw IllegalArgumentException(
                        "Unsupported COMP digit count $totalDigits in PIC $raw"
                    )
                }
            }
        }

    fun formatAlphanumericEdited(input: String): String {
        require(category == PicCategory.ALPHANUMERIC_EDITED) {
            "PIC '$raw' is not alphanumeric-edited"
        }
        var idx = 0
        return buildString(alphaEditMask.size) {
            for (sym in alphaEditMask) {
                when (sym) {
                    'B' -> append(' ')
                    '0' -> append('0')
                    '/' -> append('/')
                    else -> {
                        append(if (idx < input.length) input[idx++] else ' ')
                    }
                }
            }
        }
    }

    internal fun scaleNumeric(
        value: BigDecimal,
        rounded: Boolean,
        onSizeError: (() -> Unit)?,
    ): ScaledNumeric? {
        val mode = if (rounded) RoundingMode.HALF_UP else RoundingMode.DOWN
        var scaled = value.setScale(decimalScale, mode)
        if (!signed) {
            scaled = scaled.abs()
        }
        var negative = signed && scaled.signum() < 0
        var unscaled = scaled.unscaledValue().abs()
        val limit = BigInteger.TEN.pow(totalDigits)

        if (unscaled >= limit) {
            if (onSizeError != null) {
                onSizeError()
                return null
            }
            unscaled = unscaled.mod(limit)
            if (unscaled == BigInteger.ZERO) {
                negative = false
            }
        }
        return ScaledNumeric(unscaled, negative)
    }

    fun formatEdited(
        value: BigDecimal,
        rounded: Boolean,
        onSizeError: (() -> Unit)?,
    ): String? {
        require(category == PicCategory.NUMERIC_EDITED) { "PIC '$raw' is not numeric-edited" }
        val (unscaled, negative) = scaleNumeric(value, rounded, onSizeError) ?: return null

        val isZero = unscaled == BigInteger.ZERO
        val hasFixedDigit9 = editTokens.any { it.kind == EditTokenKind.DIGIT_9 }
        val hasCheckProtect = editTokens.any { it.kind == EditTokenKind.DIGIT_STAR }
        if (isZero && (blankWhenZero || (!hasFixedDigit9 && !hasCheckProtect))) {
            return " ".repeat(byteLength)
        }
        if (isZero && !hasFixedDigit9) {
            return buildString(byteLength) {
                for (tok in editTokens) {
                    when (tok.kind) {
                        EditTokenKind.DECIMAL_POINT -> append(tok.symbol)
                        EditTokenKind.IMPLIED_V -> {}
                        else -> repeat(tok.width) { append('*') }
                    }
                }
            }
        }

        val allDigits = unscaled.toString().padStart(totalDigits, '0')
        val intDigits = allDigits.substring(0, integerDigits)
        val fracDigits = allDigits.substring(integerDigits)

        val out = CharArray(byteLength) { ' ' }
        var outPos = 0
        var intIdx = 0
        var fracIdx = 0
        var inFraction = false
        var significant = false
        var seenCheckProtect = false
        val suppressFill = if (hasCheckProtect) '*' else ' '
        val floatSignChar: Char? = when (floatingChar) {
            '+' -> if (negative) '-' else '+'
            '-' -> if (negative) '-' else ' '
            currencySymbol.uppercaseChar() -> currencySymbol
            else -> null
        }
        var floatPlaced = false

        fun placeFloatBefore(pos: Int) {
            if (floatSignChar != null && !floatPlaced) {
                if (pos > 0) {
                    out[pos - 1] = floatSignChar
                }
                floatPlaced = true
            }
        }

        for (tok in editTokens) {
            when (tok.kind) {
                EditTokenKind.IMPLIED_V -> {
                    inFraction = true
                    significant = true
                }
                EditTokenKind.DECIMAL_POINT -> {
                    if (!significant && floatSignChar != null && !floatPlaced) {
                        placeFloatBefore(outPos)
                    }
                    out[outPos++] = tok.symbol
                    inFraction = true
                    significant = true
                }
                EditTokenKind.DIGIT_9 -> {
                    if (!inFraction) {
                        val d = intDigits[intIdx++]
                        if (!significant) {
                            placeFloatBefore(outPos)
                            significant = true
                        }
                        out[outPos++] = d
                    } else {
                        out[outPos++] = fracDigits[fracIdx++]
                    }
                }
                EditTokenKind.DIGIT_Z, EditTokenKind.DIGIT_STAR -> {
                    val fill = if (tok.kind == EditTokenKind.DIGIT_STAR) {
                        seenCheckProtect = true
                        '*'
                    } else {
                        ' '
                    }
                    if (!inFraction) {
                        val d = intDigits[intIdx++]
                        if (d != '0') significant = true
                        out[outPos++] = if (significant) d else fill
                    } else {
                        val d = fracDigits[fracIdx++]
                        out[outPos++] = if (isZero) fill else d
                    }
                }
                EditTokenKind.FLOAT_LEAD -> {
                    out[outPos++] = ' '
                }
                EditTokenKind.FLOAT_DIGIT -> {
                    if (!inFraction) {
                        val d = intDigits[intIdx++]
                        if (d != '0' && !significant) {
                            placeFloatBefore(outPos)
                            significant = true
                        }
                        out[outPos++] = if (significant) d else ' '
                    } else {
                        out[outPos++] = fracDigits[fracIdx++]
                    }
                }
                EditTokenKind.COMMA -> {
                    out[outPos++] = if (significant) tok.symbol else suppressFill
                }
                EditTokenKind.SLASH -> {
                    out[outPos++] = if (seenCheckProtect && !significant) '*' else '/'
                }
                EditTokenKind.SPACE_B -> {
                    out[outPos++] = if (seenCheckProtect && !significant) '*' else ' '
                }
                EditTokenKind.ZERO_INSERT -> {
                    out[outPos++] = if (seenCheckProtect && !significant) '*' else '0'
                }
                EditTokenKind.FIXED_PLUS -> {
                    out[outPos++] = if (negative) '-' else '+'
                }
                EditTokenKind.FIXED_MINUS -> {
                    out[outPos++] = if (negative) '-' else ' '
                }
                EditTokenKind.FIXED_CURRENCY -> {
                    out[outPos++] = tok.symbol
                }
                EditTokenKind.CR -> {
                    out[outPos++] = if (negative) 'C' else ' '
                    out[outPos++] = if (negative) 'R' else ' '
                }
                EditTokenKind.DB -> {
                    out[outPos++] = if (negative) 'D' else ' '
                    out[outPos++] = if (negative) 'B' else ' '
                }
            }
        }
        return String(out)
    }

    fun parseEdited(text: String): BigDecimal {
        require(category == PicCategory.NUMERIC_EDITED) { "PIC '$raw' is not numeric-edited" }
        val intDigits = StringBuilder()
        val fracDigits = StringBuilder()
        var inFraction = false
        var negative = false
        var pos = 0

        for (tok in editTokens) {
            when (tok.kind) {
                EditTokenKind.IMPLIED_V -> {
                    inFraction = true
                }
                EditTokenKind.DECIMAL_POINT -> {
                    inFraction = true
                    pos++
                }
                EditTokenKind.DIGIT_9,
                EditTokenKind.DIGIT_Z,
                EditTokenKind.DIGIT_STAR,
                EditTokenKind.FLOAT_DIGIT,
                -> {
                    val ch = text.getOrNull(pos++) ?: ' '
                    if (ch == '-' && (floatingChar == '-' || floatingChar == '+')) {
                        negative = true
                    } else if (ch.isDigit()) {
                        (if (inFraction) fracDigits else intDigits).append(ch)
                    } else if (inFraction) {
                        fracDigits.append('0')
                    }
                }
                EditTokenKind.FLOAT_LEAD -> {
                    val ch = text.getOrNull(pos++) ?: ' '
                    if (ch == '-' && (floatingChar == '-' || floatingChar == '+')) {
                        negative = true
                    }
                }
                EditTokenKind.FIXED_PLUS, EditTokenKind.FIXED_MINUS -> {
                    val ch = text.getOrNull(pos++) ?: ' '
                    if (ch == '-') negative = true
                }
                EditTokenKind.CR -> {
                    val two = text.substring(
                        minOf(pos, text.length),
                        minOf(pos + 2, text.length),
                    )
                    if (two.equals("CR", ignoreCase = true)) negative = true
                    pos += 2
                }
                EditTokenKind.DB -> {
                    val two = text.substring(
                        minOf(pos, text.length),
                        minOf(pos + 2, text.length),
                    )
                    if (two.equals("DB", ignoreCase = true)) negative = true
                    pos += 2
                }
                EditTokenKind.COMMA,
                EditTokenKind.SLASH,
                EditTokenKind.SPACE_B,
                EditTokenKind.ZERO_INSERT,
                EditTokenKind.FIXED_CURRENCY,
                -> {
                    pos++
                }
            }
        }
        val intPart = intDigits.toString().ifEmpty { "0" }
        val rawNum = if (fracDigits.isEmpty()) intPart else "$intPart.$fracDigits"
        val dec = BigDecimal(rawNum)
        val scaled = if (decimalScale != fractionalDigits) {
            dec.scaleByPowerOfTen(fractionalDigits - decimalScale)
        } else {
            dec
        }
        return if (negative && scaled.signum() != 0) scaled.negate() else scaled
    }

    companion object {
        private val EDIT_SYMBOLS = setOf('Z', '*', ',', '.', '/', 'B', '0', '+', '-')

        fun parse(
            raw: String,
            usage: Usage = Usage.DISPLAY,
            blankWhenZero: Boolean = false,
            justifiedRight: Boolean = false,
            signMode: SignMode = SignMode.TRAILING,
            currencySymbol: Char = '$',
            decimalPointIsComma: Boolean = false,
        ): PicSpec {
            val text = raw.trim().uppercase()
            require(text.isNotEmpty()) { "PIC string must not be empty" }

            val expanded = expandPicture(text, raw)
            val currencyUpper = currencySymbol.uppercaseChar()
            val hasAlpha = expanded.any { it == "X" || it == "A" }
            val hasEdit = expanded.any {
                it == "CR" || it == "DB"
                    || (it.length == 1 && (it[0] in EDIT_SYMBOLS || it[0] == currencyUpper))
            }

            if (hasAlpha && expanded.any { it == "B" || it == "0" || it == "/" }) {
                require(usage == Usage.DISPLAY) {
                    "Alphanumeric-edited PIC '$raw' only supports USAGE DISPLAY"
                }
                return PicSpec(
                    raw = raw,
                    category = PicCategory.ALPHANUMERIC_EDITED,
                    usage = Usage.DISPLAY,
                    signed = false,
                    integerDigits = 0,
                    fractionalDigits = 0,
                    charLength = expanded.size,
                    alphaEditMask = expanded.map { it[0] },
                )
            }

            if ((hasEdit || blankWhenZero) && !hasAlpha) {
                require(usage == Usage.DISPLAY) {
                    "Numeric-edited PIC '$raw' only supports USAGE DISPLAY"
                }
                return parseNumericEdited(
                    raw, expanded, blankWhenZero, currencySymbol, decimalPointIsComma,
                )
            }

            var signed = false
            var seenV = false
            var alphaCount = 0
            var intDigits = 0
            var fracDigits = 0
            var leadingP = 0
            var trailingP = 0

            for (sym in expanded) {
                when (sym) {
                    "S" -> {
                        require(!signed && intDigits == 0 && fracDigits == 0 && alphaCount == 0
                            && leadingP == 0
                        ) {
                            "Sign 'S' must appear once at the start of PIC '$raw'"
                        }
                        signed = true
                    }
                    "V" -> {
                        require(!seenV && alphaCount == 0) {
                            "Implied decimal 'V' may appear once in numeric PIC '$raw'"
                        }
                        seenV = true
                    }
                    "P" -> {
                        if (intDigits == 0 && fracDigits == 0) {
                            leadingP++
                            seenV = true
                        } else {
                            trailingP++
                        }
                    }
                    "9" -> if (seenV) fracDigits++ else intDigits++
                    "X", "A" -> {
                        require(!signed && !seenV) {
                            "Cannot mix '$sym' with numeric sign/decimal in PIC '$raw'"
                        }
                        alphaCount++
                    }
                    else -> throw IllegalArgumentException(
                        "Unsupported PIC symbol '$sym' in PIC '$raw'"
                    )
                }
            }

            return if (alphaCount > 0) {
                require(usage == Usage.DISPLAY) {
                    "Alphanumeric PIC '$raw' only supports USAGE DISPLAY"
                }
                PicSpec(
                    raw = raw,
                    category = PicCategory.ALPHANUMERIC,
                    usage = Usage.DISPLAY,
                    signed = false,
                    integerDigits = 0,
                    fractionalDigits = 0,
                    charLength = alphaCount + intDigits,
                    justifiedRight = justifiedRight,
                    isAlphabetic = intDigits == 0 && expanded.all { it == "A" },
                )
            } else {
                require(intDigits + fracDigits > 0) { "Numeric PIC '$raw' has no digits" }
                val scale = when {
                    leadingP > 0 -> leadingP + fracDigits
                    trailingP > 0 -> -trailingP
                    else -> fracDigits
                }
                PicSpec(
                    raw = raw,
                    category = PicCategory.NUMERIC,
                    usage = usage,
                    signed = signed,
                    integerDigits = intDigits,
                    fractionalDigits = fracDigits,
                    charLength = 0,
                    decimalScale = scale,
                    blankWhenZero = blankWhenZero,
                    signMode = signMode,
                )
            }
        }

        private fun expandPicture(text: String, raw: String): List<String> {
            val result = mutableListOf<String>()
            var i = 0
            while (i < text.length) {
                val sym = if (i + 1 < text.length
                    && (text.substring(i, i + 2) == "CR" || text.substring(i, i + 2) == "DB")
                ) {
                    i += 2
                    text.substring(i - 2, i)
                } else {
                    text[i++].toString()
                }
                val repeat = if (i < text.length && text[i] == '(') {
                    val close = text.indexOf(')', i + 1)
                    require(close > i + 1) { "Unclosed repeat count in PIC '$raw'" }
                    val n = text.substring(i + 1, close).toIntOrNull()
                        ?: throw IllegalArgumentException("Invalid repeat count in PIC '$raw'")
                    require(n > 0) { "Repeat count must be positive in PIC '$raw'" }
                    i = close + 1
                    n
                } else {
                    1
                }
                repeat(repeat) { result.add(sym) }
            }
            return result
        }

        private fun parseNumericEdited(
            raw: String,
            expanded: List<String>,
            blankWhenZero: Boolean,
            currencySymbol: Char,
            decimalPointIsComma: Boolean,
        ): PicSpec {
            val decimalChar = if (decimalPointIsComma) ',' else '.'
            val groupSepChar = if (decimalPointIsComma) '.' else ','
            val decimalStr = decimalChar.toString()
            val groupSepStr = groupSepChar.toString()
            val currencyUpper = currencySymbol.uppercaseChar()
            val currencyStr = currencyUpper.toString()

            val floatingChar: Char? = listOf('+', '-', currencyUpper).firstOrNull { ch ->
                expanded.count { it == ch.toString() } >= 2
            }

            val tokens = mutableListOf<EditToken>()
            var seenFloatLead = false
            var inFraction = false
            var intDigits = 0
            var fracDigits = 0
            var leadingP = 0
            var trailingP = 0
            var signed = false

            for (sym in expanded) {
                when (sym) {
                    "9" -> {
                        tokens.add(EditToken(EditTokenKind.DIGIT_9))
                        if (inFraction) fracDigits++ else intDigits++
                    }
                    "Z" -> {
                        tokens.add(EditToken(EditTokenKind.DIGIT_Z))
                        if (inFraction) fracDigits++ else intDigits++
                    }
                    "*" -> {
                        tokens.add(EditToken(EditTokenKind.DIGIT_STAR))
                        if (inFraction) fracDigits++ else intDigits++
                    }
                    decimalStr -> {
                        tokens.add(EditToken(EditTokenKind.DECIMAL_POINT, decimalChar))
                        inFraction = true
                    }
                    "V" -> {
                        tokens.add(EditToken(EditTokenKind.IMPLIED_V))
                        inFraction = true
                    }
                    "P" -> {
                        if (intDigits == 0 && fracDigits == 0) {
                            if (!inFraction) {
                                tokens.add(EditToken(EditTokenKind.IMPLIED_V))
                                inFraction = true
                            }
                            leadingP++
                        } else {
                            trailingP++
                        }
                    }
                    groupSepStr -> tokens.add(EditToken(EditTokenKind.COMMA, groupSepChar))
                    "/" -> tokens.add(EditToken(EditTokenKind.SLASH))
                    "B" -> tokens.add(EditToken(EditTokenKind.SPACE_B))
                    "0" -> tokens.add(EditToken(EditTokenKind.ZERO_INSERT))
                    "+" -> {
                        signed = true
                        if (floatingChar == '+') {
                            if (!seenFloatLead) {
                                tokens.add(EditToken(EditTokenKind.FLOAT_LEAD, '+'))
                                seenFloatLead = true
                            } else {
                                tokens.add(EditToken(EditTokenKind.FLOAT_DIGIT, '+'))
                                if (inFraction) fracDigits++ else intDigits++
                            }
                        } else {
                            tokens.add(EditToken(EditTokenKind.FIXED_PLUS))
                        }
                    }
                    "-" -> {
                        signed = true
                        if (floatingChar == '-') {
                            if (!seenFloatLead) {
                                tokens.add(EditToken(EditTokenKind.FLOAT_LEAD, '-'))
                                seenFloatLead = true
                            } else {
                                tokens.add(EditToken(EditTokenKind.FLOAT_DIGIT, '-'))
                                if (inFraction) fracDigits++ else intDigits++
                            }
                        } else {
                            tokens.add(EditToken(EditTokenKind.FIXED_MINUS))
                        }
                    }
                    currencyStr -> {
                        if (floatingChar == currencyUpper) {
                            if (!seenFloatLead) {
                                tokens.add(EditToken(EditTokenKind.FLOAT_LEAD, currencySymbol))
                                seenFloatLead = true
                            } else {
                                tokens.add(EditToken(EditTokenKind.FLOAT_DIGIT, currencySymbol))
                                if (inFraction) fracDigits++ else intDigits++
                            }
                        } else {
                            tokens.add(EditToken(EditTokenKind.FIXED_CURRENCY, currencySymbol))
                        }
                    }
                    "CR" -> {
                        signed = true
                        tokens.add(EditToken(EditTokenKind.CR))
                    }
                    "DB" -> {
                        signed = true
                        tokens.add(EditToken(EditTokenKind.DB))
                    }
                    else -> throw IllegalArgumentException(
                        "Unsupported edited PIC symbol '$sym' in PIC '$raw'"
                    )
                }
            }

            return PicSpec(
                raw = raw,
                category = PicCategory.NUMERIC_EDITED,
                usage = Usage.DISPLAY,
                signed = signed,
                integerDigits = intDigits,
                fractionalDigits = fracDigits,
                charLength = 0,
                editTokens = tokens,
                decimalScale = fracDigits + leadingP - trailingP,
                floatingChar = floatingChar,
                blankWhenZero = blankWhenZero,
                currencySymbol = currencySymbol,
                decimalPointIsComma = decimalPointIsComma,
            )
        }
    }
}
