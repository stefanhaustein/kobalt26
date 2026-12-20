package kobalt26.transpiler

import kobalt26.transpiler.emit.IdentifierMapper
import kobalt26.transpiler.emit.KotlinEmitter
import kobalt26.transpiler.frontend.CobolParser
import java.nio.file.Files
import java.nio.file.Path

object CobolTranspiler {
    fun transpile(
        cobolSource: String,
        packageName: String,
        className: String? = null,
        fixedFormat: Boolean = true,
    ): String {
        val ir = CobolParser.parse(cobolSource, fixedFormat = fixedFormat)
        return KotlinEmitter(packageName = packageName, classNameOverride = className).emit(ir)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 3) {
            "Usage: CobolTranspiler <inputDir> <outputDir> <packageName>"
        }
        val inputDir = Path.of(args[0])
        val outputDir = Path.of(args[1])
        val packageName = args[2]
        val packageDir = outputDir.resolve(packageName.replace('.', '/'))
        Files.createDirectories(packageDir)

        Files.list(inputDir).use { stream ->
            stream.filter { it.toString().endsWith(".cob") || it.toString().endsWith(".cbl") }
                .sorted()
                .forEach { cobFile ->
                    val source = Files.readString(cobFile)
                    val ir = CobolParser.parse(source)
                    val className = IdentifierMapper.toClassName(ir.programId)
                    val kotlinCode = KotlinEmitter(packageName, className).emit(ir)
                    Files.writeString(packageDir.resolve("$className.kt"), kotlinCode)
                }
        }
    }
}
