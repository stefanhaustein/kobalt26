@file:Suppress("PropertyName", "FunctionName")

package org.kobjects.kobalt26.runtime

import org.kobjects.kobalt26.runtime.data.COMP_3
import org.kobjects.kobalt26.runtime.data.CobolGroup
import org.kobjects.kobalt26.runtime.data.HIGH_VALUES
import org.kobjects.kobalt26.runtime.data.InitializeCategory
import org.kobjects.kobalt26.runtime.data.LOW_VALUES
import org.kobjects.kobalt26.runtime.data.SPACES
import org.kobjects.kobalt26.runtime.data.SignMode
import org.kobjects.kobalt26.runtime.data.ZEROS
import org.kobjects.kobalt26.runtime.data.allOf
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.kobjects.kobalt26.runtime.encoding.alphabetThru
import org.kobjects.kobalt26.runtime.encoding.also
import org.kobjects.kobalt26.runtime.ops.InspectMode
import org.kobjects.kobalt26.runtime.ops.InspectTallyClause
import org.kobjects.kobalt26.runtime.ops.StringPart
import org.kobjects.kobalt26.runtime.ops.UnstringDelimiter
import org.kobjects.kobalt26.runtime.ops.UnstringTarget
import org.kobjects.kobalt26.runtime.proc.AcceptSource
import org.kobjects.kobalt26.runtime.proc.CobolProgram
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class EditedPicAndVerbsTest {

    @Test
    fun editedPictureFormattingMasks() {
        class MaskRec : CobolGroup() {
            val Z_TRAIL by pic("ZZZ,ZZ9.99-")
            val FLOAT_MINUS by pic("---,--9.99")
            val FLOAT_PLUS by pic("+++,++9.99")
            val FLOAT_DOLLAR_CR by pic("$$$,$$9.99CR")
            val CHECK_STAR by pic("***,**9.99")
            val BLANK_ZERO by pic("ZZZ,ZZ9.99", blankWhenZero = true)
            val DATE_SLASH by pic("99/99/9999")
        }

        val rec = MaskRec().apply { bind(CobolEncoding.EBCDIC_1047) }

        rec.Z_TRAIL.assignDecimal(BigDecimal("1234.50"))
        assertEquals("  1,234.50 ", rec.Z_TRAIL.displayString())
        rec.Z_TRAIL.assignDecimal(BigDecimal("-1234.50"))
        assertEquals("  1,234.50-", rec.Z_TRAIL.displayString())
        rec.Z_TRAIL.assignDecimal(BigDecimal("0.00"))
        assertEquals("      0.00 ", rec.Z_TRAIL.displayString())

        rec.FLOAT_MINUS.assignDecimal(BigDecimal("-123.45"))
        assertEquals("   -123.45", rec.FLOAT_MINUS.displayString())
        rec.FLOAT_MINUS.assignDecimal(BigDecimal("-0.50"))
        assertEquals("     -0.50", rec.FLOAT_MINUS.displayString())
        rec.FLOAT_MINUS.assignDecimal(BigDecimal("123.45"))
        assertEquals("    123.45", rec.FLOAT_MINUS.displayString())

        rec.FLOAT_PLUS.assignDecimal(BigDecimal("12.34"))
        assertEquals("    +12.34", rec.FLOAT_PLUS.displayString())
        rec.FLOAT_PLUS.assignDecimal(BigDecimal("-12.34"))
        assertEquals("    -12.34", rec.FLOAT_PLUS.displayString())

        rec.FLOAT_DOLLAR_CR.assignDecimal(BigDecimal("-45.60"))
        assertEquals("    $45.60CR", rec.FLOAT_DOLLAR_CR.displayString())
        rec.FLOAT_DOLLAR_CR.assignDecimal(BigDecimal("45.60"))
        assertEquals("    $45.60  ", rec.FLOAT_DOLLAR_CR.displayString())

        rec.CHECK_STAR.assignDecimal(BigDecimal("75.20"))
        assertEquals("*****75.20", rec.CHECK_STAR.displayString())

        rec.BLANK_ZERO.assignDecimal(BigDecimal("0.00"))
        assertEquals("          ", rec.BLANK_ZERO.displayString())
        rec.BLANK_ZERO.assignDecimal(BigDecimal("5.00"))
        assertEquals("      5.00", rec.BLANK_ZERO.displayString())

        rec.DATE_SLASH.assignDecimal(BigDecimal("12202026"))
        assertEquals("12/20/2026", rec.DATE_SLASH.displayString())
    }

    @Test
    fun multiplyDivideGivingRemainderAndInitialize() {
        val out = StringBuilder()

        class InitGroup : CobolGroup() {
            val LABEL by pic("X(4)", value = "ABCD")
            init { filler("X(2)", value = "--") }
            val NUM by pic("9(3)", value = 123)
        }

        class VerbProg : CobolProgram(CobolEncoding.EBCDIC_1047, out) {
            val A by pic("9(3)", value = 100)
            val B by pic("9(3)", value = 7)
            val Q by pic("9(3)", value = 0)
            val R by pic("9(3)", value = 0)
            val PROD by pic("9(5)V99", usage = COMP_3, value = 0)
            val DIV_ERR by pic("X(1)", value = "N")
            val G by group(::InitGroup)

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                divideBy(A, by = B, giving = Q, remainder = { R })
                display("Q=", Q, " R=", R)
                divideBy(A, by = 0, giving = Q, onSizeError = { move("Y", to = DIV_ERR) })
                display("Q2=", Q, " ERR=", DIV_ERR)
                multiply(A, by = 1.255, giving = PROD, rounded = true)
                display("PROD=", PROD)
                initialize(G)
                display("G=[", G, "]")
                stopRun()
            }
        }

        VerbProg().run()
        assertEquals(
            "Q=014 R=002\nQ2=014 ERR=Y\nPROD=0012550\nG=[    --000]\n",
            out.toString(),
        )
    }

    @Test
    fun scalingPAndAlphanumericEditedMasks() {
        class ScaleAndAlphaRec : CobolGroup() {
            val TINY by pic("SP(8)9", value = BigDecimal("0.000000007"))
            val LARGE by pic("9(3)P(4)", value = 1230000)
            val ALPHA_ED by pic("XXBXX0XX/XX")
        }

        val rec = ScaleAndAlphaRec().apply { bind(CobolEncoding.EBCDIC_1047) }
        assertEquals(1, rec.TINY.byteLength)
        assertEquals(0, BigDecimal("0.000000007").compareTo(rec.TINY.decimal()))
        assertEquals(3, rec.LARGE.byteLength)
        assertEquals(0, BigDecimal("1230000").compareTo(rec.LARGE.decimal()))

        rec.ALPHA_ED.assignString("ABCDEFGH")
        assertEquals("AB CD0EF/GH", rec.ALPHA_ED.displayString())
    }

    @Test
    fun editedPZeroByteIndexGroupZerosOperandAndAlphaIntCompare() {
        val out = StringBuilder()

        class IdxOnlyGroup : CobolGroup() {
            val IDX_CHILD by cobolIndex()
        }

        class EdgeProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val IDX_GRP by group(::IdxOnlyGroup)
            val ED_TRAIL_P by pic("ZZZPP")
            val ED_LEAD_P by pic("PPZZZ")
            val NUM_A by pic("9(4)", value = 12)
            val NUM_RES by pic("9(4)", value = 0)
            val ALPHA_DIGITS by pic("X(5)", value = "12345")

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                setIndex(IDX_GRP.IDX_CHILD, to = 4)
                move(12300, to = ED_TRAIL_P)
                move(BigDecimal("0.00123"), to = ED_LEAD_P)
                add(NUM_A, ZEROS, giving = NUM_RES)
                display(
                    "[", ED_TRAIL_P, "][", ED_LEAD_P, "]",
                    ":", NUM_RES,
                    ":", ALPHA_DIGITS.isEqualTo(12345),
                    ":", IDX_GRP.IDX_CHILD.isEqualTo(4),
                )
                stopRun()
            }
        }

        EdgeProg().run()
        assertEquals("[123][123]:0012:true:true\n", out.toString())
    }

    @Test
    fun divideLazyRemainderAndAllLiteral() {
        val out = StringBuilder()

        class RemGroup : CobolGroup() {
            val REM_TBL by occurs(20, "99")
        }

        class AlphaGroup : CobolGroup() {
            val CELLS by occurs(20, "XX")
        }

        class AllAndRemProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val REMS by group(::RemGroup)
            val QUOT by pic("99", value = 0)
            val ALPHA by pic("X(8)", value = allOf("ABC"))
            val GRP by group(::AlphaGroup)

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                divide(6, into = 100, giving = QUOT, remainder = { REMS.REM_TBL[QUOT] })
                move(allOf("XY"), to = GRP)
                display(
                    "Q=", QUOT,
                    " R=", REMS.REM_TBL[16],
                    " A=", ALPHA,
                    " EQ=", ALPHA.isEqualTo(allOf("ABC")),
                    " G=", GRP.CELLS[1], GRP.CELLS[20],
                )
                stopRun()
            }
        }

        AllAndRemProg().run()
        assertEquals("Q=16 R=04 A=ABCABCAB EQ=true G=XYXY\n", out.toString())
    }

    @Test
    fun deEditingMoveAndLazyPerformVarying() {
        val out = StringBuilder()

        class TblGroup : CobolGroup() {
            val VALS by occurs(5, "999", value = 0)
        }

        class DeEditAndVaryProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val ED1 by pic("\$(4)9.99CR")
            val NUM1 by pic("S9(4)V99")
            val ED2 by pic("--9B.99B99/99")
            val NUM2 by pic("S99V9(6)")
            val TBL by group(::TblGroup)
            val S1 by pic("9", value = 1)
            val STEP by pic("99", value = 10)

            override fun registerProcedure() {
                paragraph(::MAIN)
                paragraph(::BODY)
            }

            fun MAIN() {
                move(BigDecimal("-123.45"), to = ED1)
                move(ED1, to = NUM1)
                move(BigDecimal("-42.9876"), to = ED2)
                move(ED2, to = NUM2)
                performVarying(
                    ::BODY,
                    variable = { TBL.VALS[S1] },
                    from = { 10 },
                    by = { STEP },
                    until = { TBL.VALS[S1] > 30 },
                )
                display(
                    NUM1.decimal(), "|", NUM2.decimal(), "|",
                    S1.intValue(), "|", TBL.VALS[S1].intValue(),
                )
                stopRun()
            }

            fun BODY() {
                add(1, to = S1)
                multiply(2, by = STEP)
            }
        }

        DeEditAndVaryProg().run()
        assertEquals("-123.45|-42.987600|3|40\n", out.toString())
    }

    @Test
    fun notOnSizeErrorFractionalCommaAndSectionPerform() {
        val out = StringBuilder()

        class ThreeFixesProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val NUM by pic("99", value = 90)
            val OK_FLAG by pic("X", value = "N")
            val FRAC by pic(".9999/99999,99999,99")
            val ACC by pic("99", value = 0)

            override fun registerProcedure() {
                section(::MAIN_SEC)
                paragraph(::MAIN)
                section(::WORK_SEC)
                paragraph(::STEP_1)
                paragraph(::STEP_2)
                section(::END_SEC)
                paragraph(::FINISH)
            }

            fun MAIN_SEC() {}

            fun MAIN() {
                add(20, to = NUM, notOnSizeError = { move("Y", to = OK_FLAG) })
                move(BigDecimal(".0000926535897932"), to = FRAC)
                perform(::WORK_SEC)
                display(NUM, "|", OK_FLAG, "|", FRAC, "|", ACC)
                stopRun()
            }

            fun WORK_SEC() {}
            fun STEP_1() { add(3, to = ACC) }
            fun STEP_2() { add(4, to = ACC) }
            fun END_SEC() {}
            fun FINISH() { add(10, to = ACC) }
        }

        ThreeFixesProg().run()
        assertEquals("90|N|.0000/92653,58979,32|07\n", out.toString())
    }

    @Test
    fun justifiedRightGroupValueEditedValueAndFloatingFrac() {
        val out = StringBuilder()

        class ValGroup : CobolGroup() {
            val AMT by pic("\$999.99")
        }

        class EditEdgeProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val GRP by group(::ValGroup, value = "\$123.45")
            val JUST_F by pic("X(7)", justifiedRight = true)
            val AE_INIT by pic("ABA", value = "ABC")
            val AE_FIG by pic("XX0XXBXXX")
            val FLOAT_P by pic("+++++.++")
            val CHECK_Z1 by pic("\$.**")
            val CHECK_Z2 by pic("\$**.**CR")

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                val initVal = AE_INIT.stringValue()
                move("DEF", to = AE_INIT)
                move("ABCDE", to = JUST_F)
                move(SPACES, to = AE_FIG)
                move(BigDecimal("12.00"), to = FLOAT_P)
                move(ZEROS, to = CHECK_Z1)
                move(ZEROS, to = CHECK_Z2)
                display(
                    GRP.AMT, "|", JUST_F, "|", initVal, "|", AE_INIT, "|",
                    AE_FIG, "|", FLOAT_P, "|", CHECK_Z1, "|", CHECK_Z2,
                )
                stopRun()
            }
        }

        EditEdgeProg().run()
        assertEquals(
            "\$123.45|  ABCDE|ABC|D E|  0      |  +12.00|*.**|***." + "****\n",
            out.toString(),
        )
    }

    @Test
    fun signModesCheckProtectInsertAndSignStrippedCompare() {
        val out = StringBuilder()

        class SignAndCompareProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val LS by pic("S9(4)", value = 1001, signMode = SignMode.LEADING_SEPARATE)
            val LS_RAW by redefines(LS, "X(5)")
            val TS by pic("S9(4)", value = -234, signMode = SignMode.TRAILING_SEPARATE)
            val TS_RAW by redefines(TS, "X(5)")
            val LD by pic("S9(4)", value = -9127, signMode = SignMode.LEADING)
            val LD_RAW by redefines(LD, "X(4)")
            val STR_OUT by pic("X(6)", value = SPACES)
            val CHK_B by pic("-*B*99")
            val SNUM by pic("S9(6)", value = -123456)
            val ANUM by pic("X(6)", value = "123456")

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                move(-42, to = CHK_B)
                string(StringPart(LS, delimitedBy = "0"), into = STR_OUT)
                val eq = if (SNUM.isEqualTo(ANUM) && ANUM.isEqualTo(SNUM)) "EQ" else "NE"
                display(
                    LS_RAW, "|", TS_RAW, "|", LD_RAW, "|", LD.decimal(), "|",
                    STR_OUT.stringValue().trim(), "|", CHK_B, "|", eq,
                )
                stopRun()
            }
        }

        SignAndCompareProg().run()
        assertEquals("+1001|0234-|R127|-9127|+1|-***42|EQ\n", out.toString())
    }

    @Test
    fun programCollatingSequenceAlphabet() {
        val out = StringBuilder()

        class CollatingProg : CobolProgram(
            CobolEncoding.ASCII_IBM.withAlphabet(
                "F", "U", also("N", HIGH_VALUES, LOW_VALUES), "Y",
            ),
            out,
        ) {
            val F_FIELD by pic("X", value = "F")
            val U_FIELD by pic("X", value = "U")
            val N_FIELD by pic("X", value = "N")
            val NEW_LOW by pic("X", value = LOW_VALUES)

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                val results = listOf(
                    F_FIELD < U_FIELD,
                    U_FIELD < N_FIELD,
                    !N_FIELD.isEqualTo(HIGH_VALUES),
                    F_FIELD.isEqualTo(LOW_VALUES),
                    HIGH_VALUES > NEW_LOW,
                    NEW_LOW < HIGH_VALUES,
                    !HIGH_VALUES.isEqualTo(NEW_LOW),
                ).joinToString("") { if (it) "T" else "F" }
                display(results)
                stopRun()
            }
        }

        CollatingProg().run()
        assertEquals("TTTTTTT\n", out.toString())
    }

    @Test
    fun inspectStringUnstringOnOverpunchedSignedDisplay() {
        val out = StringBuilder()

        class SignedStringOpsProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val NUM by pic("S9(4)", value = -103)
            val CNT by pic("99", value = 0)
            val STR_OUT by pic("X(6)", value = SPACES)
            val PART1 by pic("X(4)", value = SPACES)
            val PART2 by pic("X(4)", value = SPACES)

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                inspectTallying(NUM, counter = CNT, mode = InspectMode.CHARACTERS)
                inspectReplacing(NUM, mode = InspectMode.ALL, pattern = "0", by = "9")
                string(StringPart(NUM), into = STR_OUT)
                unstring(
                    source = NUM,
                    delimiters = listOf(UnstringDelimiter("1")),
                    into = listOf(PART1, PART2),
                )
                display(
                    CNT.intValue(), "|", NUM.decimal(), "|", NUM.rawText(), "|",
                    STR_OUT.stringValue().trim(), "|", PART1.stringValue().trim(), "|",
                    PART2.stringValue().trim(),
                )
                stopRun()
            }
        }

        SignedStringOpsProg().run()
        assertEquals("4|-9193|919L|919L|9|9L\n", out.toString())
    }

    @Test
    fun classConditionsSwitchesAndExponentiation() {
        val out = StringBuilder()

        class ClassSwitchPowProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val NUM_U by pic("9(4)", value = 1234)
            val NUM_S by pic("S9(4)", value = -1234)
            val NUM_LS by pic("S9(4)", value = -42, signMode = SignMode.LEADING_SEPARATE)
            val NUM_P by pic("S9(4)", usage = COMP_3, value = -99)
            val BAD_NUM by pic("X(4)", value = "12A4")
            val ALPHA_U by pic("X(5)", value = "AB CD")
            val ALPHA_L by pic("X(5)", value = "ab cd")
            val ALPHA_M by pic("X(5)", value = "Ab Cd")
            val CLS_AD = cobolClass(alphabetThru(66, 69))
            val CLS_DA = cobolClass(alphabetThru("D", "A"))
            val VAL_AD by pic("X(5)", value = "ADCBA")
            val VAL_AE by pic("X(5)", value = "ADCBE")
            val TWO by pic("9", value = 2)

            private val ON_SW1: Boolean get() = switchState("SWITCH-1")
            private val OFF_SW1: Boolean get() = !switchState("SWITCH-1")

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                val before = "$ON_SW1/$OFF_SW1"
                setSwitch("SWITCH-1", false)
                val after = "$ON_SW1/$OFF_SW1"
                val flags = listOf(
                    NUM_U.isNumeric(),
                    NUM_S.isNumeric(),
                    NUM_LS.isNumeric(),
                    NUM_P.isNumeric(),
                    !BAD_NUM.isNumeric(),
                    ALPHA_U.isAlphabetic(),
                    ALPHA_U.isAlphabeticUpper(),
                    !ALPHA_U.isAlphabeticLower(),
                    ALPHA_L.isAlphabeticLower(),
                    !ALPHA_L.isAlphabeticUpper(),
                    ALPHA_M.isAlphabetic(),
                    !ALPHA_M.isAlphabeticUpper(),
                    VAL_AD.isInClass(CLS_AD),
                    VAL_AD.isInClass(CLS_DA),
                    !VAL_AE.isInClass(CLS_AD),
                    (pow(9, TWO) + (180 - 90)).isEqualTo(171),
                    (ZEROS - TWO) < 0,
                ).joinToString("") { if (it) "T" else "F" }
                display(before, "|", after, "|", flags)
                stopRun()
            }
        }

        val prog = ClassSwitchPowProg()
        prog.setSwitch("SWITCH-1", true)
        prog.run()
        assertEquals("true/false|false/true|TTTTTTTTTTTTTTTTT\n", out.toString())
    }

    @Test
    fun currencySignDecimalPointCommaAndUnstringDelimiterCount() {
        val out = StringBuilder()

        class SpecialEditAndUnstringProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val EURO_AMT by pic("9.999.999,99", decimalPointIsComma = true)
            val FLOAT_W by pic("WWWWW", currencySymbol = 'W', decimalPointIsComma = true)
            val FIXED_W by pic(
                "W9999",
                blankWhenZero = true,
                currencySymbol = 'W',
                decimalPointIsComma = true,
            )
            val FLOAT_LT by pic("<(3),<<<.99", currencySymbol = '<')
            val SRC by pic("X(12)", value = "AA,,BB;CCC  ")
            val T1 by pic("X(4)", value = SPACES)
            val D1 by pic("X(2)", value = SPACES)
            val C1 by pic("99", value = 0)
            val T2 by pic("X(4)", value = SPACES)
            val D2 by pic("X(2)", value = SPACES)
            val C2 by pic("99", value = 0)
            val T3 by pic("X(4)", value = SPACES)
            val D3 by pic("X(2)", value = "XX")
            val C3 by pic("99", value = 0)

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                move(BigDecimal("1234567.89"), to = EURO_AMT)
                move(12, to = FLOAT_W)
                move(0, to = FIXED_W)
                move(BigDecimal("1111.11"), to = FLOAT_LT)
                unstring(
                    source = SRC,
                    delimiters = listOf(
                        UnstringDelimiter(",", all = true),
                        UnstringDelimiter(";"),
                    ),
                    into = listOf(
                        UnstringTarget(T1, delimiter = D1, count = C1),
                        UnstringTarget(T2, delimiter = D2, count = C2),
                        UnstringTarget(T3, delimiter = D3, count = C3),
                    ),
                )
                display(
                    EURO_AMT, "|", FLOAT_W, "|[", FIXED_W, "]|", FLOAT_LT,
                    "|", T1, ":", D1, ":", C1,
                    "|", T2, ":", D2, ":", C2,
                    "|", T3, ":", D3, ":", C3,
                )
                stopRun()
            }
        }

        SpecialEditAndUnstringProg().run()
        assertEquals(
            "1.234.567,89|  W12|[     ]| <1,111.11" +
                "|AA  :, :02|BB  :; :02|CCC :  :05\n",
            out.toString(),
        )
    }

    @Test
    fun blankWhenZeroJustifiedInitializeReplacingAndMultiInspect() {
        val out = StringBuilder()

        class SrcGrp : CobolGroup() {
            init { filler("X(3)", value = "ABC") }
        }

        class MixGrp : CobolGroup() {
            val ALPHA_ONLY by pic("A(3)", value = "OLD")
            val ALNUM by pic("X(3)", value = "123")
            val NUM by pic("9(3)", value = 456)
            val ED_NUM by pic("ZZ9", value = "789")
        }

        class CoreRulesProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val BWZ_NUM by pic("9(4)", value = "0000", blankWhenZero = true)
            val JUST_INIT by pic("X(4)", value = "XY", justifiedRight = true)
            val JUST_TGT by pic("A(5)", justifiedRight = true)
            val SRC_GRP by group(::SrcGrp)
            val MIX by group(::MixGrp)
            val SIGNED_D by pic("S9(5)", value = -12345)
            val C1 by pic("99", value = 0)
            val C2 by pic("99", value = 0)
            val AABA by pic("X(4)", value = "AABA")
            val C3 by pic("99", value = 0)
            val C4 by pic("99", value = 0)
            val IDX by pic("9", value = 2)
            val WORD by pic("X(6)", value = "ABCDEF")

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                val initVal = JUST_INIT.stringValue()
                val bwzInit = BWZ_NUM.stringValue()
                move(ZEROS, to = BWZ_NUM)
                move(SRC_GRP, to = JUST_TGT)
                initialize(
                    MIX,
                    replacing = mapOf(
                        InitializeCategory.ALPHABETIC to "NEW",
                        InitializeCategory.NUMERIC to 7,
                    ),
                )
                inspectTallying(
                    SIGNED_D,
                    listOf(
                        InspectTallyClause(C1, InspectMode.ALL, pattern = "-"),
                        InspectTallyClause(C2, InspectMode.ALL, pattern = "5"),
                    ),
                )
                inspectTallying(
                    AABA,
                    listOf(
                        InspectTallyClause(C3, InspectMode.ALL, pattern = "AA"),
                        InspectTallyClause(C4, InspectMode.ALL, pattern = "A"),
                    ),
                )
                display(
                    "[", initVal, "]|[", bwzInit, "]|[", BWZ_NUM, "]|[", JUST_TGT, "]",
                    "|", MIX.ALPHA_ONLY, ":", MIX.ALNUM, ":", MIX.NUM, ":", MIX.ED_NUM,
                    "|", C1.intValue(), ":", C2.intValue(), ":", C3.intValue(), ":", C4.intValue(),
                    "|", WORD.slice(IDX + 1, IDX * 2 - 1),
                )
                stopRun()
            }
        }

        CoreRulesProg().run()
        assertEquals(
            "[XY  ]|[0000]|[    ]|[  ABC]|NEW:123:007:789|0:1:1:1|CDE\n",
            out.toString(),
        )
    }

    @Test
    fun level66RenamesAndScalarCompute() {
        val out = StringBuilder()

        class SubA : CobolGroup() {
            val A1 by pic("XX", value = "AB")
            val A2 by pic("999", value = 123)
        }

        class SubB : CobolGroup() {
            val B1 by pic("9(4)", value = 4500)
            val B2 by pic("**,***.99", value = "     0.00")
            val B3 by pic("XXXX", value = "WXYZ")
        }

        class RenamesRec : CobolGroup() {
            val SUB_A by group(::SubA)
            val SUB_B by group(::SubB)
            val REN_NUM by renames(SUB_B.B1)
            val REN_ED by renames(SUB_B.B2)
            val REN_GRP by renames(SUB_A)
            val REN_SPAN by renames(SUB_A.A2, thru = SUB_B.B1)
            val REN_ALL by renames(SUB_A, thru = SUB_B)
        }

        class RenamesProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val REC by group(::RenamesRec)
            val RES1 by pic("S9(4)", value = 0)
            val RES2 by pic("S9(4)", value = 0)
            val ZERO_DIV by pic("9", value = 0)
            val DIV_ERR by pic("X", value = "N")

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                add(500, to = REC.REN_NUM)
                move(234.5, to = REC.REN_ED)
                val spanBefore = REC.REN_SPAN.rawText()
                move("9991111", to = REC.REN_SPAN)
                compute(RES1) { REC.REN_NUM }
                compute(RES2) { -9 }
                compute(RES1, onSizeError = { move("Y", to = DIV_ERR) }) {
                    REC.REN_NUM / ZERO_DIV
                }
                display(
                    spanBefore, "|", REC.SUB_A.A2, "|", REC.SUB_B.B1,
                    "|", REC.SUB_B.B2, "|", REC.REN_GRP.rawText(),
                    "|", REC.REN_ALL.byteLength, "|", RES1.intValue(),
                    "|", RES2.intValue(), "|", DIV_ERR,
                )
                stopRun()
            }
        }

        RenamesProg().run()
        assertEquals(
            "1235000|999|1111|***234.50|AB999|22|1111|-9|Y\n",
            out.toString(),
        )
    }

    @Test
    fun acceptFromInputAndDateTimeSources() {
        val out = StringBuilder()

        class AcceptProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val SHORT_TXT by pic("X(8)")
            val TRUNC_NUM by pic("9(5)")
            val WIDE_BUF by pic("X(100)")
            val D6 by pic("9(6)")
            val D8 by pic("9(8)")
            val DAY5 by pic("9(5)")
            val DAY7 by pic("9(7)")
            val DOW by pic("9")
            val TM by pic("9(8)")

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                accept(SHORT_TXT)
                accept(TRUNC_NUM)
                accept(WIDE_BUF)
                accept(D6, from = AcceptSource.DATE)
                accept(D8, from = AcceptSource.DATE_YYYYMMDD)
                accept(DAY5, from = AcceptSource.DAY)
                accept(DAY7, from = AcceptSource.DAY_YYYYDDD)
                accept(DOW, from = AcceptSource.DAY_OF_WEEK)
                accept(TM, from = AcceptSource.TIME)
                display(
                    "[", SHORT_TXT, "]|", TRUNC_NUM, "|",
                    WIDE_BUF.slice(1, 5), "..", WIDE_BUF.slice(81, 20), "|",
                    D6, "|", D8, "|", DAY5, "|", DAY7, "|", DOW, "|", TM,
                )
                stopRun()
            }
        }

        val card1 = "A".repeat(80)
        val card2 = "B".repeat(20) + " ".repeat(60)
        val prog = AcceptProg().apply {
            setInput("HELLO\n0123456789\n$card1\n$card2\n")
            clock = Clock.fixed(Instant.parse("2026-03-15T09:05:07.420Z"), ZoneOffset.UTC)
        }
        prog.run()
        assertEquals(
            "[HELLO   ]|01234|AAAAA..${"B".repeat(20)}|" +
                "260315|20260315|26074|2026074|7|09050742\n",
            out.toString(),
        )
    }
}
