package org.kobjects.kobalt26.e2e

import org.kobjects.kobalt26.e2e.generated.LedgerBatch
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.kobjects.kobalt26.runtime.io.InMemoryCobolFileSystem
import org.kobjects.kobalt26.runtime.io.LocalCobolFileSystem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class LedgerBatchDifferentialTest {

    @Test
    fun transpiledFileBatchMatchesGnuCobol(@TempDir tempDir: Path) {
        val inputLines = listOf(
            "A00100C0050000",
            "A00100D0012550",
            "A00200D0060000",
            "A00300C0100025",
        )
        val cobcDir = tempDir.resolve("cobc")
        val ktDir = tempDir.resolve("kt")
        Files.createDirectories(cobcDir)
        Files.createDirectories(ktDir)

        val cobolFile = cobcDir.resolve("ledger_batch.cob")
        val resource = checkNotNull(javaClass.getResourceAsStream("/ledger_batch.cob")) {
            "Missing /ledger_batch.cob test resource"
        }
        Files.copy(resource, cobolFile)

        val inputContent = inputLines.joinToString("\n", postfix = "\n")
        Files.writeString(cobcDir.resolve("ledger_in.dat"), inputContent)
        Files.writeString(ktDir.resolve("ledger_in.dat"), inputContent)

        val binaryFile = cobcDir.resolve("ledger_batch")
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
        val cobcReport = Files.readString(cobcDir.resolve("ledger_out.dat"))

        // Verify ASCII on local filesystem
        val ktStdout = StringBuilder()
        LedgerBatch(CobolEncoding.ASCII_IBM, ktStdout, LocalCobolFileSystem(ktDir)).run()
        assertEquals(cobcStdout, ktStdout.toString())
        assertEquals(cobcReport, Files.readString(ktDir.resolve("ledger_out.dat")))

        // Verify EBCDIC in-memory
        val ebcdicFs = InMemoryCobolFileSystem()
        ebcdicFs.putLines("ledger_in.dat", inputLines, CobolEncoding.EBCDIC_1047)
        val ebcdicStdout = StringBuilder()
        LedgerBatch(CobolEncoding.EBCDIC_1047, ebcdicStdout, ebcdicFs).run()
        assertEquals(cobcStdout, ebcdicStdout.toString())
        assertEquals(cobcReport, ebcdicFs.getText("ledger_out.dat", CobolEncoding.EBCDIC_1047))
    }
}
