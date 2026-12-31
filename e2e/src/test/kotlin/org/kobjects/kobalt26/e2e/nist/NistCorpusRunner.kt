package org.kobjects.kobalt26.e2e.nist

import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import org.kobjects.kobalt26.runtime.io.CobolFileSystem
import org.kobjects.kobalt26.runtime.io.InMemoryCobolFileSystem
import org.kobjects.kobalt26.runtime.proc.CobolProgram
import org.kobjects.kobalt26.transpiler.CobolTranspiler
import org.kobjects.kobalt26.transpiler.emit.IdentifierMapper
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Download-on-demand runner for the NIST COBOL-85 Compiler Validation System (CCVS85).
 * Downloads `newcob.val.tar.gz` into a gitignored build directory without checking any
 * third-party COBOL files into the repository, then measures:
 *   1. Transpile (COBOL -> Kotlin DSL)
 *   2. Compile (kotlinc against :runtime)
 *   3. Execute (run generated CobolProgram against InMemoryCobolFileSystem)
 *   4. NIST report check (report.log has PASSes and 0 FAIL*s)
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
        val dataCards = extractDataCards(newcobVal, modulePrefix)

        val runtimeCp = buildRuntimeClasspath()
        val genRoot = workDir.resolve("gen-$modulePrefix")
        val classesRoot = workDir.resolve("classes-$modulePrefix")
        Files.createDirectories(genRoot)
        Files.createDirectories(classesRoot)

        println("NIST CCVS85 module '$modulePrefix': extracted ${programs.size} programs")

        var transpiledCount = 0
        var compiledCount = 0
        var executedCount = 0
        var passedCount = 0

        val transpileErrors = mutableMapOf<String, MutableList<String>>()
        val compileErrors = mutableMapOf<String, MutableList<String>>()
        val runtimeErrors = mutableMapOf<String, MutableList<String>>()
        val nistFailures = mutableListOf<String>()
        val nistPasses = mutableListOf<String>()

        val executor = Executors.newCachedThreadPool { r ->
            Thread(r).apply { isDaemon = true }
        }

        for ((name, rawSource) in programs) {
            val prepared = substituteNistPlaceholders(rawSource)
            val className = IdentifierMapper.toClassName(name)
            if (programs.size == 1) {
                Files.writeString(genRoot.resolve("$className.cob"), prepared)
            }
            val ktSource = try {
                CobolTranspiler.transpile(prepared, packageName = "nist.gen", className = className)
            } catch (e: Throwable) {
                if (programs.size == 1) {
                    println("  TRANSPILE ERROR: ${e.message}")
                }
                val key = summarizeError(e)
                transpileErrors.getOrPut(key) { mutableListOf() }.add(name)
                continue
            }
            transpiledCount++

            val ktFile = genRoot.resolve("$className.kt")
            Files.writeString(ktFile, ktSource)

            val progClasses = classesRoot.resolve(className)
            Files.createDirectories(progClasses)
            val compileErrs = compileKotlin(ktFile, progClasses, runtimeCp)
            if (compileErrs.isNotEmpty()) {
                if (programs.size == 1) {
                    compileErrs.forEach { println("  COMPILE ERROR: $it") }
                }
                val key = compileErrs.first().substringAfter(": ").take(95)
                compileErrors.getOrPut(key) { mutableListOf() }.add(name)
                continue
            }
            compiledCount++

            val runResult = executeCompiled(
                progClasses, "nist.gen.$className", executor, dataCards[name],
            )
            if (runResult.error != null) {
                val key = runResult.error.take(95)
                runtimeErrors.getOrPut(key) { mutableListOf() }.add(name)
                continue
            }
            executedCount++

            val report = runResult.reportLog
            val reportLines = if ('\n' in report) {
                report.lines()
            } else {
                report.chunked(120)
            }
            val summarySuccess = reportLines.firstOrNull {
                it.contains("TESTS WERE EXECUTED SUCCESSFULLY")
            }?.trim()
            val passLines = reportLines.count { it.contains(" PASS ") && !it.contains("FEATURE") }
            val failLines = reportLines.count { it.contains("FAIL*") }
            if (summarySuccess != null && failLines == 0) {
                passedCount++
                nistPasses.add("$name ($passLines PASS; $summarySuccess)")
            } else {
                if (programs.size == 1) {
                    reportLines.filter { it.contains("FAIL*") }.forEach {
                        println("  FAIL: ${it.trim()}")
                    }
                }
                val detail = summarySuccess ?: "no completion summary (${reportLines.size} recs)"
                nistFailures.add("$name ($passLines PASS, $failLines FAIL*; $detail)")
            }
        }

        executor.shutdownNow()

        println()
        println("=== Funnel ($modulePrefix) ===")
        println("  Total:       ${programs.size}")
        println("  Transpiled:  $transpiledCount / ${programs.size}")
        println("  Compiled:    $compiledCount / $transpiledCount")
        println("  Executed:    $executedCount / $compiledCount")
        println("  NIST Passed: $passedCount / $executedCount")

        if (nistPasses.isNotEmpty()) {
            println()
            println("NIST Passed (${nistPasses.size}): ${nistPasses.joinToString(", ")}")
        }
        if (nistFailures.isNotEmpty()) {
            println()
            println("NIST Executed with FAIL* or no PASS (${nistFailures.size}):")
            nistFailures.forEach { println("  $it") }
        }
        printBuckets("Top compile failures", compileErrors, 30)
        printBuckets("Top runtime failures", runtimeErrors, 30)
        printBuckets("Top transpile failures", transpileErrors, 30)
    }

    private fun printBuckets(
        title: String,
        buckets: Map<String, List<String>>,
        limit: Int,
    ) {
        if (buckets.isEmpty()) return
        println()
        println("$title:")
        buckets.entries
            .sortedByDescending { it.value.size }
            .take(limit)
            .forEach { (msg, names) ->
                val sample = names.take(4).joinToString(", ")
                println("  [%2d] %s  (e.g. %s)".format(names.size, msg, sample))
            }
    }

    private fun buildRuntimeClasspath(): String {
        val cp = System.getProperty("java.class.path")
        return cp.split(File.pathSeparator)
            .filter { it.isNotEmpty() && Files.exists(Path.of(it)) }
            .joinToString(File.pathSeparator)
    }

    private fun compileKotlin(ktFile: Path, outDir: Path, classpath: String): List<String> {
        val errors = mutableListOf<String>()
        val collector = object : MessageCollector {
            override fun clear() {}
            override fun hasErrors(): Boolean = errors.isNotEmpty()
            override fun report(
                severity: CompilerMessageSeverity,
                message: String,
                location: CompilerMessageSourceLocation?,
            ) {
                if (severity.isError) {
                    val clean = message.lineSequence().first().trim()
                    val loc = location?.let { "L${it.line}: " } ?: ""
                    errors.add("$loc$clean")
                }
            }
        }
        val args = K2JVMCompiler().createArguments().apply {
            freeArgs = listOf(ktFile.toAbsolutePath().toString())
            destination = outDir.toAbsolutePath().toString()
            this.classpath = classpath
            noStdlib = true
            noReflect = true
            suppressWarnings = true
        }
        val code = K2JVMCompiler().exec(collector, Services.EMPTY, args)
        if (code != ExitCode.OK && errors.isEmpty()) {
            errors.add("kotlinc exited with $code")
        }
        return errors
    }

    private data class RunResult(val reportLog: String = "", val error: String? = null)

    private fun executeCompiled(
        classesDir: Path,
        fqcn: String,
        executor: java.util.concurrent.ExecutorService,
        stdinData: String? = null,
    ): RunResult {
        val future = executor.submit<RunResult> {
            URLClassLoader(arrayOf(classesDir.toUri().toURL()), javaClass.classLoader).use { cl ->
                try {
                    val clazz = cl.loadClass(fqcn)
                    val ctor = clazz.getConstructor(
                        CobolEncoding::class.java,
                        Appendable::class.java,
                        CobolFileSystem::class.java,
                    )
                    val fs = InMemoryCobolFileSystem()
                    val stdout = StringBuilder()
                    val prog = ctor.newInstance(CobolEncoding.ASCII_IBM, stdout, fs) as CobolProgram
                    // NIST CCVS85 specifies SWITCH-1 initially ON and SWITCH-2 initially OFF.
                    prog.setSwitch("SWITCH-1", true)
                    if (stdinData != null) {
                        prog.setInput(stdinData)
                    }
                    prog.run()
                    val report = if (fs.exists("report.log")) {
                        fs.getText("report.log", CobolEncoding.ASCII_IBM)
                    } else {
                        stdout.toString()
                    }
                    RunResult(reportLog = report)
                } catch (e: Throwable) {
                    val cause =
                        if (e is java.lang.reflect.InvocationTargetException && e.cause != null) {
                            e.cause!!
                        } else {
                            e
                        }
                    RunResult(error = "${cause::class.simpleName}: ${summarizeError(cause)}")
                }
            }
        }
        return try {
            future.get(5, TimeUnit.SECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            future.cancel(true)
            RunResult(error = "TimeoutException: exceeded 5s (possible infinite loop)")
        } catch (e: Throwable) {
            RunResult(error = "${e::class.simpleName}: ${summarizeError(e)}")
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
                if (line.startsWith("*END-OF,")) {
                    flush()
                } else if (line.startsWith("*HEADER,")) {
                    flush()
                    val parts = line.trim().split(',')
                    if (parts.size >= 3
                        && parts[1] == "COBOL"
                        && parts[2].startsWith(modulePrefix)
                    ) {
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

    fun extractDataCards(newcobVal: Path, modulePrefix: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var currentName: String? = null
        val currentLines = StringBuilder()

        fun flush() {
            val name = currentName ?: return
            result[name] = currentLines.toString()
            currentName = null
            currentLines.clear()
        }

        Files.newBufferedReader(newcobVal).useLines { lines ->
            for (line in lines) {
                if (line.startsWith("*END-OF,")) {
                    flush()
                } else if (line.startsWith("*HEADER,")) {
                    flush()
                    val parts = line.trim().split(',')
                    if (parts.size >= 3
                        && parts[1] == "DATA*"
                        && parts[2].startsWith(modulePrefix)
                    ) {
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
        source.lines().joinToString("\n") { rawLine ->
            val line = rawLine.take(72)
            val cleaned = if (line.length >= 7) {
                when (line[6]) {
                    'S', 'B' -> line.substring(0, 6) + "*" + line.substring(7)
                    'A', 'Y' -> line.substring(0, 6) + " " + line.substring(7)
                    else -> line
                }
            } else {
                line
            }
            cleaned
                .replace("XXXXX051", "SWITCH-1")
                .replace("XXXXX052", "SWITCH-2")
                .replace("XXXXX055", "\"report.log\"")
                .replace("XXXXX056", "SYSOUT")
                .replace("XXXXX057", "SYSIN")
                .replace("XXXXX081", "\"!@#%^&*?\"")
                .replace("XXXXX082", "GNU-LINUX")
                .replace("XXXXX083", "GNU-LINUX")
                .replace("XXXXX090", "66")
                .replace("XXXXX091", "69")
                .replace("XXXXX001", "\"file001.dat\"")
                .replace("XXXXX002", "\"file002.dat\"")
                .replace("XXXXX003", "\"file003.dat\"")
        }

    private fun summarizeError(e: Throwable): String {
        val msg = e.message ?: e::class.simpleName.orEmpty()
        return msg.lineSequence().first().replace(Regex(" at line \\d+.*"), "").take(90)
    }
}
