package org.kobjects.kobalt26.transpiler

import org.kobjects.kobalt26.transpiler.frontend.CobolParser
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

    @Test
    fun notOnSizeErrorDoubleHyphenInlineTimesAndVaryingAfter() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. FIX-CHECK.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       77  TA--X PIC 9(3) VALUE 10.
            |       77  WS-FLG PIC X(1) VALUE "0".
            |       77  I PIC 9(2) VALUE 0.
            |       77  J PIC 9(2) VALUE 0.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           MULTIPLY 50 BY TA--X
            |               ON SIZE ERROR MOVE "1" TO WS-FLG
            |               NOT ON SIZE ERROR MOVE "2" TO WS-FLG.
            |           PERFORM 4 TIMES
            |               ADD 1 TO TA--X
            |           END-PERFORM
            |           PERFORM I TIMES
            |               ADD 1 TO TA--X
            |           END-PERFORM
            |           PERFORM 1000-STEP WITH TEST AFTER
            |               VARYING I FROM 1 BY 1 UNTIL I = 2
            |               AFTER J FROM 1 BY 1 UNTIL J = 2.
            |           STOP RUN.
            |       1000-STEP.
            |           ADD 1 TO TA--X.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("val TA__X by pic(\"9(3)\", value = 10)"), kt)
        assertTrue(kt.contains("onSizeError = {"), kt)
        assertTrue(kt.contains("notOnSizeError = {"), kt)
        assertTrue(kt.contains("performTimes(4) {"), kt)
        assertTrue(kt.contains("performTimes(I) {"), kt)
        assertTrue(kt.contains("clauses = listOf("), kt)
        assertTrue(kt.contains("varying(I, from = 1, by = 1, until = { I.isEqualTo(2) })"), kt)
        assertTrue(kt.contains("varying(J, from = 1, by = 1, until = { J.isEqualTo(2) })"), kt)
        assertTrue(kt.contains("testAfter = true,"), kt)
    }

    @Test
    fun lazyRemainderAndAllLiteralTranspile() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. REM-ALL.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  WS-REMS.
            |           05  WS-REM OCCURS 20 PIC 99.
            |       77  WS-ANS PIC 99 VALUE ZERO.
            |       77  WS-TXT PIC X(8) VALUE ALL "AB".
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           DIVIDE 6 INTO 100 GIVING WS-ANS REMAINDER WS-REM (WS-ANS).
            |           MOVE ALL "XYZ" TO WS-TXT.
            |           IF WS-TXT = ALL "XYZ"
            |               DISPLAY "OK"
            |           END-IF.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("import org.kobjects.kobalt26.runtime.data.allOf"), kt)
        assertTrue(kt.contains("val WS_TXT by pic(\"X(8)\", value = allOf(\"AB\"))"), kt)
        assertTrue(kt.contains("remainder = { WS_REMS.WS_REM[WS_ANS] }"), kt)
        assertTrue(kt.contains("move(allOf(\"XYZ\"), to = WS_TXT)"), kt)
        assertTrue(kt.contains("WS_TXT.isEqualTo(allOf(\"XYZ\"))"), kt)
    }

    @Test
    fun goToDependingNextSentenceAndContinue() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. FLOW-EXT.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       77  WS-SEL PIC 9 VALUE 2.
            |       77  WS-OUT PIC X(2) VALUE "  ".
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           IF WS-SEL = 1
            |               NEXT SENTENCE
            |           ELSE
            |               CONTINUE.
            |           IF WS-SEL = 2
            |               NEXT SENTENCE
            |           END-IF
            |           MOVE "NO" TO WS-OUT.
            |           GO TO 1000-A 2000-B DEPENDING ON WS-SEL.
            |           STOP RUN.
            |       1000-A.
            |           MOVE "A " TO WS-OUT
            |           STOP RUN.
            |       2000-B.
            |           MOVE "B " TO WS-OUT
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("run sentence@{"), kt)
        assertTrue(kt.contains("return@sentence"), kt)
        assertTrue(kt.contains("when (WS_SEL.intValue()) {"), kt)
        assertTrue(kt.contains("1 -> goTo(::_1000_A)"), kt)
        assertTrue(kt.contains("2 -> goTo(::_2000_B)"), kt)
    }

    @Test
    fun duplicateParagraphNamesNestedSearchAndVaryingField() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. SRCH-DUP.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  TBL-ROOT.
            |           05  OUTER OCCURS 3 INDEXED BY IX-1.
            |               10  INNER OCCURS 4 INDEXED BY IX-2.
            |                   15  CELL PIC X(2).
            |       77  WS-POS PIC 99 VALUE 1.
            |       PROCEDURE DIVISION.
            |       SEC-1 SECTION.
            |       DUP-PARA.
            |           SET IX-1 IX-2 TO 1
            |           SEARCH INNER VARYING WS-POS
            |               WHEN CELL (IX-1 IX-2) = "OK"
            |                   DISPLAY "HIT"
            |           END-SEARCH.
            |       SEC-2 SECTION.
            |       DUP-PARA.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("paragraph(::DUP_PARA)"), kt)
        assertTrue(kt.contains("paragraph(::DUP_PARA_2, name = \"DUP-PARA\")"), kt)
        assertTrue(kt.contains("fun DUP_PARA_2()"), kt)
        assertTrue(kt.contains("table = TBL_ROOT.OUTER[IX_1].INNER,"), kt)
        assertTrue(kt.contains("index = IX_2,"), kt)
        assertTrue(kt.contains("varying = WS_POS,"), kt)
    }

    @Test
    fun correspondingGroup88AndFillerGroup() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. CORR-DEMO.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  GRP-A.
            |           88  GRP-A-OK VALUE "AB100020".
            |           05  TAG       PIC X(2) VALUE "AB".
            |           05  AMT-1     PIC 9(3) VALUE 100.
            |           05  AMT-2     PIC 9(3) VALUE 020.
            |           05  FILLER REDEFINES AMT-2.
            |               10  AMT-2-HEAD PIC X.
            |               10  FILLER     PIC X(2).
            |           05  IGNORED   PIC 9 OCCURS 2.
            |       01  GRP-B.
            |           05  TAG       PIC X(2) VALUE "  ".
            |           05  AMT-1     PIC 9(3) VALUE 001.
            |           05  AMT-2     PIC 9(3) VALUE 002.
            |           05  IGNORED   PIC 9 OCCURS 2.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           IF GRP-A-OK
            |               DISPLAY AMT-2-HEAD
            |           END-IF.
            |           MOVE CORR GRP-A TO GRP-B.
            |           ADD CORRESPONDING GRP-A TO GRP-B ROUNDED
            |               ON SIZE ERROR
            |                   DISPLAY "OVF"
            |           END-ADD.
            |           SUBTRACT CORR GRP-A FROM GRP-B.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("val GRP_A_OK by cond88(GRP_A, \"AB100020\")"), kt)
        assertTrue(kt.contains("val FILLER_1 by redefines(AMT_2, ::Filler1)"), kt)
        assertTrue(kt.contains("display(GRP_A.FILLER_1.AMT_2_HEAD)"), kt)
        assertTrue(kt.contains("move(GRP_A.TAG, to = GRP_B.TAG)"), kt)
        assertTrue(kt.contains("move(GRP_A.AMT_1, to = GRP_B.AMT_1)"), kt)
        assertTrue(kt.contains("move(GRP_A.AMT_2, to = GRP_B.AMT_2)"), kt)
        assertTrue(!kt.contains("move(GRP_A.IGNORED"), kt)
        assertTrue(
            kt.contains("add(GRP_A.AMT_1, to = GRP_B.AMT_1, rounded = true, onSizeError ="),
            kt,
        )
        assertTrue(!kt.contains("add(GRP_A.TAG"), kt)
        assertTrue(kt.contains("subtract(GRP_A.AMT_1, from = GRP_B.AMT_1)"), kt)
        assertTrue(kt.contains("subtract(GRP_A.AMT_2, from = GRP_B.AMT_2)"), kt)
    }

    @Test
    fun duplicateSiblingCondition88AndFigurativeRanges() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. COND-DUP.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       77  F-1 PIC 9(5) VALUE 0.
            |           88  OK VALUE ZEROS THRU 10000.
            |       77  F-2 PIC X(4) VALUE "ABCD".
            |           88  OK VALUE LOW-VALUES THRU "ZZZZ".
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           SET OK OF F-2 TO TRUE.
            |           IF OK OF F-1
            |               DISPLAY "ONE"
            |           END-IF.
            |           IF OK OF F-2
            |               DISPLAY "TWO"
            |           END-IF.
            |           IF F-1 + 12 = 100
            |               DISPLAY "SUM"
            |           END-IF.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("val OK by cond88(F_1, thru(ZEROS, 10000))"), kt)
        assertTrue(kt.contains("var OK_2 by cond88(F_2, thru(LOW_VALUES, \"ZZZZ\"))"), kt)
        assertTrue(kt.contains("OK_2 = true"), kt)
        assertTrue(kt.contains("if (OK)"), kt)
        assertTrue(kt.contains("if (OK_2)"), kt)
        assertTrue(kt.contains("if ((F_1 + 12).isEqualTo(100))"), kt)
    }

    @Test
    fun leadingZeroGroupMoveAndLazyPerformVarying() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. LAZY-MOV.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  GRP.
            |           05  A PIC 99.
            |           05  B PIC 99.
            |       01  TBL.
            |           05  CELL PIC 99 OCCURS 5.
            |       77  NUM PIC 9(4).
            |       77  S1  PIC 9 VALUE 1.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           MOVE 0608 TO GRP NUM.
            |           PERFORM 1000-BODY VARYING CELL (S1) FROM 10 BY 20
            |               UNTIL CELL (S1) > 50.
            |           STOP RUN.
            |       1000-BODY.
            |           ADD 1 TO S1.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("move(\"0608\", to = GRP)"), kt)
        assertTrue(kt.contains("move(608, to = NUM)"), kt)
        assertTrue(kt.contains("variable = { TBL.CELL[S1] },"), kt)
        assertTrue(kt.contains("from = { 10 },"), kt)
        assertTrue(kt.contains("by = { 20 },"), kt)
    }

    @Test
    fun signInheritanceLeadingZeroCompareAndCollatingSequence() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. SIGN-COL.
            |       ENVIRONMENT DIVISION.
            |       CONFIGURATION SECTION.
            |       OBJECT-COMPUTER.
            |           TEST-MACHINE
            |           PROGRAM COLLATING SEQUENCE IS SEQ-1.
            |       SPECIAL-NAMES.
            |           ALPHABET SEQ-1 IS "F" "U" "N"
            |               ALSO HIGH-VALUE ALSO LOW-VALUE "Y".
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  GRP SIGN TRAILING.
            |           05  A PIC S9(4).
            |           05  SUB SIGN LEADING SEPARATE.
            |               10  B PIC S9(4).
            |               10  C PIC X(4).
            |       01  NUM-GRP.
            |           05  G1 PIC 9(4).
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           IF NUM-GRP = 0123
            |               DISPLAY "OK"
            |           END-IF.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(
            kt.contains(
                "encoding.withAlphabet(\"F\", \"U\", also(\"N\", HIGH_VALUES, LOW_VALUES), \"Y\")"
            ),
            kt,
        )
        assertTrue(kt.contains("val A by pic(\"S9(4)\")"), kt)
        assertTrue(kt.contains("val B by pic(\"S9(4)\", signMode = SignMode.LEADING_SEPARATE)"), kt)
        assertTrue(kt.contains("val C by pic(\"X(4)\")"), kt)
        assertTrue(kt.contains("if (NUM_GRP.isEqualTo(\"0123\"))"), kt)
    }

    @Test
    fun classSignSwitchesPowerAndAbbreviatedRelations() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. COND-FEAT.
            |       ENVIRONMENT DIVISION.
            |       CONFIGURATION SECTION.
            |       SPECIAL-NAMES.
            |           SWITCH-1 IS SW-1
            |               ON STATUS IS SW1-ON
            |               OFF STATUS IS SW1-OFF
            |           CLASS HEX-AD IS 66 THRU 69
            |           CLASS LETTERS-AD IS "A" THROUGH "D".
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       77  A     PIC S9(3) VALUE 5.
            |       77  B     PIC S9(3) VALUE 2.
            |       77  TXT   PIC X(4)  VALUE "ABCD".
            |       77  FLAG  PIC 9     VALUE 1.
            |           88  FLAG-OK VALUE 1.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           SET SW-1 TO ON.
            |           IF TXT IS HEX-AD AND TXT IS ALPHABETIC-UPPER
            |               DISPLAY "CLS"
            |           END-IF.
            |           IF 9 ** B + (10 - 5) IS POSITIVE AND ZERO - B IS NEGATIVE
            |               DISPLAY "SIGN"
            |           END-IF.
            |           IF A = 1 OR 2 AND 5
            |               DISPLAY "PREC"
            |           END-IF.
            |           IF A = 1 OR NOT GREATER THAN 5 AND 6
            |               DISPLAY "OP"
            |           END-IF.
            |           IF NOT A < 1 OR 2
            |               DISPLAY "NOT"
            |           END-IF.
            |           IF A = 5 AND NOT FLAG-OK AND SW1-ON
            |               DISPLAY "COND"
            |           END-IF.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("private val HEX_AD = cobolClass(alphabetThru(66, 69))"), kt)
        assertTrue(
            kt.contains("private val LETTERS_AD = cobolClass(alphabetThru(\"A\", \"D\"))"),
            kt,
        )
        assertTrue(kt.contains("private val SW1_ON: Boolean get() = switchState(\"SWITCH-1\")"), kt)
        assertTrue(
            kt.contains("private val SW1_OFF: Boolean get() = !switchState(\"SWITCH-1\")"),
            kt,
        )
        assertTrue(kt.contains("setSwitch(\"SWITCH-1\", true)"), kt)
        assertTrue(kt.contains("if ((TXT.isInClass(HEX_AD) && TXT.isAlphabeticUpper()))"), kt)
        assertTrue(kt.contains("if ((pow(9, B) + 10 - 5 > 0 && ZEROS - B < 0))"), kt)
        assertTrue(
            kt.contains("if ((A.isEqualTo(1) || (A.isEqualTo(2) && A.isEqualTo(5))))"),
            kt,
        )
        assertTrue(kt.contains("if ((A.isEqualTo(1) || (A <= 5 && A <= 6)))"), kt)
        assertTrue(kt.contains("if ((!(A < 1) || A < 2))"), kt)
        assertTrue(kt.contains("if (((A.isEqualTo(5) && !FLAG_OK) && SW1_ON))"), kt)
    }

    @Test
    fun continuationCurrencyDecimalCommaAndUnstringDelimiterCount() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. CONT-SPEC.
            |       ENVIRONMENT DIVISION.
            |       CONFIGURATION SECTION.
            |       SPECIAL-NAMES.
            |           CURRENCY SIGN IS "W"
            |           DECIMAL-POINT IS COMMA.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       77  WS-NUM PIC S9(
            |      -        6)V99 VALUE 123456,78.
            |       77  WS-ED  PIC W.WWW.WW9,99.
            |       77  WS-SRC PIC X(10) VALUE "A0B0C".
            |       77  WS-OUT PIC X(4).
            |       77  WS-DEL PIC X(2).
            |       77  WS-CNT PIC 99.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           MOVE 12,34 TO WS-ED.
            |           UNSTRING WS-SRC DELIMITED BY ZERO
            |               INTO WS-OUT DELIMITER IN WS-DEL COUNT IN WS-CNT.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(
            kt.contains(
                "val WS_NUM by pic(\"S9(6)V99\", value = BigDecimal(\"123456.78\"), " +
                    "currencySymbol = 'W', decimalPointIsComma = true)"
            ),
            kt,
        )
        assertTrue(kt.contains("move(BigDecimal(\"12.34\"), to = WS_ED)"), kt)
        assertTrue(kt.contains("import org.kobjects.kobalt26.runtime.ops.UnstringTarget"), kt)
        assertTrue(
            kt.contains("UnstringTarget(WS_OUT, delimiter = WS_DEL, count = WS_CNT)"),
            kt,
        )
    }

    @Test
    fun evaluateAlsoThruInitializeReplacingInspectMultiQualifiedParaAndDisplayUpon() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. CORE-EXT.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  GRP.
            |           05  A PIC A(3).
            |           05  N PIC 9(3).
            |       77  X PIC 99 VALUE 5.
            |       77  Y PIC X(4) VALUE "AABA".
            |       77  C1 PIC 99 VALUE 0.
            |       77  C2 PIC 99 VALUE 0.
            |       PROCEDURE DIVISION.
            |       SEC-1 SECTION.
            |       STEP.
            |           INITIALIZE GRP REPLACING ALPHABETIC DATA BY "ABC"
            |               NUMERIC BY 12.
            |           INSPECT Y TALLYING C1 FOR ALL "AA" "A"
            |               C2 FOR LEADING "A".
            |           EVALUATE X ALSO Y (X - 3 : 2)
            |               WHEN 1 THRU 10 ALSO "AB"
            |               WHEN NOT 99 ALSO ANY
            |                   DISPLAY X UPON SYS-OUT
            |               WHEN OTHER
            |                   CONTINUE
            |           END-EVALUATE.
            |           PERFORM STEP OF SEC-2.
            |           STOP RUN.
            |       SEC-2 SECTION.
            |       STEP.
            |           EXIT.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(
            kt.contains(
                "initialize(GRP, replacing = mapOf(" +
                    "InitializeCategory.ALPHABETIC to \"ABC\", InitializeCategory.NUMERIC to 12))"
            ),
            kt,
        )
        assertTrue(
            kt.contains(
                "InspectTallyClause(counter = C1, mode = InspectMode.ALL, pattern = \"AA\")"
            ),
            kt,
        )
        assertTrue(
            kt.contains(
                "InspectTallyClause(counter = C1, mode = InspectMode.ALL, pattern = \"A\")"
            ),
            kt,
        )
        assertTrue(
            kt.contains(
                "((X >= 1 && X <= 10) && Y.slice(X - 3, 2).isEqualTo(\"AB\")) " +
                    "|| !X.isEqualTo(99) -> {"
            ),
            kt,
        )
        assertTrue(kt.contains("display(X)"), kt)
        assertTrue(kt.contains("perform(::STEP_2)"), kt)
    }

    @Test
    fun level66RenamesScopingQualificationAndCorresponding() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. REN-TEST.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  SRC-REC.
            |           05  SPAN-A PIC X(5) VALUE "WRONG".
            |           05  KEEP   PIC XX   VALUE "OK".
            |       01  REC-1.
            |           05  GRP-A.
            |               10  F1   PIC 9(4).
            |               10  F2   PIC 9(4).
            |           05  KEEP     PIC XX.
            |       66  SPAN-A RENAMES F1 THRU F2.
            |       66  ALIAS-F1 RENAMES F1 OF REC-1.
            |       01  REC-2.
            |           05  G1       PIC XX.
            |           05  G2       PIC XXX.
            |       66  SPAN-A RENAMES G1 THROUGH G2.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           MOVE CORRESPONDING SRC-REC TO REC-1.
            |           MOVE 123456 TO SPAN-A OF REC-1.
            |           MOVE 1234 TO ALIAS-F1.
            |           IF ALIAS-F1 = 1234
            |               ADD 1 TO ALIAS-F1
            |           END-IF.
            |           IF SPAN-A OF REC-1 = 123456
            |               MOVE "HELLO" TO SPAN-A IN REC-2
            |           END-IF.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("val SPAN_A by renames(GRP_A.F1, thru = GRP_A.F2)"), kt)
        assertTrue(kt.contains("val ALIAS_F1 by renames(GRP_A.F1)"), kt)
        assertTrue(kt.contains("val SPAN_A by renames(G1, thru = G2)"), kt)
        assertTrue(kt.contains("move(SRC_REC.KEEP, to = REC_1.KEEP)"), kt)
        assertTrue(!kt.contains("move(SRC_REC.SPAN_A"), kt)
        assertTrue(kt.contains("move(\"123456\", to = REC_1.SPAN_A)"), kt)
        assertTrue(kt.contains("move(1234, to = REC_1.ALIAS_F1)"), kt)
        assertTrue(kt.contains("if (REC_1.ALIAS_F1.isEqualTo(1234))"), kt)
        assertTrue(kt.contains("if (REC_1.SPAN_A.isEqualTo(\"123456\"))"), kt)
        assertTrue(kt.contains("move(\"HELLO\", to = REC_2.SPAN_A)"), kt)
    }

    @Test
    fun searchAllCompositeKeysConditionAndNestedTable() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. SRCH-ALL.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       01  GRID.
            |           05  OUTER-ROW OCCURS 4 TIMES
            |               ASCENDING KEY IS K-OUT
            |               INDEXED BY I-OUT.
            |               10  K-OUT PIC X(2).
            |                   88  IS-BB VALUE "BB".
            |               10  INNER-ROW OCCURS 5
            |                   ASCENDING K1 K2
            |                   DESCENDING KEY IS K3
            |                   INDEXED I-IN.
            |                   15  K1 PIC 99.
            |                   15  K2 PIC X.
            |                   15  K3 PIC 99.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           SEARCH ALL OUTER-ROW END
            |               DISPLAY "MISS-OUT"
            |               WHEN IS-BB (I-OUT)
            |                   DISPLAY "HIT-OUT".
            |           SEARCH ALL INNER-ROW
            |               AT END DISPLAY "MISS-IN"
            |               WHEN K3 (I-OUT, I-IN) = 5
            |                AND "A" = K2 (I-OUT, I-IN)
            |                AND K1 (I-OUT, I-IN) EQUAL TO 10
            |                   DISPLAY "HIT-IN"
            |           END-SEARCH.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("table = GRID.OUTER_ROW,"), kt)
        assertTrue(kt.contains("compare = { GRID.OUTER_ROW[I_OUT].K_OUT.compareTo(\"BB\") },"), kt)
        assertTrue(kt.contains("table = GRID.OUTER_ROW[I_OUT].INNER_ROW,"), kt)
        assertTrue(kt.contains("index = I_IN,"), kt)
        val k1Idx = kt.indexOf("GRID.OUTER_ROW[I_OUT].INNER_ROW[I_IN].K1.compareTo(10)")
        val k2Idx = kt.indexOf("GRID.OUTER_ROW[I_OUT].INNER_ROW[I_IN].K2.compareTo(\"A\")")
        val k3Idx = kt.indexOf("-(GRID.OUTER_ROW[I_OUT].INNER_ROW[I_IN].K3.compareTo(5))")
        assertTrue(k1Idx in 0 until k2Idx && k2Idx < k3Idx, kt)
    }

    @Test
    fun occursDependingOnExternalAndNestedHoistedGroups() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. ODO-TEST.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       77  EXT-LEN PIC 99 VALUE 5.
            |       01  EXT-TBL.
            |           02  EXT-ROW OCCURS 1 TO 10 DEPENDING EXT-LEN
            |               INDEXED BY E-IX.
            |               03  EXT-VAL PIC XX.
            |       01  NESTED-REC.
            |           02  WRAP.
            |               03  SUB-LEN PIC 9 VALUE 3.
            |               03  INNER-GRP.
            |                   04  INNER-ITEM OCCURS 0 TO 9 TIMES
            |                       DEPENDING ON SUB-LEN
            |                       ASCENDING KEY INNER-ITEM
            |                       INDEXED BY I-IX PIC X.
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           SEARCH ALL INNER-ITEM
            |               WHEN INNER-ITEM (I-IX) = "A"
            |                   DISPLAY EXT-VAL (1)
            |           END-SEARCH.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("class ExtTbl(dep0: () -> CobolField) : CobolGroup()"), kt)
        assertTrue(kt.contains("val EXT_ROW by occurs(1..10, dep0, ::ExtRow)"), kt)
        assertTrue(kt.contains("val EXT_TBL by group({ ExtTbl({ EXT_LEN }) })"), kt)
        assertTrue(
            kt.contains("class OdoTest_InnerGrp(dep0: () -> CobolField) : CobolGroup()"),
            kt,
        )
        assertTrue(kt.contains("val INNER_ITEM by occurs(0..9, dep0, \"X\")"), kt)
        assertTrue(
            kt.contains("val INNER_GRP by group({ OdoTest_InnerGrp({ SUB_LEN }) })"),
            kt,
        )
    }

    @Test
    fun acceptStatementsInputAndDateTime() {
        val cobol = """
            |       IDENTIFICATION DIVISION.
            |       PROGRAM-ID. ACC-TEST.
            |       ENVIRONMENT DIVISION.
            |       CONFIGURATION SECTION.
            |       SPECIAL-NAMES.
            |           SYSIN IS CONSOLE-IN.
            |       DATA DIVISION.
            |       WORKING-STORAGE SECTION.
            |       77  LINE-BUF PIC X(20).
            |       77  D6       PIC 9(6).
            |       77  D8       PIC 9(8).
            |       77  DAY5     PIC 9(5).
            |       77  DAY7     PIC 9(7).
            |       77  DOW      PIC 9.
            |       77  TM       PIC 9(8).
            |       PROCEDURE DIVISION.
            |       0000-MAIN.
            |           ACCEPT LINE-BUF.
            |           ACCEPT LINE-BUF FROM CONSOLE-IN.
            |           ACCEPT D6 FROM DATE.
            |           ACCEPT D8 FROM DATE YYYYMMDD.
            |           ACCEPT DAY5 FROM DAY.
            |           ACCEPT DAY7 FROM DAY YYYYDDD.
            |           ACCEPT DOW FROM DAY-OF-WEEK.
            |           ACCEPT TM FROM TIME.
            |           STOP RUN.
        """.trimMargin()

        val kt = CobolTranspiler.transpile(cobol, "demo")
        assertTrue(kt.contains("import org.kobjects.kobalt26.runtime.proc.AcceptSource"), kt)
        assertTrue(kt.contains("accept(LINE_BUF)"), kt)
        assertTrue(kt.contains("accept(D6, from = AcceptSource.DATE)"), kt)
        assertTrue(kt.contains("accept(D8, from = AcceptSource.DATE_YYYYMMDD)"), kt)
        assertTrue(kt.contains("accept(DAY5, from = AcceptSource.DAY)"), kt)
        assertTrue(kt.contains("accept(DAY7, from = AcceptSource.DAY_YYYYDDD)"), kt)
        assertTrue(kt.contains("accept(DOW, from = AcceptSource.DAY_OF_WEEK)"), kt)
        assertTrue(kt.contains("accept(TM, from = AcceptSource.TIME)"), kt)
    }
}
