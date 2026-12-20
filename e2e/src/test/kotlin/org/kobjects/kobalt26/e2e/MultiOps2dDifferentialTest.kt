package org.kobjects.kobalt26.e2e

import org.kobjects.kobalt26.e2e.generated.MultiOps2d
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class MultiOps2dDifferentialTest {

    @Test
    fun transpiled2dTablesAndMultiTargetVerbsMatchGnuCobol(@TempDir tempDir: Path) {
        val resource = checkNotNull(javaClass.getResourceAsStream("/multi_ops_2d.cob")) {
            "Missing /multi_ops_2d.cob test resource"
        }
        val cobolFile = tempDir.resolve("multi_ops_2d.cob")
        Files.copy(resource, cobolFile)

        val binaryFile = tempDir.resolve("multi_ops_2d")
        val compile = ProcessBuilder(
            "cobc", "-x", "-std=ibm", "-Wall", "-o", binaryFile.toString(), cobolFile.toString(),
        ).redirectErrorStream(true).start()
        val compileOutput = compile.inputStream.bufferedReader().readText()
        assertEquals(0, compile.waitFor(), "cobc compilation failed:\n$compileOutput")

        val run = ProcessBuilder(binaryFile.toString()).redirectErrorStream(true).start()
        val cobcStdout = run.inputStream.bufferedReader().readText()
        assertEquals(0, run.waitFor(), "cobc execution failed:\n$cobcStdout")

        val asciiOut = StringBuilder()
        MultiOps2d(CobolEncoding.ASCII_IBM, asciiOut).run()
        assertEquals(cobcStdout, asciiOut.toString())

        val ebcdicOut = StringBuilder()
        MultiOps2d(CobolEncoding.EBCDIC_1047, ebcdicOut).run()
        assertEquals(cobcStdout, ebcdicOut.toString())
    }
}
