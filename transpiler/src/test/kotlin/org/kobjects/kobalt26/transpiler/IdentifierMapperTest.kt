package org.kobjects.kobalt26.transpiler

import org.kobjects.kobalt26.transpiler.emit.IdentifierMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class IdentifierMapperTest {

    @Test
    fun bijectionMatchesReadmeTable() {
        val cases = listOf(
            "WS-BALANCE" to "WS_BALANCE",
            "0000-MAIN" to "_0000_MAIN",
            "100" to "_100",
            "CLASS" to "CLASS",
            "WS_BALANCE" to "`WS-BALANCE`",
            "WS-A_B" to "`WS_A-B`",
            "0000_MAIN" to "`_0000-MAIN`",
        )
        for ((cobol, kotlin) in cases) {
            assertEquals(kotlin, IdentifierMapper.toKotlinIdentifier(cobol))
            assertEquals(cobol, IdentifierMapper.toCobolName(kotlin))
        }
    }

    @Test
    fun normalizesLowercaseCobolNames() {
        assertEquals("WS_BALANCE", IdentifierMapper.toKotlinIdentifier("ws-balance"))
        assertEquals("WS-BALANCE", IdentifierMapper.toCobolName("WS_BALANCE"))
    }
}
