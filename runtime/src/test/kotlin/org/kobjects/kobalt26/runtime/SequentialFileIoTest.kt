@file:Suppress("PropertyName", "FunctionName")

package org.kobjects.kobalt26.runtime

import org.kobjects.kobalt26.runtime.data.COMP_3
import org.kobjects.kobalt26.runtime.data.CobolGroup
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.kobjects.kobalt26.runtime.io.FileOrganization
import org.kobjects.kobalt26.runtime.io.InMemoryCobolFileSystem
import org.kobjects.kobalt26.runtime.proc.CobolProgram
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class SequentialFileIoTest {

    class FixedRec : CobolGroup() {
        val ACCT by pic("X(4)")
        val AMT by pic("S9(5)V99", usage = COMP_3)
    }

    @Test
    fun fixedLengthEbcdicBinarySequentialRecords() {
        val fs = InMemoryCobolFileSystem()
        val out = StringBuilder()

        class WriterProg : CobolProgram(CobolEncoding.EBCDIC_1047, out, fs) {
            val OUT_REC by group(::FixedRec)
            val OUT_FILE by cobolFile("qsam.bin", OUT_REC, FileOrganization.SEQUENTIAL)

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                openOutput(OUT_FILE)
                move("A001", to = OUT_REC.ACCT)
                move(BigDecimal("125.50"), to = OUT_REC.AMT)
                write(OUT_REC)
                move("A002", to = OUT_REC.ACCT)
                move(BigDecimal("-40.25"), to = OUT_REC.AMT)
                write(OUT_REC)
                close(OUT_FILE)
                stopRun()
            }
        }

        class ReaderProg : CobolProgram(CobolEncoding.EBCDIC_1047, out, fs) {
            val IN_REC by group(::FixedRec)
            val IN_STAT by pic("X(2)")
            val EOF by pic("X(1)", value = "N")
            val IN_FILE by cobolFile(
                assignTo = "qsam.bin",
                record = IN_REC,
                organization = FileOrganization.SEQUENTIAL,
                fileStatus = { IN_STAT },
            )

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                openInput(IN_FILE)
                performUntil(until = { EOF.isEqualTo("Y") }) {
                    read(
                        IN_FILE,
                        atEnd = { move("Y", to = EOF) },
                        notAtEnd = { display(IN_REC.ACCT, "=", IN_REC.AMT, " ST=", IN_STAT) },
                    )
                }
                display("EOF_ST=", IN_STAT)
                close(IN_FILE)
                stopRun()
            }
        }

        WriterProg().run()
        // 2 records x (4 EBCDIC bytes + 4 COMP-3 bytes) = 16 raw bytes, no newlines
        assertEquals(16, fs.getBytes("qsam.bin").size)

        ReaderProg().run()
        assertEquals(
            "A001=+0012550 ST=00\nA002=-0004025 ST=00\nEOF_ST=10\n",
            out.toString(),
        )
    }

    @Test
    fun missingFileSetsStatus35AndExtendAppends() {
        val fs = InMemoryCobolFileSystem()
        val out = StringBuilder()

        class StatusProg : CobolProgram(CobolEncoding.ASCII_IBM, out, fs) {
            val MISSING_REC by pic("X(10)")
            val MISSING_STAT by pic("X(2)")
            val MISSING_FILE by cobolFile(
                assignTo = "nope.dat",
                record = MISSING_REC,
                organization = FileOrganization.LINE_SEQUENTIAL,
                fileStatus = { MISSING_STAT },
            )

            val LOG_REC by pic("X(10)")
            val LOG_FILE by cobolFile(
                assignTo = "log.dat",
                record = LOG_REC,
                organization = FileOrganization.LINE_SEQUENTIAL,
            )

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                openInput(MISSING_FILE)
                display("MISS=", MISSING_STAT)
                openOutput(LOG_FILE)
                write(LOG_REC, from = "LINE1")
                close(LOG_FILE)
                openExtend(LOG_FILE)
                write(LOG_REC, from = "LINE2")
                close(LOG_FILE)
                stopRun()
            }
        }

        StatusProg().run()
        assertEquals("MISS=35\n", out.toString())
        assertEquals("LINE1\nLINE2\n", fs.getText("log.dat"))
    }
}
