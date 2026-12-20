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

    @Test
    fun transpilesCopybookLinkageAndCall() {
        val copybook = """
            |       01  ACCT-RECORD.
            |           05  ACCT-ID          PIC X(6).
            |           05  ACCT-BAL         PIC S9(7)V99 COMP-3.
        """.trimMargin()
        val callee = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. SUB-PROG.
            |       DATA DIVISION.
            |       LINKAGE SECTION.
            |       COPY ACCT-REC.
            |       01  LS-OUT               PIC X(2).
            |       PROCEDURE DIVISION USING ACCT-RECORD LS-OUT.
            |       0000-RUN.
            |           MOVE "OK" TO LS-OUT
            |           GOBACK.
        """.trimMargin()
        val caller = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. MAIN-PROG.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       COPY ACCT-REC.
            |       01  WS-OUT               PIC X(2).
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           CALL "SUB-PROG" USING ACCT-RECORD WS-OUT
            |           STOP RUN.
        """.trimMargin()

        val resolver: (String) -> String? = { if (it == "ACCT-REC") copybook else null }
        val (copyClass, copyKt) = checkNotNull(CobolTranspiler.transpileCopybook(copybook, "demo"))
        assertEquals("AcctRecord", copyClass)
        assertTrue(copyKt.contains("class AcctRecord : CobolGroup()"), copyKt)

        val calleeKt = CobolTranspiler.transpile(callee, "demo", copybookResolver = resolver)
        assertTrue(calleeKt.contains("val ACCT_RECORD by linkageGroup(::AcctRecord)"), calleeKt)
        assertTrue(
            calleeKt.contains(
                "override fun linkageParams(): List<CobolItem> = listOf(ACCT_RECORD, LS_OUT)"
            ),
            calleeKt,
        )
        assertTrue(calleeKt.contains("goback()"), calleeKt)

        val callerKt = CobolTranspiler.transpile(caller, "demo", copybookResolver = resolver)
        assertTrue(callerKt.contains("val ACCT_RECORD by group(::AcctRecord)"), callerKt)
        assertTrue(callerKt.contains("call(::SubProg, ACCT_RECORD, WS_OUT)"), callerKt)
    }

    @Test
    fun groupUsageIndexAndSignedLiteralFold() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. IDX-GRP.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  I-GRP USAGE IS INDEX.
            |           05  I-CHILD.
            |       01  WS-DEC PIC SV9(2) VALUE +.1.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           SET I-CHILD TO 3
            |           IF WS-DEC = +.1
            |               DISPLAY "OK"
            |           END-IF
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("class IGrp : CobolGroup()"), kt)
        assertTrue(kt.contains("val I_CHILD by cobolIndex()"), kt)
        assertTrue(kt.contains("setIndex(I_GRP.I_CHILD, to = 3)"), kt)
        assertTrue(kt.contains("WS_DEC.isEqualTo(BigDecimal(\"+.1\"))"), kt)
    }
}
