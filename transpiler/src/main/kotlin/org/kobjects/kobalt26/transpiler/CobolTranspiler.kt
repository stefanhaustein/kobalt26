package org.kobjects.kobalt26.transpiler

import org.kobjects.kobalt26.transpiler.emit.IdentifierMapper
import org.kobjects.kobalt26.transpiler.emit.KotlinEmitter
import org.kobjects.kobalt26.transpiler.frontend.CobolParser
import org.kobjects.kobalt26.transpiler.ir.singleCopybookRootOrNull
import java.nio.file.Files
import java.nio.file.Path

object CobolTranspiler {
    fun transpile(
        cobolSource: String,
        packageName: String,
        className: String? = null,
        fixedFormat: Boolean = true,
        copybookResolver: (String) -> String? = { null },
    ): String = transpileProgram(
        cobolSource, packageName, className, fixedFormat, copybookResolver,
    ).second

    private fun transpileProgram(
        cobolSource: String,
        packageName: String,
        className: String? = null,
        fixedFormat: Boolean = true,
        copybookResolver: (String) -> String? = { null },
    ): Pair<String, String> {
        val ir = CobolParser.parse(
            cobolSource,
            fixedFormat = fixedFormat,
            copybookResolver = copybookResolver,
        )
        val resolvedClassName = className ?: IdentifierMapper.toClassName(ir.programId)
        val code = KotlinEmitter(
            packageName = packageName,
            classNameOverride = resolvedClassName,
        ).emit(ir)
        return resolvedClassName to code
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
        val root = items.singleCopybookRootOrNull() ?: return null
        val className = IdentifierMapper.toClassName(root.name)
        val code = KotlinEmitter(packageName = packageName, classNameOverride = className)
            .emitCopybook(root)
        return className to code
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
                    val (className, kotlinCode) =
                        transpileProgram(source, packageName, copybookResolver = resolver)
                    Files.writeString(packageDir.resolve("$className.kt"), kotlinCode)
                }
        }
    }
}
