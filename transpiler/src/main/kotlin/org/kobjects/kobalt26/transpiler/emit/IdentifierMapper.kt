package org.kobjects.kobalt26.transpiler.emit

object IdentifierMapper {
    fun toKotlinIdentifier(cobolName: String): String {
        val upper = cobolName.uppercase()
        val swapped = buildString(upper.length) {
            for (ch in upper) {
                append(
                    when (ch) {
                        '-' -> '_'
                        '_' -> '-'
                        else -> ch
                    }
                )
            }
        }
        val prefixed = if (swapped.isNotEmpty() && swapped[0].isDigit()) "_$swapped" else swapped
        return if ('-' in prefixed) "`$prefixed`" else prefixed
    }

    fun toCobolName(kotlinIdentifier: String): String {
        val unquoted = if (kotlinIdentifier.startsWith('`') && kotlinIdentifier.endsWith('`')) {
            kotlinIdentifier.substring(1, kotlinIdentifier.length - 1)
        } else {
            kotlinIdentifier
        }
        val unprefixed = if (unquoted.length >= 2 && unquoted[0] == '_' && unquoted[1].isDigit()) {
            unquoted.substring(1)
        } else {
            unquoted
        }
        return buildString(unprefixed.length) {
            for (ch in unprefixed) {
                append(
                    when (ch) {
                        '_' -> '-'
                        '-' -> '_'
                        else -> ch
                    }
                )
            }
        }
    }

    fun toClassName(cobolName: String): String {
        val parts = cobolName.uppercase().split('-', '_').filter { it.isNotEmpty() }
        val camel = parts.joinToString("") { part ->
            part.lowercase().replaceFirstChar { it.uppercaseChar() }
        }
        val base = if (camel.isNotEmpty() && camel[0].isDigit()) "G$camel" else camel
        return if (base == toKotlinIdentifier(cobolName)) "${base}Group" else base
    }
}
