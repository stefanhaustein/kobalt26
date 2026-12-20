package kobalt26.runtime.data

enum class Usage {
    DISPLAY,
    COMP,
    COMP_3,
}

val DISPLAY: Usage = Usage.DISPLAY
val COMP: Usage = Usage.COMP
val COMP_3: Usage = Usage.COMP_3

enum class PicCategory {
    ALPHANUMERIC,
    NUMERIC,
}

data class PicSpec(
    val raw: String,
    val category: PicCategory,
    val usage: Usage,
    val signed: Boolean,
    val integerDigits: Int,
    val fractionalDigits: Int,
    val charLength: Int,
) {
    val totalDigits: Int get() = integerDigits + fractionalDigits

    val byteLength: Int
        get() = when (category) {
            PicCategory.ALPHANUMERIC -> charLength
            PicCategory.NUMERIC -> when (usage) {
                Usage.DISPLAY -> totalDigits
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

    companion object {
        fun parse(raw: String, usage: Usage = Usage.DISPLAY): PicSpec {
            val text = raw.trim().uppercase()
            require(text.isNotEmpty()) { "PIC string must not be empty" }

            var i = 0
            var signed = false
            var seenV = false
            var alphaCount = 0
            var intDigits = 0
            var fracDigits = 0

            while (i < text.length) {
                val ch = text[i]
                i++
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

                when (ch) {
                    'S' -> {
                        require(!signed && intDigits == 0 && fracDigits == 0 && alphaCount == 0
                            && repeat == 1
                        ) {
                            "Sign 'S' must appear once at the start of PIC '$raw'"
                        }
                        signed = true
                    }
                    'V' -> {
                        require(!seenV && alphaCount == 0 && repeat == 1) {
                            "Implied decimal 'V' may appear once in numeric PIC '$raw'"
                        }
                        seenV = true
                    }
                    '9' -> {
                        if (seenV) fracDigits += repeat else intDigits += repeat
                    }
                    'X', 'A' -> {
                        require(!signed && !seenV) {
                            "Cannot mix '$ch' with numeric sign/decimal in PIC '$raw'"
                        }
                        alphaCount += repeat
                    }
                    else -> throw IllegalArgumentException(
                        "Unsupported PIC symbol '$ch' in PIC '$raw'"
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
                )
            } else {
                require(intDigits + fracDigits > 0) { "Numeric PIC '$raw' has no digits" }
                PicSpec(
                    raw = raw,
                    category = PicCategory.NUMERIC,
                    usage = usage,
                    signed = signed,
                    integerDigits = intDigits,
                    fractionalDigits = fracDigits,
                    charLength = 0,
                )
            }
        }
    }
}
