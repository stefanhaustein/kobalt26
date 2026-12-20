package kobalt26.e2e.nist

import kobalt26.transpiler.CobolTranspiler
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream

/**
 * Download-on-demand runner for the NIST COBOL-85 Compiler Validation System (CCVS85).
 * Downloads `newcob.val.tar.gz` into a gitignored build directory without checking any
 * third-party COBOL files into the repository.
 */
object NistCorpusRunner {
    private const val NIST_URL =
        "https://sourceforge.net/projects/gnucobol/files/nist/newcob.val.tar.gz/download"

    @JvmStatic
    fun main(args: Array<String>) {
        val workDir = Path.of(args.getOrNull(0) ?: "e2e/build/nist")
        val modulePrefix = (args.getOrNull(1) ?: "NC").uppercase()
        Files.createDirectories(workDir)

        val newcobVal = ensureNewcobVal(workDir)
        val programs = extractPrograms(newcobVal, modulePrefix)

        println("NIST CCVS85 module '$modulePrefix': extracted ${programs.size} programs")

        var parsedCount = 0
        val errorBuckets = mutableMapOf<String, MutableList<String>>()

        for ((name, rawSource) in programs) {
            val prepared = substituteNistPlaceholders(rawSource)
            try {
                CobolTranspiler.transpile(prepared, packageName = "nist.gen")
                parsedCount++
            } catch (e: Throwable) {
                val key = summarizeError(e)
                errorBuckets.getOrPut(key) { mutableListOf() }.add(name)
            }
        }

        println("Transpiled successfully: $parsedCount / ${programs.size}")
        println()
        println("Top failure categories:")
        errorBuckets.entries
            .sortedByDescending { it.value.size }
            .take(20)
            .forEach { (msg, names) ->
                val sample = names.take(4).joinToString(", ")
                println("  [%2d] %s  (e.g. %s)".format(names.size, msg, sample))
            }
    }

    private fun ensureNewcobVal(workDir: Path): Path {
        val extracted = workDir.resolve("newcob.val")
        if (Files.isRegularFile(extracted)) return extracted

        val archive = workDir.resolve("newcob.val.tar.gz")
        if (!Files.isRegularFile(archive)) {
            println("Downloading NIST newcob.val.tar.gz to $archive ...")
            val conn = URI.create(NIST_URL).toURL().openConnection()
            conn.setRequestProperty("User-Agent", "kobalt26-nist-runner")
            conn.getInputStream().use { input ->
                Files.copy(input, archive)
            }
        }

        // Minimal tar-gz extraction for single-file archive `newcob.val`
        GZIPInputStream(BufferedInputStream(FileInputStream(archive.toFile()))).use { gz ->
            val header = ByteArray(512)
            while (true) {
                val read = readFully(gz, header)
                if (read < 512 || header.all { it == 0.toByte() }) break
                val entryName = String(header, 0, 100).trim('\u0000', ' ')
                val sizeOctal = String(header, 124, 12).trim('\u0000', ' ')
                val size = if (sizeOctal.isEmpty()) 0L else sizeOctal.toLong(8)
                val padded = ((size + 511) / 512) * 512
                if (entryName.endsWith("newcob.val")) {
                    Files.newOutputStream(extracted).use { out ->
                        var remaining = size
                        val buf = ByteArray(8192)
                        while (remaining > 0) {
                            val n = gz.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                            if (n < 0) break
                            out.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    break
                } else {
                    gz.skipNBytes(padded)
                }
            }
        }
        check(Files.isRegularFile(extracted)) { "Failed to extract newcob.val from $archive" }
        return extracted
    }

    private fun readFully(input: java.io.InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    fun extractPrograms(newcobVal: Path, modulePrefix: String): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        var currentName: String? = null
        val currentLines = StringBuilder()

        fun flush() {
            val name = currentName ?: return
            result.add(name to currentLines.toString())
            currentName = null
            currentLines.clear()
        }

        Files.newBufferedReader(newcobVal).useLines { lines ->
            for (line in lines) {
                if (line.startsWith("*HEADER,")) {
                    flush()
                    val parts = line.trim().split(',')
                    if (parts.size >= 3 && parts[1] == "COBOL" && parts[2].startsWith(modulePrefix)) {
                        currentName = parts[2]
                    }
                } else if (currentName != null) {
                    currentLines.append(line).append('\n')
                }
            }
        }
        flush()
        return result
    }

    fun substituteNistPlaceholders(source: String): String =
        source.lines().joinToString("\n") { line ->
            // In NIST EXEC85 format, column 7 'S' marks subprogram-only lines (commented out for main runs)
            val cleaned = if (line.length >= 7 && line[6] == 'S') {
                line.substring(0, 6) + "*" + line.substring(7)
            } else {
                line
            }
            cleaned
                .replace("XXXXX055", "\"report.log\"")
                .replace("XXXXX082", "GNU-LINUX")
                .replace("XXXXX083", "GNU-LINUX")
                .replace("XXXXX001", "\"file001.dat\"")
                .replace("XXXXX002", "\"file002.dat\"")
                .replace("XXXXX003", "\"file003.dat\"")
        }

    private fun summarizeError(e: Throwable): String {
        val msg = e.message ?: e::class.simpleName.orEmpty()
        return msg.lineSequence().first().replace(Regex(" at line \\d+.*"), "").take(90)
    }
}
