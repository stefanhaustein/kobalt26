package org.kobjects.kobalt26.runtime

import org.kobjects.kobalt26.runtime.data.COMP
import org.kobjects.kobalt26.runtime.data.COMP_3
import org.kobjects.kobalt26.runtime.data.CobolGroup
import org.kobjects.kobalt26.runtime.data.HIGH_VALUES
import org.kobjects.kobalt26.runtime.data.LOW_VALUES
import org.kobjects.kobalt26.runtime.data.SPACES
import org.kobjects.kobalt26.runtime.data.allOf
import org.kobjects.kobalt26.runtime.data.thru
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.kobjects.kobalt26.runtime.proc.CobolProgram
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class EncodingAndDataTest {

    @Test
    fun ebcdicVsAsciiCollatingOrder() {
        class PairRec : CobolGroup() {
            val A by pic("X(1)", value = "9")
            val B by pic("X(1)", value = "A")
        }

        val asciiRec = PairRec().apply { bind(CobolEncoding.ASCII_IBM) }
        assertTrue(asciiRec.A < asciiRec.B, "In ASCII, '9' (0x39) < 'A' (0x41)")
        assertEquals(0x20.toByte(), CobolEncoding.ASCII_IBM.spaceByte)

        val ebcdicRec = PairRec().apply { bind(CobolEncoding.EBCDIC_1047) }
        assertTrue(ebcdicRec.A > ebcdicRec.B, "In EBCDIC, '9' (0xF9) > 'A' (0xC1)")
        assertEquals(0x40.toByte(), CobolEncoding.EBCDIC_1047.spaceByte)
    }

    @Test
    fun ebcdicAndAsciiZonedOverpunchBytes() {
        class SignedRec : CobolGroup() {
            val POS by pic("S9(3)", value = 125)
            val NEG by pic("S9(3)", value = -125)
            val NEG_ZERO by pic("S9(3)", value = 0)
        }

        val ebcdic = SignedRec().apply { bind(CobolEncoding.EBCDIC_037) }
        assertArrayEquals(
            byteArrayOf(0xF1.toByte(), 0xF2.toByte(), 0xC5.toByte()),
            ebcdic.POS.rawBytes(),
        )
        assertArrayEquals(
            byteArrayOf(0xF1.toByte(), 0xF2.toByte(), 0xD5.toByte()),
            ebcdic.NEG.rawBytes(),
        )
        assertEquals(BigDecimal("125"), ebcdic.POS.decimal())
        assertEquals(BigDecimal("-125"), ebcdic.NEG.decimal())
        assertEquals("125+", ebcdic.POS.displayString())
        assertEquals("125-", ebcdic.NEG.displayString())

        val ascii = SignedRec().apply { bind(CobolEncoding.ASCII_IBM) }
        assertEquals("12E", ascii.POS.stringValue())
        assertEquals("12N", ascii.NEG.stringValue())
        assertEquals("00{", ascii.NEG_ZERO.stringValue())
        assertEquals(BigDecimal("125"), ascii.POS.decimal())
        assertEquals(BigDecimal("-125"), ascii.NEG.decimal())
    }

    @Test
    fun comp3PackedDecimalLayout() {
        class PackedRec : CobolGroup() {
            val BAL by pic("S9(7)V99", usage = COMP_3, value = BigDecimal("1036.00"))
            val DEB by pic("S9(5)V99", usage = COMP_3, value = BigDecimal("-40.25"))
            val UNS by pic("9(3)", usage = COMP_3, value = 123)
        }

        val rec = PackedRec().apply { bind(CobolEncoding.EBCDIC_1047) }
        assertEquals(5, rec.BAL.byteLength)
        assertArrayEquals(
            byteArrayOf(0x00, 0x01, 0x03, 0x60, 0x0C),
            rec.BAL.rawBytes(),
        )
        assertEquals(4, rec.DEB.byteLength)
        assertArrayEquals(
            byteArrayOf(0x00, 0x04, 0x02, 0x5D),
            rec.DEB.rawBytes(),
        )
        assertEquals(2, rec.UNS.byteLength)
        assertArrayEquals(
            byteArrayOf(0x12, 0x3F),
            rec.UNS.rawBytes(),
        )
        assertEquals(BigDecimal("1036.00"), rec.BAL.decimal())
        assertEquals(BigDecimal("-40.25"), rec.DEB.decimal())
        assertEquals(BigDecimal("123"), rec.UNS.decimal())
    }

    @Test
    fun compBigEndianBinaryLayout() {
        class BinRec : CobolGroup() {
            val SMALL_POS by pic("S9(4)", usage = COMP, value = 258)
            val SMALL_NEG by pic("S9(4)", usage = COMP, value = -1)
            val MED by pic("S9(9)", usage = COMP, value = 0x01020304)
        }

        val rec = BinRec().apply { bind(CobolEncoding.EBCDIC_1047) }
        assertEquals(2, rec.SMALL_POS.byteLength)
        assertArrayEquals(byteArrayOf(0x01, 0x02), rec.SMALL_POS.rawBytes())
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xFF.toByte()), rec.SMALL_NEG.rawBytes())
        assertEquals(4, rec.MED.byteLength)
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x04), rec.MED.rawBytes())
        assertEquals(258, rec.SMALL_POS.intValue())
        assertEquals(-1, rec.SMALL_NEG.intValue())
        assertEquals(0x01020304, rec.MED.intValue())
    }

    private class DateRec : CobolGroup() {
        val FULL_DATE by pic("9(8)", value = "20261220")

        class Parts : CobolGroup() {
            val YEAR by pic("9(4)")
            val MONTH by pic("9(2)")
            val Q4 by cond88(MONTH, 10..12)
            val DAY by pic("9(2)")
        }
        val PARTS by redefines(FULL_DATE, ::Parts)

        val ITEMS by occurs(3, "X(4)")
        val FLAG by pic("X(1)", value = "N")
        var IS_SET by cond88(FLAG, "Y", falseValue = "N")
    }

    @Test
    fun redefinesAndOccursAndLevel88() {
        val rec = DateRec().apply { bind(CobolEncoding.EBCDIC_1047) }
        assertEquals(2026, rec.PARTS.YEAR.intValue())
        assertEquals(12, rec.PARTS.MONTH.intValue())
        assertEquals(20, rec.PARTS.DAY.intValue())
        assertTrue(rec.PARTS.Q4)

        rec.PARTS.MONTH.assignDecimal(BigDecimal("7"))
        assertFalse(rec.PARTS.Q4)
        assertEquals("20260720", rec.FULL_DATE.stringValue())

        rec.ITEMS[1].assignString("AB")
        rec.ITEMS[3].assignString("WXYZ9")
        assertEquals("AB  ", rec.ITEMS[1].stringValue())
        assertEquals("WXYZ", rec.ITEMS[3].stringValue())
        assertThrows(IllegalArgumentException::class.java) { rec.ITEMS[0] }
        assertThrows(IllegalArgumentException::class.java) { rec.ITEMS[4] }

        assertFalse(rec.IS_SET)
        rec.IS_SET = true
        assertTrue(rec.IS_SET)
        assertEquals("Y", rec.FLAG.stringValue())
        rec.IS_SET = false
        assertEquals("N", rec.FLAG.stringValue())
    }

    @Test
    fun roundingAndOnSizeErrorAndFiguratives() {
        val out = StringBuilder()

        class MathProg : CobolProgram(CobolEncoding.EBCDIC_1047, out) {
            val A by pic("S9(3)V99", value = BigDecimal("10.00"))
            val B by pic("S9(3)V99", value = BigDecimal("0.00"))
            val C by pic("S9(3)V99", value = BigDecimal("990.00"))
            val BUF by pic("X(4)")
            var OVF = false

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                compute(B, rounded = true) { A * 0.0055 } // 0.055 -> 0.06
                display("R1=", B)
                compute(B, rounded = false) { A * 0.0055 } // 0.055 -> 0.05
                display("T1=", B)
                add(20, to = C, onSizeError = { OVF = true }) // 1010.00 overflows 999.99
                display("C=", C, " OVF=", OVF)
                move(HIGH_VALUES, to = BUF)
                assertArrayEquals(
                    byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()),
                    BUF.rawBytes(),
                )
                move(LOW_VALUES, to = BUF)
                assertArrayEquals(byteArrayOf(0, 0, 0, 0), BUF.rawBytes())
                move(SPACES, to = BUF)
                assertArrayEquals(byteArrayOf(0x40, 0x40, 0x40, 0x40), BUF.rawBytes())
                stopRun()
            }
        }

        MathProg().run()
        assertEquals(
            "R1=00006+\nT1=00005+\nC=99000+ OVF=true\n",
            out.toString(),
        )
    }

    @Test
    fun groupLevelCondition88() {
        class CodeGroup : CobolGroup() {
            val PREFIX by pic("X(2)", value = "AB")
            val NUM by pic("X(2)", value = "12")
        }

        class Wrapper : CobolGroup() {
            val CODE by group(::CodeGroup)
            var IS_TARGET by cond88(CODE, "AB12")
            val IN_RANGE by cond88(CODE, "AA00".."AC99")
            val ALL_X by cond88(CODE, allOf("X"))
            val UP_TO_Z by cond88(CODE, thru(LOW_VALUES, "ZZZZ"))
        }

        val w = Wrapper()
        w.bind()
        assertTrue(w.IS_TARGET)
        assertTrue(w.IN_RANGE)
        assertFalse(w.ALL_X)
        assertTrue(w.UP_TO_Z)

        w.CODE.PREFIX.assignString("ZZ")
        assertFalse(w.IS_TARGET)
        assertFalse(w.IN_RANGE)

        w.IS_TARGET = true
        assertTrue(w.IS_TARGET)
        assertEquals("AB", w.CODE.PREFIX.stringValue())
        assertEquals("12", w.CODE.NUM.stringValue())
    }

    @Test
    fun tableLevelCondition88() {
        class TableHolder : CobolGroup() {
            val CELLS by occurs(3, "X")
            val IS_OK by cond88(CELLS, "Y")
            val IDX by cobolIndex()
        }

        val holder = TableHolder()
        holder.bind()
        assertFalse(holder.IS_OK[1])
        holder.IS_OK[2] = true
        assertFalse(holder.IS_OK[1])
        assertTrue(holder.IS_OK[2])
        assertEquals("Y", holder.CELLS[2].stringValue())

        holder.IDX.value = 2
        assertTrue(holder.IS_OK[holder.IDX])
    }
}
