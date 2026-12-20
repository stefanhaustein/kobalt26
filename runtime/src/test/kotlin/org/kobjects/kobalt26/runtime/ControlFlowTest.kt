@file:Suppress("PropertyName", "FunctionName")

package org.kobjects.kobalt26.runtime

import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.kobjects.kobalt26.runtime.io.CobolFileSystem
import org.kobjects.kobalt26.runtime.proc.CobolProgram
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ControlFlowTest {

    @Test
    fun fallThroughPerformThruAndGoTo() {
        val out = StringBuilder()

        class FlowProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val FLAG by pic("X(1)", value = "N")
            val I by pic("9(2)", value = 0)

            override fun registerProcedure() {
                paragraph(::_0000_MAIN)
                paragraph(::_1000_STEP_A)
                paragraph(::_1000_STEP_B)
                paragraph(::_1000_STEP_EXIT)
                paragraph(::_2000_TAIL_1)
                paragraph(::_2000_TAIL_2)
                paragraph(::_9999_UNREACHABLE)
            }

            fun _0000_MAIN() {
                perform(::_1000_STEP_A, thru = ::_1000_STEP_EXIT)
                move("Y", to = FLAG)
                perform(::_1000_STEP_A, thru = ::_1000_STEP_EXIT)
                goTo(::_2000_TAIL_1)
            }

            fun _1000_STEP_A() {
                display("A:", FLAG)
                if (FLAG.isEqualTo("Y")) goTo(::_1000_STEP_EXIT)
            }

            fun _1000_STEP_B() {
                display("B")
            }

            fun _1000_STEP_EXIT() {
                display("EXIT")
                exit()
            }

            fun _2000_TAIL_1() {
                display("TAIL1")
            }

            fun _2000_TAIL_2() {
                display("TAIL2")
                stopRun()
            }

            fun _9999_UNREACHABLE() {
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

            inner class SecA {
                fun EXIT() {
                    display("SEC_A.EXIT")
                }
            }
            val SEC_A = SecA()

            inner class SecB {
                fun EXIT() {
                    display("SEC_B.EXIT")
                }
            }
            val SEC_B = SecB()

            override fun registerProcedure() {
                paragraph(::MAIN)
                paragraph(::HEADER_PARA, name = "HEADER")
                paragraph(SEC_A::EXIT)
                paragraph(SEC_B::EXIT)
            }

            fun MAIN() {
                perform(::HEADER_PARA)
                perform(SEC_A::EXIT)
                perform(SEC_B::EXIT)
                stopRun()
            }

            fun HEADER_PARA() {
                display("DATA=", HEADER)
            }
        }

        val prog = ScopedProg()
        prog.run()
        assertEquals("HEADER", prog.paragraphName(prog::HEADER_PARA))
        assertEquals("DATA=HDR1\nSEC_A.EXIT\nSEC_B.EXIT\n", out.toString())
    }

    @Test
    fun subprogramCallPersistsWorkingStorageAndMutatesLinkageByReference() {
        val out = StringBuilder()

        class AdderSub(
            encoding: CobolEncoding,
            output: Appendable,
            fileSystem: CobolFileSystem,
        ) : CobolProgram(encoding, output, fileSystem) {
            val CALL_COUNT by pic("9(2)", value = 0)
            val LS_TARGET by linkagePic("9(4)")
            val LS_DELTA by linkagePic("9(2)")

            override fun linkageParams() = listOf(LS_TARGET, LS_DELTA)

            override fun registerProcedure() {
                paragraph(::RUN)
            }

            fun RUN() {
                add(1, to = CALL_COUNT)
                add(LS_DELTA, to = LS_TARGET)
                display("SUB#", CALL_COUNT, "=", LS_TARGET)
                goback()
            }
        }

        class CallerProg : CobolProgram(CobolEncoding.EBCDIC_1047, out) {
            val ACC by pic("9(4)", value = 10)
            val STEP by pic("9(2)", value = 5)

            override fun registerProcedure() {
                paragraph(::MAIN)
            }

            fun MAIN() {
                call(::AdderSub, ACC, STEP)
                call(::AdderSub, ACC, STEP)
                display("FINAL=", ACC)
                stopRun()
            }
        }

        CallerProg().run()
        assertEquals("SUB#01=0015\nSUB#02=0020\nFINAL=0020\n", out.toString())
    }

    @Test
    fun performTimesInlineAndVaryingAfterSemantics() {
        val out = StringBuilder()

        class LoopProg : CobolProgram(CobolEncoding.ASCII_IBM, out) {
            val N by pic("9(2)", value = 3)
            val I by pic("9(2)", value = 0)
            val J by pic("9(2)", value = 0)
            val SUM by pic("9(3)", value = 0)

            override fun registerProcedure() {
                paragraph(::MAIN)
                paragraph(::BODY)
            }

            fun MAIN() {
                performTimes(N) {
                    add(2, to = SUM)
                }
                display("T=", SUM)

                // TEST BEFORE with dependent inner FROM (triangular: (1,1),(1,2),(2,2))
                performVarying(
                    ::BODY,
                    clauses = listOf(
                        varying(I, from = 1, by = 1, until = { I > 2 }),
                        varying(J, from = I, by = 1, until = { J > 2 }),
                    ),
                )
                display("END-B:", I, ",", J)

                // TEST AFTER: runs at least once and retains terminal values
                performVarying(
                    clauses = listOf(
                        varying(I, from = 1, by = 1, until = { I.isEqualTo(2) }),
                        varying(J, from = 1, by = 1, until = { J.isEqualTo(2) }),
                    ),
                    testAfter = true,
                ) {
                    display("A:", I, ",", J)
                }
                display("END-A:", I, ",", J)
                stopRun()
            }

            fun BODY() {
                display("B:", I, ",", J)
            }
        }

        LoopProg().run()
        assertEquals(
            "T=006\n" +
                "B:01,01\nB:01,02\nB:02,02\nEND-B:03,03\n" +
                "A:01,01\nA:01,02\nA:02,01\nA:02,02\nEND-A:02,02\n",
            out.toString(),
        )
    }
}
