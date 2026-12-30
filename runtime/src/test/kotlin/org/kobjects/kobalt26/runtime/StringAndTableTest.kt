@file:Suppress("PropertyName", "FunctionName")

package org.kobjects.kobalt26.runtime

import org.kobjects.kobalt26.runtime.data.CobolField
import org.kobjects.kobalt26.runtime.data.CobolGroup
import org.kobjects.kobalt26.runtime.data.HIGH_VALUES
import org.kobjects.kobalt26.runtime.data.LOW_VALUES
import org.kobjects.kobalt26.runtime.data.SPACES
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.kobjects.kobalt26.runtime.ops.InspectMode
import org.kobjects.kobalt26.runtime.ops.StringPart
import org.kobjects.kobalt26.runtime.ops.UnstringDelimiter
import org.kobjects.kobalt26.runtime.proc.CobolProgram
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class StringAndTableTest {

    @Test
    fun sliceStringUnstringInspectAndSearchUnderEbcdic() {
        val out = StringBuilder()

        class CodeEntry : CobolGroup() {
            val CE_KEY by pic("X(3)")
            val CE_NAME by pic("X(6)")
        }

        class CodeTable : CobolGroup() {
            val CODE_ENTRY by occurs(3, ::CodeEntry)
        }

        class OpsProg : CobolProgram(CobolEncoding.EBCDIC_1047, out) {
            val TEXT by pic("X(8)", value = "ABCDEFGH")
            val FIRST by pic("X(6)", value = "ADA   ")
            val LAST by pic("X(8)", value = "LOVELACE")
            val JOINED by pic("X(15)", value = SPACES)
            val PTR by pic("9(2)", value = 1)
            val CSV by pic("X(12)", value = "ONE,TWO;3   ")
            val P1 by pic("X(4)", value = SPACES)
            val P2 by pic("X(4)", value = SPACES)
            val P3 by pic("X(4)", value = SPACES)
            val TALLY by pic("9(2)", value = 0)
            val WORK by pic("X(10)", value = "00a-b-c:ab")
            val LEAD_Z by pic("9(2)", value = 0)
            val CODE_TABLE by group(::CodeTable)
            val C_IDX by cobolIndex()
            val FOUND by pic("X(6)", value = SPACES)

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                move("99", to = TEXT.slice(3, 2))
                display("SL=", TEXT, ":", TEXT.slice(5))

                string(
                    StringPart(FIRST, delimitedBy = SPACES),
                    StringPart("-"),
                    StringPart(LAST, delimitedBy = SPACES),
                    into = JOINED,
                    pointer = PTR,
                )
                display("STR=[", JOINED, "] PTR=", PTR)

                unstring(
                    source = CSV,
                    delimiters = listOf(UnstringDelimiter(","), UnstringDelimiter(";")),
                    into = listOf(P1, P2, P3),
                    tallying = TALLY,
                )
                display("UN=[", P1, "|", P2, "|", P3, "] T=", TALLY)

                inspectTallying(WORK, counter = LEAD_Z, mode = InspectMode.LEADING, pattern = "0")
                inspectReplacing(WORK, mode = InspectMode.ALL, pattern = "-", by = "/")
                inspectConverting(WORK, from = "abc", to = "XYZ", before = ":")
                display("INS=[", WORK, "] Z=", LEAD_Z)

                move("USD", to = CODE_TABLE.CODE_ENTRY[1].CE_KEY)
                move("DOLLAR", to = CODE_TABLE.CODE_ENTRY[1].CE_NAME)
                move("EUR", to = CODE_TABLE.CODE_ENTRY[2].CE_KEY)
                move("EURO", to = CODE_TABLE.CODE_ENTRY[2].CE_NAME)
                move("GBP", to = CODE_TABLE.CODE_ENTRY[3].CE_KEY)
                move("POUND", to = CODE_TABLE.CODE_ENTRY[3].CE_NAME)

                setIndex(C_IDX, to = 1)
                search(
                    table = CODE_TABLE.CODE_ENTRY,
                    index = C_IDX,
                    atEnd = { move("NONE", to = FOUND) },
                    whenBranches = listOf(
                        { CODE_TABLE.CODE_ENTRY[C_IDX].CE_KEY.isEqualTo("EUR") } to {
                            move(CODE_TABLE.CODE_ENTRY[C_IDX].CE_NAME, to = FOUND)
                        },
                    ),
                )
                display("F1=[", FOUND, "]")

                setIndex(C_IDX, to = 1)
                search(
                    table = CODE_TABLE.CODE_ENTRY,
                    index = C_IDX,
                    atEnd = { move("NONE", to = FOUND) },
                    whenBranches = listOf(
                        { CODE_TABLE.CODE_ENTRY[C_IDX].CE_KEY.isEqualTo("JPY") } to {
                            move(CODE_TABLE.CODE_ENTRY[C_IDX].CE_NAME, to = FOUND)
                        },
                    ),
                )
                display("F2=[", FOUND, "]")
                stopRun()
            }
        }

        OpsProg().run()
        assertEquals(
            "SL=AB99EFGH:EFGH\n" +
                "STR=[ADA-LOVELACE   ] PTR=13\n" +
                "UN=[ONE |TWO |3   ] T=03\n" +
                "INS=[00X/Y/Z:ab] Z=02\n" +
                "F1=[EURO  ]\n" +
                "F2=[NONE  ]\n",
            out.toString(),
        )
    }

    @Test
    fun relativeSubscriptsGroupMoveAndLhsFigurativeComparisons() {
        val out = StringBuilder()

        class PairGroup : CobolGroup() {
            val A by pic("9")
            val B by pic("9")
        }

        class TabGroup : CobolGroup() {
            val ELEM by occurs(5, "99")
        }

        class EdgeProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val TAB by group(::TabGroup)
            val PAIR by group(::PairGroup)
            val SUB by pic("9", value = 2)
            val LOW_CH by pic("X", value = LOW_VALUES)
            val DEC by pic("SV9", value = BigDecimal("+.1"))

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                move(42, to = TAB.ELEM[SUB + 1])
                move(19, to = PAIR)
                val hiGt = HIGH_VALUES > LOW_CH
                val hiEq = HIGH_VALUES.isEqualTo(LOW_CH)
                val decEq = DEC.isEqualTo(+(BigDecimal(".1")))
                display(TAB.ELEM[3], ":", PAIR.A, PAIR.B, ":", hiGt, ":", hiEq, ":", decEq)
                stopRun()
            }
        }

        EdgeProg().run()
        assertEquals("42:19:true:false:true\n", out.toString())
    }

    @Test
    fun searchVaryingFieldAndGroupNumberCompare() {
        val out = StringBuilder()

        class Row : CobolGroup() {
            val CODE by pic("X(2)")
        }

        class NumGroup : CobolGroup() {
            val HI by pic("X(2)", value = "12")
            val LO by pic("X(2)", value = "34")
        }

        class SearchProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val TBL by occurs(4, ::Row)
            val IDX by cobolIndex()
            val POS by pic("99", value = 1)
            val GRP by group(::NumGroup)

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                move("AA", to = TBL[1].CODE)
                move("BB", to = TBL[2].CODE)
                move("CC", to = TBL[3].CODE)
                move("DD", to = TBL[4].CODE)
                setIndex(IDX, to = 1)
                move(1, to = POS)
                search(
                    table = TBL,
                    index = IDX,
                    varying = POS,
                    whenBranches = listOf(
                        ({ TBL[IDX].CODE.isEqualTo("CC") } to {
                            display("FOUND=", POS, ":", IDX.value)
                        }),
                    ),
                )
                display("EQ=", GRP.isEqualTo(1234), ":", 1234.isEqualTo(GRP))
                stopRun()
            }
        }

        SearchProg().run()
        assertEquals("FOUND=03:3\nEQ=true:true\n", out.toString())
    }

    @Test
    fun searchAllCompositeAscendingAndDescendingKeys() {
        val out = StringBuilder()

        class Entry : CobolGroup() {
            val K1 by pic("99")
            val K2 by pic("XX")
            val PAYLOAD by pic("X(4)")
        }

        class BinarySearchProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val TBL by occurs(6, ::Entry)
            val IDX by cobolIndex()

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                // Sorted by K1 ascending, K2 descending
                val rows = listOf(
                    Triple(10, "ZZ", "R001"),
                    Triple(10, "AA", "R002"),
                    Triple(20, "YY", "R003"),
                    Triple(20, "MM", "R004"),
                    Triple(20, "BB", "R005"),
                    Triple(30, "CC", "R006"),
                )
                rows.forEachIndexed { i, (k1, k2, payload) ->
                    move(k1, to = TBL[i + 1].K1)
                    move(k2, to = TBL[i + 1].K2)
                    move(payload, to = TBL[i + 1].PAYLOAD)
                }
                searchAll(
                    table = TBL,
                    index = IDX,
                    atEnd = { display("MISS1") },
                    compare = {
                        var cmp = TBL[IDX].K1.compareTo(20)
                        if (cmp == 0) cmp = -(TBL[IDX].K2.compareTo("MM"))
                        cmp
                    },
                    onFound = { display("HIT1=", IDX.value, ":", TBL[IDX].PAYLOAD) },
                )
                searchAll(
                    table = TBL,
                    index = IDX,
                    atEnd = { display("MISS2") },
                    compare = {
                        var cmp = TBL[IDX].K1.compareTo(20)
                        if (cmp == 0) cmp = -(TBL[IDX].K2.compareTo("XX"))
                        cmp
                    },
                    onFound = { display("HIT2=", IDX.value) },
                )
                stopRun()
            }
        }

        BinarySearchProg().run()
        assertEquals("HIT1=4:R004\nMISS2\n", out.toString())
    }

    @Test
    fun occursDependingOnDynamicLengthMoveSearchAndStringOps() {
        val out = StringBuilder()

        class OdoTail(dep0: () -> CobolField) : CobolGroup() {
            val ITEM by occurs(0..6, dep0, "X")
        }

        class OdoEnvelope : CobolGroup() {
            val CNT by pic("9", value = 6)
            val HDR by pic("X(4)", value = "HDR:")
            val TAIL by group({ OdoTail({ CNT }) })
        }

        class OdoProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val SRC by group(::OdoEnvelope)
            val DST by group(::OdoEnvelope)
            val FIXED by pic("X(11)", value = SPACES)
            val JOINED by pic("X(12)", value = SPACES)
            val PART1 by pic("X(5)", value = SPACES)
            val PART2 by pic("X(6)", value = SPACES)
            val TALLY by pic("99", value = 0)
            val IDX by cobolIndex()

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                move("ABCDEF", to = SRC.TAIL)
                move(3, to = SRC.CNT)

                // Sending length is 1 + 4 + 3 = 8; comparison pads shorter operand with spaces
                val eqPadded = SRC.isEqualTo("3HDR:ABC   ")
                move(SRC, to = FIXED)

                // INSPECT operates only on the active 3 elements
                inspectTallying(SRC.TAIL, counter = TALLY, mode = InspectMode.ALL, pattern = "E")
                inspectReplacing(SRC.TAIL, mode = InspectMode.ALL, pattern = "B", by = "X")

                // STRING / UNSTRING respect dynamic sending length
                string(
                    StringPart("["),
                    StringPart(SRC.TAIL),
                    StringPart("]"),
                    into = JOINED,
                )
                unstring(source = SRC, into = listOf(PART1, PART2))

                // Receiving group that does NOT contain its ODO object uses current length (3)
                move("123456", to = SRC.TAIL)
                // Active bytes 1..3 became "123"; inactive bytes 4..6 remain "DEF"
                move(6, to = SRC.CNT)
                val afterExternalWrite = SRC.TAIL.rawText()

                // Receiving group that CONTAINS its ODO object uses maximum length (11)
                move(2, to = DST.CNT)
                move(SRC, to = DST)
                val dstFull = DST.TAIL.rawText()

                // SEARCH and SEARCH ALL use current dynamic table size
                move(3, to = DST.CNT)
                setIndex(IDX, to = 1)
                var linFound = false
                search(
                    table = DST.TAIL.ITEM,
                    index = IDX,
                    atEnd = { linFound = false },
                    whenBranches = listOf(
                        ({ DST.TAIL.ITEM[IDX].isEqualTo("E") } to { linFound = true }),
                    ),
                )
                var binFound = false
                searchAll(
                    table = DST.TAIL.ITEM,
                    index = IDX,
                    atEnd = { binFound = false },
                    compare = { DST.TAIL.ITEM[IDX].compareTo("E") },
                    onFound = { binFound = true },
                )
                // Size 0 table immediately hits AT END
                move(0, to = DST.CNT)
                var zeroBinFound = true
                searchAll(
                    table = DST.TAIL.ITEM,
                    index = IDX,
                    atEnd = { zeroBinFound = false },
                    compare = { DST.TAIL.ITEM[IDX].compareTo("1") },
                    onFound = { zeroBinFound = true },
                )

                display(
                    eqPadded, "|", FIXED, "|", TALLY, "|", JOINED, "|",
                    PART1, "|", PART2, "|", afterExternalWrite, "|", dstFull, "|",
                    linFound, ":", binFound, ":", zeroBinFound,
                )
                stopRun()
            }
        }

        OdoProg().run()
        assertEquals(
            "true|3HDR:ABC   |00|[AXC]       |3HDR:|AXC   |123DEF|123DEF|false:false:false\n",
            out.toString(),
        )
    }
}
