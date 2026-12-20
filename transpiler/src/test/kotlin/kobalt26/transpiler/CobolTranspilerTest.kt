package kobalt26.transpiler

import kobalt26.transpiler.frontend.CobolParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CobolTranspilerTest {

    @Test
    fun transpilesMinimalProgramWithRedefinesAndConditions() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. MINI-TEST.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  TX-RECORD.
            |           05  REC-TYPE         PIC X(1).
            |               88  TX-DETAIL    VALUE 'D'.
            |           05  RAW-PAYLOAD      PIC X(15).
            |           05  DETAIL-DATA REDEFINES RAW-PAYLOAD.
            |               10  TX-DATE      PIC 9(8).
            |               10  TX-AMOUNT    PIC S9(5)V99.
            |       01  WS-TOTAL             PIC S9(7)V99 COMP-3 VALUE 0.
            |       01  WS-OVF               PIC X(1) VALUE 'N'.
            |           88  OVF-HIT          VALUE 'Y'.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           IF TX-DETAIL
            |               ADD TX-AMOUNT TO WS-TOTAL ROUNDED
            |                   ON SIZE ERROR
            |                       SET OVF-HIT TO TRUE
            |               END-ADD
            |           END-IF
            |           STOP RUN.
        """.trimMargin()

        val ir = CobolParser.parse(cobol)
        assertEquals("MINI-TEST", ir.programId)
        assertEquals(3, ir.dataItems.size)
        assertEquals(1, ir.paragraphs.size)

        val kt = CobolTranspiler.transpile(cobol, packageName = "demo")
        assertTrue(kt.contains("class MiniTest("), kt)
        assertTrue(kt.contains("val DETAIL_DATA by redefines(RAW_PAYLOAD, ::DetailData)"), kt)
        assertTrue(kt.contains("val TX_DETAIL by cond88(REC_TYPE, \"D\")"), kt)
        assertTrue(kt.contains("var OVF_HIT by cond88(WS_OVF, \"Y\")"), kt)
        assertTrue(kt.contains("add(\n                TX_RECORD.DETAIL_DATA.TX_AMOUNT,"), kt)
        assertTrue(kt.contains("OVF_HIT = true"), kt)
    }
}
