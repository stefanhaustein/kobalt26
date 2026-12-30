package org.kobjects.kobalt26.runtime.proc

import org.kobjects.kobalt26.runtime.data.CobolIndex
import org.kobjects.kobalt26.runtime.data.CobolTable
import org.kobjects.kobalt26.runtime.data.CobolVaryingTarget
import org.kobjects.kobalt26.runtime.data.addVaryingDelta
import org.kobjects.kobalt26.runtime.data.setVaryingValue
import org.kobjects.kobalt26.runtime.data.toIndexInt

internal object CobolIndexOps {

    fun asIndexInt(value: Any): Int = toIndexInt(value)

    fun setTargets(targets: List<CobolVaryingTarget>, to: Any) {
        val v = asIndexInt(to)
        for (t in targets) {
            t.setVaryingValue(v)
        }
    }

    fun adjustTargets(targets: List<CobolVaryingTarget>, delta: Int) {
        for (t in targets) {
            t.addVaryingDelta(delta)
        }
    }

    fun executeSearch(
        table: CobolTable<*>,
        index: CobolIndex,
        varying: CobolVaryingTarget? = null,
        atEnd: (() -> Unit)?,
        whenBranches: List<Pair<() -> Boolean, () -> Unit>>,
    ) {
        while (index.value in 1..table.size) {
            for ((cond, body) in whenBranches) {
                if (cond()) {
                    body()
                    return
                }
            }
            index.value++
            varying?.addVaryingDelta(1)
        }
        atEnd?.invoke()
    }

    fun executeSearchAll(
        table: CobolTable<*>,
        index: CobolIndex,
        atEnd: (() -> Unit)?,
        compare: () -> Int,
        onFound: () -> Unit,
    ) {
        var low = 1
        var high = table.size
        while (low <= high) {
            val mid = (low + high) ushr 1
            index.value = mid
            val cmp = compare()
            when {
                cmp == 0 -> {
                    onFound()
                    return
                }
                cmp < 0 -> low = mid + 1
                else -> high = mid - 1
            }
        }
        atEnd?.invoke()
    }
}
