package org.kobjects.kobalt26.e2e

import org.kobjects.kobalt26.e2e.generated.RealSyntax
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.kobjects.kobalt26.runtime.io.LocalCobolFileSystem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class RealSyntaxDifferentialTest {

    @Test
    fun transpiledCobol85SyntaxFeaturesMatchGnuCobol(@TempDir tempDir: Path) {
        val cobcDir = tempDir.resolve("cobc")
        val ktDir = tempDir.resolve("kt")
        Files.createDirectories(cobcDir)
        Files.createDirectories(ktDir)

        val cobolFile = cobcDir.resolve("real_syntax.cob")
        val resource = checkNotNull(javaClass.getResourceAsStream("/real_syntax.cob")) {
            "Missing /real_syntax.cob test resource"
        }
        Files.copy(resource, cobolFile)

        val binaryFile = cobcDir.resolve("real_syntax")
        val compile = ProcessBuilder(
            "cobc", "-x", "-std=ibm", "-Wall", "-o", binaryFile.toString(), cobolFile.toString(),
        ).directory(cobcDir.toFile()).redirectErrorStream(true).start()
        val compileOutput = compile.inputStream.bufferedReader().readText()
        assertEquals(0, compile.waitFor(), "cobc compilation failed:\n$compileOutput")

        val run = ProcessBuilder(binaryFile.toString())
            .directory(cobcDir.toFile())
            .redirectErrorStream(true)
            .start()
        val cobcStdout = run.inputStream.bufferedReader().readText()
        assertEquals(0, run.waitFor(), "cobc execution failed:\n$cobcStdout")

        val asciiOut = StringBuilder()
        RealSyntax(CobolEncoding.ASCII_IBM, asciiOut, LocalCobolFileSystem(ktDir)).run()
        assertEquals(cobcStdout, asciiOut.toString())
        assertEquals(
            Files.readString(cobcDir.resolve("real_rpt.dat")).trim(),
            Files.readString(ktDir.resolve("real_rpt.dat")).trim(),
        )
    }
}
