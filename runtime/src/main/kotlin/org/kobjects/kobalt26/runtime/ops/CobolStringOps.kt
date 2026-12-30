package org.kobjects.kobalt26.runtime.ops

import org.kobjects.kobalt26.runtime.data.AllLiteral
import org.kobjects.kobalt26.runtime.data.CobolField
import org.kobjects.kobalt26.runtime.data.CobolItem
import org.kobjects.kobalt26.runtime.data.FigurativeConstant
import org.kobjects.kobalt26.runtime.data.SignMode
import org.kobjects.kobalt26.runtime.data.Usage
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding

data class StringPart(
    val value: Any,
    val delimitedBy: Any? = null,
)

data class UnstringDelimiter(
    val value: Any,
    val all: Boolean = false,
)

data class UnstringTarget(
    val field: CobolItem,
    val delimiter: CobolItem? = null,
    val count: CobolField? = null,
)

enum class InspectMode {
    CHARACTERS,
    ALL,
    LEADING,
    FIRST,
}

data class InspectTallyClause(
    val counter: CobolField,
    val mode: InspectMode,
    val pattern: Any? = null,
    val before: Any? = null,
    val after: Any? = null,
)

data class InspectReplaceClause(
    val mode: InspectMode,
    val pattern: Any? = null,
    val by: Any,
    val before: Any? = null,
    val after: Any? = null,
)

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
        val targetLen = into.receivingByteLength
        var pos = pointer?.intValue() ?: 1
        if (pos < 1 || pos > targetLen) {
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
            val remaining = targetLen - (pos - 1)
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
        into: List<UnstringTarget>,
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
                val end = minOf(idx + target.field.receivingByteLength, src.length)
                val piece = src.substring(idx, end)
                target.field.assignString(piece)
                target.count?.assignDecimal(piece.length.toBigDecimal())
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
                val piece = src.substring(idx)
                target.field.assignString(piece)
                target.delimiter?.assignFigurative(FigurativeConstant.SPACES)
                target.count?.assignDecimal(piece.length.toBigDecimal())
                idx = src.length
            } else {
                val piece = src.substring(idx, bestPos)
                target.field.assignString(piece)
                target.delimiter?.assignString(bestDelim)
                target.count?.assignDecimal(piece.length.toBigDecimal())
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

    private fun isOverpunchedSignedDisplay(target: CobolItem): Boolean =
        target is CobolField && target.pic.isNumeric && target.pic.usage == Usage.DISPLAY
            && target.pic.signed
            && (target.pic.signMode == SignMode.TRAILING || target.pic.signMode == SignMode.LEADING)

    private fun inspectInputText(target: CobolItem, encoding: CobolEncoding): Pair<String, Boolean> {
        if (!isOverpunchedSignedDisplay(target)) {
            return target.rawText() to false
        }
        val field = target as CobolField
        field.ensureBound()
        val len = field.byteLength
        val signIdx = if (field.pic.signMode == SignMode.LEADING) 0 else len - 1
        val rawBytes = field.rawBytes()
        val (digit, negative) = encoding.decodeSignedDigit(rawBytes[signIdx])
        rawBytes[signIdx] = encoding.encodeUnsignedDigit(digit)
        return encoding.decode(rawBytes, 0, len) to negative
    }

    private fun writeInspectResult(
        target: CobolItem,
        text: String,
        wasNegative: Boolean,
        encoding: CobolEncoding,
    ) {
        if (!isOverpunchedSignedDisplay(target)) {
            target.ensureBound()
            val bytes = encoding.encode(text)
            val copyLen = minOf(bytes.size, target.byteLength)
            if (copyLen > 0) {
                System.arraycopy(bytes, 0, target.buffer, target.absoluteOffset, copyLen)
            }
            return
        }
        val field = target as CobolField
        val bytes = encoding.encode(text)
        val signIdx = if (field.pic.signMode == SignMode.LEADING) 0 else field.byteLength - 1
        if (signIdx < bytes.size && encoding.isUnsignedDigit(bytes[signIdx])) {
            val digit = encoding.decodeUnsignedDigit(bytes[signIdx])
            bytes[signIdx] = encoding.encodeSignedDigit(digit, wasNegative)
        }
        field.writeRawBytes(bytes, 0, bytes.size)
    }

    private fun expandReplacement(value: Any, length: Int, encoding: CobolEncoding): String =
        when (value) {
            is FigurativeConstant -> {
                val ch = encoding.decode(byteArrayOf(encoding.fillByte(value)), 0, 1)
                ch.repeat(length)
            }
            is AllLiteral -> value.expandTo(length)
            else -> textOf(value, encoding)
        }

    fun executeInspectTallying(
        target: CobolItem,
        clauses: List<InspectTallyClause>,
        encoding: CobolEncoding,
    ) {
        if (clauses.isEmpty()) return
        val (text, _) = inspectInputText(target, encoding)
        val windows = clauses.map { inspectWindow(text, encoding, it.before, it.after) }
        val patterns = clauses.map { clause ->
            if (clause.mode == InspectMode.CHARACTERS) ""
            else textOf(requireNotNull(clause.pattern), encoding)
        }
        val leadingActive = BooleanArray(clauses.size) { clauses[it].mode == InspectMode.LEADING }
        val counts = IntArray(clauses.size)

        var pos = 0
        while (pos < text.length) {
            var matched = false
            for (k in clauses.indices) {
                val w = windows[k]
                if (w.isEmpty() || pos !in w) continue
                val clause = clauses[k]
                if (clause.mode == InspectMode.CHARACTERS) {
                    counts[k]++
                    pos++
                    matched = true
                    break
                }
                if (clause.mode == InspectMode.LEADING && !leadingActive[k]) continue
                val pat = patterns[k]
                if (pat.isNotEmpty() && pos + pat.length - 1 <= w.last
                    && text.startsWith(pat, pos)
                ) {
                    counts[k]++
                    pos += pat.length
                    matched = true
                    break
                } else if (clause.mode == InspectMode.LEADING) {
                    leadingActive[k] = false
                }
            }
            if (!matched) {
                for (k in clauses.indices) {
                    if (clauses[k].mode == InspectMode.LEADING && !windows[k].isEmpty()
                        && pos in windows[k]
                    ) {
                        leadingActive[k] = false
                    }
                }
                pos++
            }
        }

        for (k in clauses.indices) {
            if (counts[k] > 0) {
                val counter = clauses[k].counter
                counter.assignDecimal(counter.decimal().add(counts[k].toBigDecimal()))
            }
        }
    }

    fun executeInspectTallying(
        target: CobolItem,
        counter: CobolField,
        mode: InspectMode,
        pattern: Any?,
        before: Any?,
        after: Any?,
        encoding: CobolEncoding,
    ) = executeInspectTallying(
        target,
        listOf(InspectTallyClause(counter, mode, pattern, before, after)),
        encoding,
    )

    fun executeInspectReplacing(
        target: CobolItem,
        clauses: List<InspectReplaceClause>,
        encoding: CobolEncoding,
    ) {
        if (clauses.isEmpty()) return
        val (text, wasNegative) = inspectInputText(target, encoding)
        val chars = text.toCharArray()
        val windows = clauses.map { inspectWindow(text, encoding, it.before, it.after) }
        val patterns = clauses.map { clause ->
            if (clause.mode == InspectMode.CHARACTERS) ""
            else textOf(requireNotNull(clause.pattern), encoding)
        }
        val repls = clauses.mapIndexed { k, clause ->
            val len = if (clause.mode == InspectMode.CHARACTERS) 1 else patterns[k].length
            val r = expandReplacement(clause.by, len, encoding)
            require(r.length == len) {
                "INSPECT REPLACING lengths must match: '${patterns[k]}' vs '$r'"
            }
            r
        }
        val leadingActive = BooleanArray(clauses.size) { clauses[it].mode == InspectMode.LEADING }
        val firstDone = BooleanArray(clauses.size)

        var pos = 0
        while (pos < text.length) {
            var matched = false
            for (k in clauses.indices) {
                val w = windows[k]
                if (w.isEmpty() || pos !in w) continue
                val clause = clauses[k]
                if (clause.mode == InspectMode.CHARACTERS) {
                    chars[pos] = repls[k][0]
                    pos++
                    matched = true
                    break
                }
                if (clause.mode == InspectMode.LEADING && !leadingActive[k]) continue
                if (clause.mode == InspectMode.FIRST && firstDone[k]) continue
                val pat = patterns[k]
                if (pat.isNotEmpty() && pos + pat.length - 1 <= w.last
                    && text.startsWith(pat, pos)
                ) {
                    val r = repls[k]
                    for (j in pat.indices) chars[pos + j] = r[j]
                    if (clause.mode == InspectMode.FIRST) firstDone[k] = true
                    pos += pat.length
                    matched = true
                    break
                } else if (clause.mode == InspectMode.LEADING) {
                    leadingActive[k] = false
                }
            }
            if (!matched) {
                for (k in clauses.indices) {
                    if (clauses[k].mode == InspectMode.LEADING && !windows[k].isEmpty()
                        && pos in windows[k]
                    ) {
                        leadingActive[k] = false
                    }
                }
                pos++
            }
        }
        writeInspectResult(target, String(chars), wasNegative, encoding)
    }

    fun executeInspectReplacing(
        target: CobolItem,
        mode: InspectMode,
        pattern: Any?,
        by: Any,
        before: Any?,
        after: Any?,
        encoding: CobolEncoding,
    ) = executeInspectReplacing(
        target,
        listOf(InspectReplaceClause(mode, pattern, by, before, after)),
        encoding,
    )

    fun executeInspectConverting(
        target: CobolItem,
        from: Any,
        to: Any,
        before: Any?,
        after: Any?,
        encoding: CobolEncoding,
    ) {
        val (text, wasNegative) = inspectInputText(target, encoding)
        val window = inspectWindow(text, encoding, before, after)
        if (window.isEmpty()) return

        val fromStr = textOf(from, encoding)
        val toStr = expandReplacement(to, fromStr.length, encoding)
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
        writeInspectResult(target, String(chars), wasNegative, encoding)
    }
}
