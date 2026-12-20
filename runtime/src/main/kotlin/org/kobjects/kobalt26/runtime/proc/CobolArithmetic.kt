package org.kobjects.kobalt26.runtime.proc

import org.kobjects.kobalt26.runtime.data.CobolField
import org.kobjects.kobalt26.runtime.data.FigurativeConstant
import org.kobjects.kobalt26.runtime.data.toCobolDecimal
import java.math.BigDecimal
import java.math.RoundingMode

internal object CobolArithmetic {
    private const val DIVIDE_EXTRA_SCALE = 6

    private fun errorTrap(
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
        onTrap: () -> Unit,
    ): (() -> Unit)? = if (onSizeError != null || notOnSizeError != null) onTrap else null

    private fun handleZeroDivisor(
        divisor: BigDecimal,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ): Boolean {
        if (divisor.compareTo(BigDecimal.ZERO) != 0) return false
        if (onSizeError != null || notOnSizeError != null) {
            onSizeError?.invoke()
            return true
        }
        throw ArithmeticException("COBOL division by zero")
    }

    fun figurativeToDecimal(value: FigurativeConstant): BigDecimal {
        require(value == FigurativeConstant.ZEROS) {
            "Expected ZEROS as numeric figurative operand, got $value"
        }
        return BigDecimal.ZERO
    }

    fun asDecimal(value: Any): BigDecimal = when (value) {
        is CobolField -> value.decimal()
        is Number -> value.toCobolDecimal()
        is FigurativeConstant -> figurativeToDecimal(value)
        else -> throw IllegalArgumentException("Expected numeric operand, got $value")
    }

    fun assignSingle(
        target: CobolField,
        value: BigDecimal,
        rounded: Boolean,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        val trapError = errorTrap(onSizeError, notOnSizeError) { onSizeError?.invoke() }
        val hadError = target.assignDecimal(value, rounded, trapError)
        if (!hadError) {
            notOnSizeError?.invoke()
        }
    }

    fun assignMany(
        targets: List<ArithTarget>,
        valueForTarget: (CobolField) -> BigDecimal,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        // Compute all values before mutating any target (preserves COBOL simultaneous reads)
        val computed = targets.map { it to valueForTarget(it.field) }
        var anyError = false
        val trapError = errorTrap(onSizeError, notOnSizeError) { anyError = true }
        for ((t, v) in computed) {
            if (t.field.assignDecimal(v, t.rounded, trapError)) {
                anyError = true
            }
        }
        if (anyError) {
            onSizeError?.invoke()
        } else {
            notOnSizeError?.invoke()
        }
    }

    fun addMany(
        values: List<Any>,
        to: List<ArithTarget>?,
        giving: List<ArithTarget>?,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        val sum = values.fold(BigDecimal.ZERO) { acc, v -> acc.add(asDecimal(v)) }
        when {
            giving != null -> assignMany(giving, { sum }, onSizeError, notOnSizeError)
            to != null -> assignMany(
                to,
                { field -> field.decimal().add(sum) },
                onSizeError,
                notOnSizeError,
            )
            else -> throw IllegalArgumentException("add requires either 'to' or 'giving' targets")
        }
    }

    fun subtractMany(
        values: List<Any>,
        from: List<ArithTarget>,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        val subtrahend = values.fold(BigDecimal.ZERO) { acc, v -> acc.add(asDecimal(v)) }
        assignMany(
            from,
            { field -> field.decimal().subtract(subtrahend) },
            onSizeError,
            notOnSizeError,
        )
    }

    fun subtractGivingMany(
        values: List<Any>,
        from: Any,
        giving: List<ArithTarget>,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        val subtrahend = values.fold(BigDecimal.ZERO) { acc, v -> acc.add(asDecimal(v)) }
        val result = asDecimal(from).subtract(subtrahend)
        assignMany(giving, { result }, onSizeError, notOnSizeError)
    }

    fun multiplyMany(
        factor: BigDecimal,
        targets: List<ArithTarget>,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        assignMany(
            targets,
            { field -> factor.multiply(field.decimal()) },
            onSizeError,
            notOnSizeError,
        )
    }

    fun executeDivideMany(
        divisor: BigDecimal,
        targets: List<ArithTarget>,
        fixedDividend: BigDecimal?,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        if (handleZeroDivisor(divisor, onSizeError, notOnSizeError)) return
        assignMany(
            targets,
            { field ->
                val dividend = fixedDividend ?: field.decimal()
                val scale = field.pic.fractionalDigits + DIVIDE_EXTRA_SCALE
                dividend.divide(divisor, scale, RoundingMode.DOWN)
            },
            onSizeError,
            notOnSizeError,
        )
    }

    fun executeDivide(
        dividend: BigDecimal,
        divisor: BigDecimal,
        giving: CobolField,
        remainder: (() -> CobolField)?,
        rounded: Boolean,
        onSizeError: (() -> Unit)?,
        notOnSizeError: (() -> Unit)?,
    ) {
        if (handleZeroDivisor(divisor, onSizeError, notOnSizeError)) return
        val scale = giving.pic.fractionalDigits + DIVIDE_EXTRA_SCALE
        val rawQuotient = dividend.divide(divisor, scale, RoundingMode.DOWN)
        var hadError = false
        val trapError = errorTrap(onSizeError, notOnSizeError) { hadError = true }
        if (giving.assignDecimal(rawQuotient, rounded, trapError)) {
            hadError = true
        }
        if (!hadError && remainder != null) {
            val remTarget = remainder()
            val truncatedQuotient =
                rawQuotient.setScale(giving.pic.fractionalDigits, RoundingMode.DOWN)
            val rem = dividend.subtract(truncatedQuotient.multiply(divisor))
            if (remTarget.assignDecimal(rem, rounded = false, onSizeError = trapError)) {
                hadError = true
            }
        }
        if (hadError) {
            onSizeError?.invoke()
        } else {
            notOnSizeError?.invoke()
        }
    }
}
