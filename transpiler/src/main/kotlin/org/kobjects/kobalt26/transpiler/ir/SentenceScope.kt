package org.kobjects.kobalt26.transpiler.ir

internal object SentenceScope {
    fun wrapIfNeeded(sentence: List<StatementIr>): List<StatementIr> =
        if (needsSentenceBlock(sentence)) {
            listOf(StatementIr.SentenceBlock(sentence))
        } else {
            sentence
        }

    private fun needsSentenceBlock(sentence: List<StatementIr>): Boolean {
        if (sentence.none(::containsNextSentence)) return false
        if (sentence.dropLast(1).any(::containsNextSentence)) return true
        return !isTailNextSentenceOnly(sentence.last())
    }

    private fun isTailNextSentenceOnly(stmt: StatementIr): Boolean = when (stmt) {
        is StatementIr.NextSentence -> true
        is StatementIr.If, is StatementIr.Search, is StatementIr.SearchAll ->
            stmt.childStatementLists().all { branch ->
            branch.dropLast(1).none(::containsNextSentence) &&
                (branch.isEmpty() || isTailNextSentenceOnly(branch.last()))
        }
        else -> !containsNextSentence(stmt)
    }

    private fun containsNextSentence(stmt: StatementIr): Boolean =
        stmt is StatementIr.NextSentence ||
            stmt.childStatementLists().any { list -> list.any(::containsNextSentence) }
}
