package org.kobjects.kobalt26.e2e

import org.kobjects.kobalt26.e2e.generated.StringTable
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class StringTableDifferentialTest {

    @Test
    fun transpiledStringAndTableOpsMatchGnuCobol(@TempDir tempDir: Path) {
        val resource = checkNotNull(javaClass.getResourceAsStream("/string_table.cob")) {
            "Missing /string_table.cob test resource"
        }
        val cobolFile = tempDir.resolve("string_table.cob")
        Files.copy(resource, cobolFile)

        val binaryFile = tempDir.resolve("string_table")
        val compile = ProcessBuilder(
            "cobc", "-x", "-std=ibm", "-Wall", "-o", binaryFile.toString(), cobolFile.toString(),
        ).redirectErrorStream(true).start()
        val compileOutput = compile.inputStream.bufferedReader().readText()
        assertEquals(0, compile.waitFor(), "cobc compilation failed:\n$compileOutput")

        val run = ProcessBuilder(binaryFile.toString()).redirectErrorStream(true).start()
        val cobcStdout = run.inputStream.bufferedReader().readText()
        assertEquals(0, run.waitFor(), "cobc execution failed:\n$cobcStdout")

        val asciiOut = StringBuilder()
        StringTable(CobolEncoding.ASCII_IBM, asciiOut).run()
        assertEquals(cobcStdout, asciiOut.toString())

        val ebcdicOut = StringBuilder()
        StringTable(CobolEncoding.EBCDIC_1047, ebcdicOut).run()
        assertEquals(cobcStdout, ebcdicOut.toString())
    }
}
