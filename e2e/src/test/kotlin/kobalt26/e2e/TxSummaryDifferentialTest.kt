@file:Suppress("PropertyName")

package kobalt26.e2e

import kobalt26.e2e.generated.TxSummary
import kobalt26.runtime.data.COMP
import kobalt26.runtime.data.COMP_3
import kobalt26.runtime.data.CobolGroup
import kobalt26.runtime.data.SPACES
import kobalt26.runtime.encoding.CobolEncoding
import kobalt26.runtime.proc.CobolProgram
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TxSummaryProgram(
    encoding: CobolEncoding = CobolEncoding.ASCII_IBM,
    output: Appendable = System.out,
) : CobolProgram(encoding, output) {

    class TxTable : CobolGroup() {
        val TX_ENTRY by occurs(6, "X(17)")
    }
    val TX_TABLE by group(::TxTable)

    class TxRecord : CobolGroup() {
        val REC_TYPE by pic("X(1)")
        val REC_HEADER by cond88(REC_TYPE, "H")
        val REC_DETAIL by cond88(REC_TYPE, "D")
        val RAW_PAYLOAD by pic("X(16)")

        class HeaderData : CobolGroup() {
            val BATCH_ID by pic("X(6)")
            val BATCH_DATE by pic("9(8)")
            init { filler("X(2)") }
        }
        val HEADER_DATA by redefines(RAW_PAYLOAD, ::HeaderData)

        class DetailData : CobolGroup() {
            val TX_DATE by pic("9(8)")

            class TxDateParts : CobolGroup() {
                val TX_YEAR by pic("9(4)")
                val TX_MONTH by pic("9(2)")
                val Q4_MONTH by cond88(TX_MONTH, 10..12)
                val TX_DAY by pic("9(2)")
            }
            val TX_DATE_PARTS by redefines(TX_DATE, ::TxDateParts)

            val TX_KIND by pic("X(1)")
            val TX_CREDIT by cond88(TX_KIND, "C")
            val TX_DEBIT by cond88(TX_KIND, "D")
            val TX_AMOUNT by pic("9(5)V99")
        }
        val DETAIL_DATA by redefines(RAW_PAYLOAD, ::DetailData)
    }
    val TX_RECORD by group(::TxRecord)

    class WsCounters : CobolGroup() {
        val WS_IDX by pic("S9(4)", usage = COMP, value = 0)
        val WS_COUNT by pic("S9(4)", usage = COMP, value = 6)
        val WS_OK_COUNT by pic("9(3)", value = 0)
        val WS_SKIP_COUNT by pic("9(3)", value = 0)
        val WS_Q4_COUNT by pic("9(3)", value = 0)
    }
    val WS_COUNTERS by group(::WsCounters)

    class WsTotals : CobolGroup() {
        val WS_BALANCE by pic("S9(7)V99", usage = COMP_3, value = 0)
        val WS_DEBIT_NET by pic("S9(5)V99", usage = COMP_3, value = 0)
        val WS_FEE by pic("S9(5)V99", usage = COMP_3, value = 0)
        val WS_TOTAL_FEES by pic("S9(7)V99", usage = COMP_3, value = 0)
        val WS_SMALL_CAP by pic("S9(3)V99", value = 0)
        val WS_OVERFLOW by pic("X(1)", value = "N")
        var OVERFLOW_HIT by cond88(WS_OVERFLOW, "Y")
    }
    val WS_TOTALS by group(::WsTotals)

    val WS_BATCH_LABEL by pic("X(6)", value = SPACES)
    val WS_LAST_PREFIX by pic("X(10)", value = SPACES)

    val _0000_MAIN by paragraph {
        perform(_1000_LOAD_DATA)
        perform(_2000_PROCESS_ALL)
        goTo(_3000_SUMMARY)
    }

    val _1000_LOAD_DATA by paragraph {
        move("HBCH00120261220  ", to = TX_TABLE.TX_ENTRY[1])
        move("D20261201C0012550", to = TX_TABLE.TX_ENTRY[2])
        move("D20260702D0004025", to = TX_TABLE.TX_ENTRY[3])
        move("X99999999?0000000", to = TX_TABLE.TX_ENTRY[4])
        move("D20261203C0095075", to = TX_TABLE.TX_ENTRY[5])
        move("D20261204Z0001000", to = TX_TABLE.TX_ENTRY[6])
    }

    val _2000_PROCESS_ALL by paragraph {
        performVarying(
            _2100_PROCESS_TX,
            thru = _2100_PROCESS_TX_EXIT,
            variable = WS_COUNTERS.WS_IDX,
            from = 1,
            by = 1,
            until = { WS_COUNTERS.WS_IDX > WS_COUNTERS.WS_COUNT },
        )
    }

    val _2100_PROCESS_TX by paragraph {
        move(TX_TABLE.TX_ENTRY[WS_COUNTERS.WS_IDX], to = TX_RECORD)
        if (TX_RECORD.REC_HEADER) {
            move(TX_RECORD.HEADER_DATA.BATCH_ID, to = WS_BATCH_LABEL)
            goTo(_2100_PROCESS_TX_EXIT)
        }
        if (!TX_RECORD.REC_DETAIL) {
            add(1, to = WS_COUNTERS.WS_SKIP_COUNT)
            goTo(_2100_PROCESS_TX_EXIT)
        }
        if (TX_RECORD.DETAIL_DATA.TX_DATE_PARTS.Q4_MONTH) {
            add(1, to = WS_COUNTERS.WS_Q4_COUNT)
        }
        move(TX_RECORD, to = WS_LAST_PREFIX)
        when {
            TX_RECORD.DETAIL_DATA.TX_CREDIT -> {
                add(TX_RECORD.DETAIL_DATA.TX_AMOUNT, to = WS_TOTALS.WS_BALANCE)
                compute(WS_TOTALS.WS_FEE, rounded = true) {
                    TX_RECORD.DETAIL_DATA.TX_AMOUNT * 0.035
                }
                add(WS_TOTALS.WS_FEE, to = WS_TOTALS.WS_TOTAL_FEES)
                add(
                    TX_RECORD.DETAIL_DATA.TX_AMOUNT,
                    to = WS_TOTALS.WS_SMALL_CAP,
                    onSizeError = { WS_TOTALS.OVERFLOW_HIT = true },
                )
                add(1, to = WS_COUNTERS.WS_OK_COUNT)
            }
            TX_RECORD.DETAIL_DATA.TX_DEBIT -> {
                subtract(TX_RECORD.DETAIL_DATA.TX_AMOUNT, from = WS_TOTALS.WS_BALANCE)
                subtract(TX_RECORD.DETAIL_DATA.TX_AMOUNT, from = WS_TOTALS.WS_DEBIT_NET)
                add(1, to = WS_COUNTERS.WS_OK_COUNT)
            }
            else -> {
                add(1, to = WS_COUNTERS.WS_SKIP_COUNT)
            }
        }
    }

    val _2100_PROCESS_TX_EXIT by paragraph {
        exit()
    }

    val _3000_SUMMARY by paragraph {
        display("BATCH=", WS_BATCH_LABEL)
        display(
            "OK=", WS_COUNTERS.WS_OK_COUNT,
            " SKIP=", WS_COUNTERS.WS_SKIP_COUNT,
            " Q4=", WS_COUNTERS.WS_Q4_COUNT,
        )
        display("BAL=", WS_TOTALS.WS_BALANCE, " DEB=", WS_TOTALS.WS_DEBIT_NET)
        display("FEES=", WS_TOTALS.WS_TOTAL_FEES)
        display("CAP=", WS_TOTALS.WS_SMALL_CAP, " OVF=", WS_TOTALS.WS_OVERFLOW)
    }

    val _3100_SUMMARY_FOOTER by paragraph {
        display("LAST=", WS_LAST_PREFIX)
        stopRun()
    }
}

class TxSummaryDifferentialTest {

    @Test
    fun kotlinRuntimeMatchesGnuCobolIbmMode(@TempDir tempDir: Path) {
        val cobolResource = checkNotNull(javaClass.getResourceAsStream("/tx_summary.cob")) {
            "Missing /tx_summary.cob test resource"
        }
        val cobolFile = tempDir.resolve("tx_summary.cob")
        Files.copy(cobolResource, cobolFile)

        val binaryFile = tempDir.resolve("tx_summary")
        val compile = ProcessBuilder(
            "cobc", "-x", "-std=ibm", "-Wall", "-o", binaryFile.toString(), cobolFile.toString(),
        ).redirectErrorStream(true).start()
        val compileOutput = compile.inputStream.bufferedReader().readText()
        assertEquals(0, compile.waitFor(), "cobc compilation failed:\n$compileOutput")

        val run = ProcessBuilder(binaryFile.toString()).redirectErrorStream(true).start()
        val cobcStdout = run.inputStream.bufferedReader().readText()
        assertEquals(0, run.waitFor(), "cobc execution failed:\n$cobcStdout")

        val asciiOut = StringBuilder()
        TxSummaryProgram(CobolEncoding.ASCII_IBM, asciiOut).run()
        assertEquals(cobcStdout, asciiOut.toString())

        val ebcdicOut = StringBuilder()
        TxSummaryProgram(CobolEncoding.EBCDIC_1047, ebcdicOut).run()
        assertEquals(cobcStdout, ebcdicOut.toString())

        val transpiledAsciiOut = StringBuilder()
        TxSummary(CobolEncoding.ASCII_IBM, transpiledAsciiOut).run()
        assertEquals(cobcStdout, transpiledAsciiOut.toString())

        val transpiledEbcdicOut = StringBuilder()
        TxSummary(CobolEncoding.EBCDIC_1047, transpiledEbcdicOut).run()
        assertEquals(cobcStdout, transpiledEbcdicOut.toString())
    }
}
