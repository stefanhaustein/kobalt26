package org.kobjects.kobalt26.runtime.io

import org.kobjects.kobalt26.runtime.data.CobolField
import org.kobjects.kobalt26.runtime.data.CobolItem
import org.kobjects.kobalt26.runtime.encoding.CobolEncoding
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

enum class FileOrganization {
    SEQUENTIAL,
    LINE_SEQUENTIAL,
}

enum class OpenMode {
    INPUT,
    OUTPUT,
    EXTEND,
}

interface CobolFileSystem {
    fun exists(assignName: String): Boolean
    fun openInput(assignName: String): InputStream
    fun openOutput(assignName: String, append: Boolean): OutputStream
}

class LocalCobolFileSystem(
    private val baseDir: Path = Path.of("."),
) : CobolFileSystem {
    private fun resolve(assignName: String): Path {
        val p = Path.of(assignName)
        return if (p.isAbsolute) p else baseDir.resolve(p)
    }

    override fun exists(assignName: String): Boolean = Files.isRegularFile(resolve(assignName))

    override fun openInput(assignName: String): InputStream =
        Files.newInputStream(resolve(assignName))

    override fun openOutput(assignName: String, append: Boolean): OutputStream {
        val path = resolve(assignName)
        path.parent?.let { Files.createDirectories(it) }
        return if (append) {
            Files.newOutputStream(
                path,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND,
            )
        } else {
            Files.newOutputStream(
                path,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING,
            )
        }
    }
}

class InMemoryCobolFileSystem : CobolFileSystem {
    private val files = mutableMapOf<String, ByteArray>()

    fun putBytes(assignName: String, bytes: ByteArray) {
        files[assignName] = bytes.copyOf()
    }

    fun putLines(
        assignName: String,
        lines: List<String>,
        encoding: CobolEncoding = CobolEncoding.ASCII_IBM,
    ) {
        val out = ByteArrayOutputStream()
        val nl = encoding.encode("\n")
        for (line in lines) {
            out.write(encoding.encode(line))
            out.write(nl)
        }
        files[assignName] = out.toByteArray()
    }

    fun getBytes(assignName: String): ByteArray =
        files[assignName]?.copyOf()
            ?: throw NoSuchElementException("In-memory file '$assignName' not found")

    fun getText(assignName: String, encoding: CobolEncoding = CobolEncoding.ASCII_IBM): String {
        val bytes = getBytes(assignName)
        return encoding.decode(bytes, 0, bytes.size)
    }

    override fun exists(assignName: String): Boolean = assignName in files

    override fun openInput(assignName: String): InputStream =
        ByteArrayInputStream(getBytes(assignName))

    override fun openOutput(assignName: String, append: Boolean): OutputStream {
        val initial = if (append) files[assignName] ?: ByteArray(0) else ByteArray(0)
        return object : ByteArrayOutputStream() {
            init {
                if (initial.isNotEmpty()) write(initial)
            }

            override fun flush() {
                super.flush()
                files[assignName] = toByteArray()
            }

            override fun close() {
                super.close()
                files[assignName] = toByteArray()
            }
        }
    }
}

class CobolFile<R : CobolItem>(
    val name: String,
    val assignTo: String,
    val record: R,
    val organization: FileOrganization = FileOrganization.SEQUENTIAL,
    private val fileStatusProvider: (() -> CobolField)? = null,
) {
    private var mode: OpenMode? = null
    private var inputStream: InputStream? = null
    private var outputStream: OutputStream? = null

    private fun setStatus(code: String) {
        fileStatusProvider?.invoke()?.assignString(code)
    }

    internal fun open(openMode: OpenMode, fs: CobolFileSystem) {
        check(mode == null) { "File '$name' is already open" }
        when (openMode) {
            OpenMode.INPUT -> {
                if (!fs.exists(assignTo)) {
                    setStatus("35")
                    return
                }
                inputStream = fs.openInput(assignTo)
            }
            OpenMode.OUTPUT -> {
                outputStream = fs.openOutput(assignTo, append = false)
            }
            OpenMode.EXTEND -> {
                outputStream = fs.openOutput(assignTo, append = true)
            }
        }
        mode = openMode
        setStatus("00")
    }

    internal fun readRecord(encoding: CobolEncoding): Boolean {
        val stream = checkNotNull(inputStream) { "File '$name' is not open for INPUT" }
        record.ensureBound()
        return when (organization) {
            FileOrganization.SEQUENTIAL -> {
                val buf = ByteArray(record.maxByteLength)
                var readTotal = 0
                while (readTotal < buf.size) {
                    val n = stream.read(buf, readTotal, buf.size - readTotal)
                    if (n < 0) break
                    readTotal += n
                }
                if (readTotal == 0) {
                    setStatus("10")
                    false
                } else {
                    record.writeRawBytes(buf, 0, readTotal)
                    setStatus("00")
                    true
                }
            }
            FileOrganization.LINE_SEQUENTIAL -> {
                val nlByte = encoding.encode("\n")[0].toInt() and 0xFF
                val crByte = encoding.encode("\r")[0].toInt() and 0xFF
                val lineBytes = ByteArrayOutputStream()
                var anyByte = false
                while (true) {
                    val b = stream.read()
                    if (b < 0) break
                    anyByte = true
                    if (b == nlByte) break
                    lineBytes.write(b)
                }
                if (!anyByte) {
                    setStatus("10")
                    false
                } else {
                    val raw = lineBytes.toByteArray()
                    val len = if (raw.isNotEmpty() && (raw.last().toInt() and 0xFF) == crByte) {
                        raw.size - 1
                    } else {
                        raw.size
                    }
                    record.writeRawBytes(raw, 0, len)
                    setStatus("00")
                    true
                }
            }
        }
    }

    internal fun writeRecord(encoding: CobolEncoding) {
        val stream = checkNotNull(outputStream) { "File '$name' is not open for OUTPUT/EXTEND" }
        record.ensureBound()
        val raw = record.rawBytes()
        when (organization) {
            FileOrganization.SEQUENTIAL -> {
                stream.write(raw)
            }
            FileOrganization.LINE_SEQUENTIAL -> {
                var end = raw.size
                while (end > 0 && raw[end - 1] == encoding.spaceByte) {
                    end--
                }
                stream.write(raw, 0, end)
                stream.write(encoding.encode("\n"))
            }
        }
        stream.flush()
        setStatus("00")
    }

    internal fun close() {
        inputStream?.close()
        outputStream?.close()
        inputStream = null
        outputStream = null
        mode = null
        setStatus("00")
    }
}
