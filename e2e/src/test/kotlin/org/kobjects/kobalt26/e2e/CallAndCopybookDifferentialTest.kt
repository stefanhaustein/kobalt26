package org.kobjects.kobalt26.e2e

import org.kobjects.kobalt26.e2e.generated.FeeDriver
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class CallAndCopybookDifferentialTest {

    @Test
    fun transpiledCallWithCopybookMatchesGnuCobol(@TempDir tempDir: Path) {
        val files = listOf("ACCT-REC.cpy", "apply_fee.cob", "fee_driver.cob")
        for (name in files) {
            val stream = checkNotNull(javaClass.getResourceAsStream("/$name")) {
                "Missing /$name test resource"
            }
            Files.copy(stream, tempDir.resolve(name))
        }

        val binaryFile = tempDir.resolve("fee_driver")
        val compile = ProcessBuilder(
            "cobc",
            "-x",
            "-std=ibm",
            "-Wall",
            "-I", tempDir.toString(),
            "-o", binaryFile.toString(),
            tempDir.resolve("fee_driver.cob").toString(),
            tempDir.resolve("apply_fee.cob").toString(),
        ).redirectErrorStream(true).start()
        val compileOutput = compile.inputStream.bufferedReader().readText()
        assertEquals(0, compile.waitFor(), "cobc compilation failed:\n$compileOutput")

        val run = ProcessBuilder(binaryFile.toString()).redirectErrorStream(true).start()
        val cobcStdout = run.inputStream.bufferedReader().readText()
        assertEquals(0, run.waitFor(), "cobc execution failed:\n$cobcStdout")

        val asciiOut = StringBuilder()
        FeeDriver(CobolEncoding.ASCII_IBM, asciiOut).run()
        assertEquals(cobcStdout, asciiOut.toString())

        val ebcdicOut = StringBuilder()
        FeeDriver(CobolEncoding.EBCDIC_1047, ebcdicOut).run()
        assertEquals(cobcStdout, ebcdicOut.toString())
    }
}
