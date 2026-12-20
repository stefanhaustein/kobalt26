package kobalt26.runtime

import kobalt26.runtime.encoding.CobolEncoding
import kobalt26.runtime.proc.CobolProgram
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ControlFlowTest {

    @Test
    fun fallThroughPerformThruAndGoTo() {
        val out = StringBuilder()

        class FlowProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val FLAG by pic("X(1)", value = "N")
            val I by pic("9(2)", value = 0)

            val _0000_MAIN by paragraph {
                perform(_1000_STEP_A, thru = _1000_STEP_EXIT)
                move("Y", to = FLAG)
                perform(_1000_STEP_A, thru = _1000_STEP_EXIT)
                goTo(_2000_TAIL_1)
            }

            val _1000_STEP_A by paragraph {
                display("A:", FLAG)
                if (FLAG.isEqualTo("Y")) goTo(_1000_STEP_EXIT)
            }

            val _1000_STEP_B by paragraph {
                display("B")
            }

            val _1000_STEP_EXIT by paragraph {
                display("EXIT")
                exit()
            }

            val _2000_TAIL_1 by paragraph {
                display("TAIL1")
            }

            val _2000_TAIL_2 by paragraph {
                display("TAIL2")
                stopRun()
            }

            val _9999_UNREACHABLE by paragraph {
                display("UNREACHABLE")
            }
        }

        FlowProg().run()
        assertEquals(
            "A:N\nB\nEXIT\nA:Y\nEXIT\nTAIL1\nTAIL2\n",
            out.toString(),
        )
    }

    @Test
    fun sectionsAndExplicitParagraphNameEscapeHatch() {
        val out = StringBuilder()

        class ScopedProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val HEADER by pic("X(4)", value = "HDR1")

            val MAIN by paragraph {
                perform(HEADER_PARA)
                perform(SEC_A.EXIT)
                perform(SEC_B.EXIT)
                stopRun()
            }

            val HEADER_PARA by paragraph(name = "HEADER") {
                display("DATA=", HEADER)
            }

            inner class SecA : CobolSection() {
                val EXIT by paragraph { display("SEC_A.EXIT") }
            }
            val SEC_A = SecA()

            inner class SecB : CobolSection() {
                val EXIT by paragraph { display("SEC_B.EXIT") }
            }
            val SEC_B = SecB()
        }

        val prog = ScopedProg()
        assertEquals("HEADER", prog.HEADER_PARA.name)
        prog.run()
        assertEquals("DATA=HDR1\nSEC_A.EXIT\nSEC_B.EXIT\n", out.toString())
    }

    @Test
    fun subprogramCallPersistsWorkingStorageAndMutatesLinkageByReference() {
        val out = StringBuilder()

        class AdderSub(
            encoding: CobolEncoding,
            output: Appendable,
        ) : CobolProgram(encoding, output) {
            val CALL_COUNT by pic("9(2)", value = 0)
            val LS_TARGET by linkagePic("9(4)")
            val LS_DELTA by linkagePic("9(2)")

            override fun linkageParams() = listOf(LS_TARGET, LS_DELTA)

            val RUN by paragraph {
                add(1, to = CALL_COUNT)
                add(LS_DELTA, to = LS_TARGET)
                display("SUB#", CALL_COUNT, "=", LS_TARGET)
                goback()
            }
        }

        class CallerProg : CobolProgram(CobolEncoding.EBCDIC_1047, out) {
            val ACC by pic("9(4)", value = 10)
            val STEP by pic("9(2)", value = 5)

            val MAIN by paragraph {
                call(::AdderSub, ACC, STEP)
                call(::AdderSub, ACC, STEP)
                display("FINAL=", ACC)
                stopRun()
            }
        }

        CallerProg().run()
        assertEquals("SUB#01=0015\nSUB#02=0020\nFINAL=0020\n", out.toString())
    }
}
