package org.kobjects.kobalt26.e2e

import org.kobjects.kobalt26.e2e.generated.StatementFmt
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class StatementFmtDifferentialTest {

    @Test
    fun transpiledEditedPicturesAndVerbsMatchGnuCobol(@TempDir tempDir: Path) {
        val resource = checkNotNull(javaClass.getResourceAsStream("/statement_fmt.cob")) {
            "Missing /statement_fmt.cob test resource"
        }
        val cobolFile = tempDir.resolve("statement_fmt.cob")
        Files.copy(resource, cobolFile)

        val binaryFile = tempDir.resolve("statement_fmt")
        val compile = ProcessBuilder(
            "cobc", "-x", "-std=ibm", "-Wall", "-o", binaryFile.toString(), cobolFile.toString(),
        ).redirectErrorStream(true).start()
        val compileOutput = compile.inputStream.bufferedReader().readText()
        assertEquals(0, compile.waitFor(), "cobc compilation failed:\n$compileOutput")

        val run = ProcessBuilder(binaryFile.toString()).redirectErrorStream(true).start()
        val cobcStdout = run.inputStream.bufferedReader().readText()
        assertEquals(0, run.waitFor(), "cobc execution failed:\n$cobcStdout")

        val asciiOut = StringBuilder()
        StatementFmt(CobolEncoding.ASCII_IBM, asciiOut).run()
        assertEquals(cobcStdout, asciiOut.toString())

        val ebcdicOut = StringBuilder()
        StatementFmt(CobolEncoding.EBCDIC_1047, ebcdicOut).run()
        assertEquals(cobcStdout, ebcdicOut.toString())
    }
}
