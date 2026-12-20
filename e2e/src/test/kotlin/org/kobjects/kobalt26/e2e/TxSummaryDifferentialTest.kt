package org.kobjects.kobalt26.e2e

import org.kobjects.kobalt26.e2e.generated.TxSummary
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TxSummaryDifferentialTest {

    @Test
    fun transpiledProgramMatchesGnuCobolIbmMode(@TempDir tempDir: Path) {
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

        val transpiledAsciiOut = StringBuilder()
        TxSummary(CobolEncoding.ASCII_IBM, transpiledAsciiOut).run()
        assertEquals(cobcStdout, transpiledAsciiOut.toString())

        val transpiledEbcdicOut = StringBuilder()
        TxSummary(CobolEncoding.EBCDIC_1047, transpiledEbcdicOut).run()
        assertEquals(cobcStdout, transpiledEbcdicOut.toString())
    }
}
