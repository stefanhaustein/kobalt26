package org.kobjects.kobalt26.transpiler.emit

internal class CodeWriter {
    private val sb = StringBuilder()
    private var indentLevel: Int = 0

    fun line() {
        sb.append('\n')
    }

    fun line(text: String) {
        if (text.isNotEmpty()) {
            repeat(indentLevel) { sb.append("    ") }
            sb.append(text)
        }
        sb.append('\n')
    }

    inline fun indented(body: () -> Unit) {
        indentLevel++
        try {
            body()
        } finally {
            indentLevel--
        }
    }

    inline fun block(open: String, close: String = "}", body: () -> Unit) {
        line(open)
        indented(body)
        line(close)
    }

    fun clear() {
        sb.clear()
        indentLevel = 0
    }

    override fun toString(): String = sb.toString()
}
