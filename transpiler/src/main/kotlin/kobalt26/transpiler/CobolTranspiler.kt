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
        copybookResolver: (String) -> String? = { null },
    ): String {
        val ir = CobolParser.parse(
            cobolSource,
            fixedFormat = fixedFormat,
            copybookResolver = copybookResolver,
        )
        return KotlinEmitter(packageName = packageName, classNameOverride = className).emit(ir)
    }

    fun transpileCopybook(
        copybookSource: String,
        packageName: String,
        fixedFormat: Boolean = true,
        copybookResolver: (String) -> String? = { null },
    ): Pair<String, String>? {
        val items = CobolParser.parseCopybook(
            copybookSource,
            fixedFormat = fixedFormat,
            copybookResolver = copybookResolver,
        )
        if (items.size == 1 && items[0].level == 1 && items[0].isGroup) {
            val root = items[0]
            val className = IdentifierMapper.toClassName(root.name)
            val code = KotlinEmitter(packageName = packageName, classNameOverride = className)
                .emitCopybook(root)
            return className to code
        }
        return null
    }

    fun directoryCopybookResolver(dir: Path): (String) -> String? = { name ->
        val candidates = listOf(
            "$name.cpy", "$name.CPY",
            "${name.lowercase()}.cpy",
            "${name.replace('-', '_')}.cpy",
            "${name.lowercase().replace('-', '_')}.cpy",
        )
        candidates.firstNotNullOfOrNull { fileName ->
            val p = dir.resolve(fileName)
            if (Files.isRegularFile(p)) Files.readString(p) else null
        }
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

        val resolver = directoryCopybookResolver(inputDir)

        Files.list(inputDir).use { stream ->
            stream.filter { it.toString().endsWith(".cpy") || it.toString().endsWith(".CPY") }
                .sorted()
                .forEach { cpyFile ->
                    val source = Files.readString(cpyFile)
                    val emitted =
                        transpileCopybook(source, packageName, copybookResolver = resolver)
                    if (emitted != null) {
                        val (className, kotlinCode) = emitted
                        Files.writeString(packageDir.resolve("$className.kt"), kotlinCode)
                    }
                }
        }

        Files.list(inputDir).use { stream ->
            stream.filter { it.toString().endsWith(".cob") || it.toString().endsWith(".cbl") }
                .sorted()
                .forEach { cobFile ->
                    val source = Files.readString(cobFile)
                    val ir = CobolParser.parse(source, copybookResolver = resolver)
                    val className = IdentifierMapper.toClassName(ir.programId)
                    val kotlinCode = KotlinEmitter(packageName, className).emit(ir)
                    Files.writeString(packageDir.resolve("$className.kt"), kotlinCode)
                }
        }
    }
}
