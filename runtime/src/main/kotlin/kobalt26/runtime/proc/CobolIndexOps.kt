package kobalt26.runtime.proc

import kobalt26.runtime.data.CobolField
import kobalt26.runtime.data.CobolIndex
import kobalt26.runtime.data.CobolTable
import java.math.BigDecimal

internal object CobolIndexOps {

    fun asIndexInt(value: Any): Int = when (value) {
        is Int -> value
        is BigDecimal -> value.toInt()
        is CobolField -> value.intValue()
        is CobolIndex -> value.value
        else -> throw IllegalArgumentException("Expected index value, got $value")
    }

    fun setTargets(targets: List<Any>, to: Any) {
        val v = asIndexInt(to)
        for (t in targets) {
            when (t) {
                is CobolIndex -> t.value = v
                is CobolField -> t.assignDecimal(BigDecimal.valueOf(v.toLong()))
                else -> throw IllegalArgumentException("Unsupported SET target: $t")
            }
        }
    }

    fun adjustTargets(targets: List<Any>, delta: Int, verb: String) {
        for (t in targets) {
            when (t) {
                is CobolIndex -> t.value += delta
                is CobolField -> t.assignDecimal(
                    t.decimal().add(BigDecimal.valueOf(delta.toLong()))
                )
                else -> throw IllegalArgumentException("Unsupported $verb target: $t")
            }
        }
    }

    fun executeSearch(
        table: CobolTable<*>,
        index: CobolIndex,
        varying: Any? = null,
        atEnd: (() -> Unit)?,
        whenBranches: List<Pair<() -> Boolean, () -> Unit>>,
    ) {
        while (index.value <= table.size) {
            for ((cond, body) in whenBranches) {
                if (cond()) {
                    body()
                    return
                }
            }
            index.value++
            when (varying) {
                is CobolIndex -> varying.value++
                is CobolField -> varying.assignDecimal(varying.decimal().add(BigDecimal.ONE))
                null -> {}
                else -> throw IllegalArgumentException(
                    "Unsupported SEARCH VARYING target: $varying"
                )
            }
        }
        atEnd?.invoke()
    }
}
