package kobalt26.runtime.ops

import kobalt26.runtime.data.AllLiteral
import kobalt26.runtime.data.CobolField
import kobalt26.runtime.data.CobolItem
import kobalt26.runtime.data.FigurativeConstant
import kobalt26.runtime.encoding.CobolEncoding

data class StringPart(
    val value: Any,
    val delimitedBy: Any? = null,
)

data class UnstringDelimiter(
    val value: Any,
    val all: Boolean = false,
)

enum class InspectMode {
    CHARACTERS,
    ALL,
    LEADING,
    FIRST,
}

internal object CobolStringOps {
    fun textOf(value: Any, encoding: CobolEncoding): String = when (value) {
        is CobolItem -> value.rawText()
        is AllLiteral -> value.pattern
        is FigurativeConstant -> encoding.decode(byteArrayOf(encoding.fillByte(value)), 0, 1)
        else -> value.toString()
    }

    fun executeString(
        parts: List<StringPart>,
        into: CobolItem,
        encoding: CobolEncoding,
        pointer: CobolField?,
        onOverflow: (() -> Unit)?,
        notOnOverflow: (() -> Unit)?,
    ) {
        into.ensureBound()
        var pos = pointer?.intValue() ?: 1
        if (pos < 1 || pos > into.byteLength) {
            onOverflow?.invoke()
            return
        }

        var overflow = false
        for (part in parts) {
            val fullText = textOf(part.value, encoding)
            val piece = if (part.delimitedBy != null) {
                val delim = textOf(part.delimitedBy, encoding)
                val idx = if (delim.isEmpty()) -1 else fullText.indexOf(delim)
                if (idx >= 0) fullText.substring(0, idx) else fullText
            } else {
                fullText
            }
            val bytes = encoding.encode(piece)
            val remaining = into.byteLength - (pos - 1)
            if (bytes.size > remaining) {
                if (remaining > 0) {
                    System.arraycopy(
                        bytes, 0, into.buffer, into.absoluteOffset + (pos - 1), remaining,
                    )
                    pos += remaining
                }
                overflow = true
                break
            } else {
                System.arraycopy(
                    bytes, 0, into.buffer, into.absoluteOffset + (pos - 1), bytes.size,
                )
                pos += bytes.size
            }
        }

        pointer?.assignDecimal(pos.toBigDecimal())
        if (overflow) {
            onOverflow?.invoke()
        } else {
            notOnOverflow?.invoke()
        }
    }

    fun executeUnstring(
        source: CobolItem,
        delimiters: List<UnstringDelimiter>,
        into: List<CobolField>,
        encoding: CobolEncoding,
        pointer: CobolField?,
        tallying: CobolField?,
        onOverflow: (() -> Unit)?,
        notOnOverflow: (() -> Unit)?,
    ) {
        source.ensureBound()
        val src = source.rawText()
        var idx = (pointer?.intValue() ?: 1) - 1
        if (idx < 0 || idx >= src.length) {
            onOverflow?.invoke()
            return
        }

        val delimStrings = delimiters.map { textOf(it.value, encoding) to it.all }
        var tallyCount = 0

        for (target in into) {
            if (idx >= src.length) break
            if (delimStrings.isEmpty()) {
                val end = minOf(idx + target.byteLength, src.length)
                target.assignString(src.substring(idx, end))
                idx = end
                tallyCount++
                continue
            }

            var bestPos = -1
            var bestDelim = ""
            var bestAll = false
            for ((dStr, isAll) in delimStrings) {
                if (dStr.isEmpty()) continue
                val found = src.indexOf(dStr, startIndex = idx)
                if (found >= 0 && (bestPos < 0 || found < bestPos)) {
                    bestPos = found
                    bestDelim = dStr
                    bestAll = isAll
                }
            }

            if (bestPos < 0) {
                target.assignString(src.substring(idx))
                idx = src.length
            } else {
                target.assignString(src.substring(idx, bestPos))
                idx = bestPos + bestDelim.length
                if (bestAll) {
                    while (src.startsWith(bestDelim, startIndex = idx)) {
                        idx += bestDelim.length
                    }
                }
            }
            tallyCount++
        }

        if (tallying != null && tallyCount > 0) {
            tallying.assignDecimal(tallying.decimal().add(tallyCount.toBigDecimal()))
        }
        pointer?.assignDecimal((idx + 1).toBigDecimal())

        val overflow = idx < src.length
        if (overflow) {
            onOverflow?.invoke()
        } else {
            notOnOverflow?.invoke()
        }
    }

    private fun inspectWindow(
        text: String,
        encoding: CobolEncoding,
        before: Any?,
        after: Any?,
    ): IntRange {
        var start = 0
        if (after != null) {
            val a = textOf(after, encoding)
            val idx = text.indexOf(a)
            if (idx < 0) return IntRange.EMPTY
            start = idx + a.length
        }
        var end = text.length
        if (before != null) {
            val b = textOf(before, encoding)
            val idx = text.indexOf(b, startIndex = start)
            if (idx >= 0) end = idx
        }
        return if (start >= end) IntRange.EMPTY else start until end
    }

    private fun findMatches(
        text: String,
        window: IntRange,
        mode: InspectMode,
        pattern: String,
    ): List<Int> {
        if (pattern.isEmpty() || window.isEmpty()) return emptyList()
        val limit = window.last + 1 - pattern.length
        if (limit < window.first) return emptyList()
        val matches = mutableListOf<Int>()
        when (mode) {
            InspectMode.ALL -> {
                var i = window.first
                while (i <= limit) {
                    if (text.startsWith(pattern, i)) {
                        matches.add(i)
                        i += pattern.length
                    } else {
                        i++
                    }
                }
            }
            InspectMode.LEADING -> {
                var i = window.first
                while (i <= limit && text.startsWith(pattern, i)) {
                    matches.add(i)
                    i += pattern.length
                }
            }
            InspectMode.FIRST -> {
                val found = text.indexOf(pattern, startIndex = window.first)
                if (found in window.first..limit) {
                    matches.add(found)
                }
            }
            InspectMode.CHARACTERS -> {}
        }
        return matches
    }

    fun executeInspectTallying(
        target: CobolItem,
        counter: CobolField,
        mode: InspectMode,
        pattern: Any?,
        before: Any?,
        after: Any?,
        encoding: CobolEncoding,
    ) {
        val text = target.rawText()
        val window = inspectWindow(text, encoding, before, after)
        if (window.isEmpty()) return

        val count = if (mode == InspectMode.CHARACTERS) {
            window.last - window.first + 1
        } else {
            findMatches(text, window, mode, textOf(requireNotNull(pattern), encoding)).size
        }
        if (count > 0) {
            counter.assignDecimal(counter.decimal().add(count.toBigDecimal()))
        }
    }

    fun executeInspectReplacing(
        target: CobolItem,
        mode: InspectMode,
        pattern: Any?,
        by: Any,
        before: Any?,
        after: Any?,
        encoding: CobolEncoding,
    ) {
        val text = target.rawText()
        val window = inspectWindow(text, encoding, before, after)
        if (window.isEmpty()) return

        val chars = text.toCharArray()
        val repl = textOf(by, encoding)
        if (mode == InspectMode.CHARACTERS) {
            val ch = repl.first()
            for (i in window) chars[i] = ch
        } else {
            val pat = textOf(requireNotNull(pattern), encoding)
            require(pat.length == repl.length) {
                "INSPECT REPLACING lengths must match: '$pat' vs '$repl'"
            }
            for (start in findMatches(text, window, mode, pat)) {
                for (k in pat.indices) chars[start + k] = repl[k]
            }
        }
        val encoded = encoding.encode(String(chars))
        target.writeRawBytes(encoded, 0, encoded.size)
    }

    fun executeInspectConverting(
        target: CobolItem,
        from: Any,
        to: Any,
        before: Any?,
        after: Any?,
        encoding: CobolEncoding,
    ) {
        val text = target.rawText()
        val window = inspectWindow(text, encoding, before, after)
        if (window.isEmpty()) return

        val fromStr = textOf(from, encoding)
        val toStr = textOf(to, encoding)
        require(fromStr.length == toStr.length) {
            "INSPECT CONVERTING lengths must match: ${fromStr.length} vs ${toStr.length}"
        }
        val chars = text.toCharArray()
        for (i in window) {
            val mapIdx = fromStr.indexOf(chars[i])
            if (mapIdx >= 0) {
                chars[i] = toStr[mapIdx]
            }
        }
        val encoded = encoding.encode(String(chars))
        target.writeRawBytes(encoded, 0, encoded.size)
    }
}
