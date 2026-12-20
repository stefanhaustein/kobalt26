package kobalt26.transpiler.frontend

import kobalt26.transpiler.ir.CobolProgramIr
import kobalt26.transpiler.ir.DataItemIr
import kobalt26.transpiler.ir.FieldRefIr
import kobalt26.transpiler.ir.FileDescIr
import kobalt26.transpiler.ir.FileOrgIr
import kobalt26.transpiler.ir.FileSelectIr
import kobalt26.transpiler.ir.SymbolResolver
import org.kobjects.parsek.tokenizer.Scanner

class CobolParser(
    private val scanner: Scanner<CobolTokenType>,
    private val copybookResolver: (String) -> String? = { null },
    private val fixedFormat: Boolean = true,
) {
    private val exprParser = ExpressionParser(scanner)
    private val dataParser = DataDivisionParser(scanner, copybookResolver, fixedFormat)
    private val procParser = ProcedureDivisionParser(scanner, exprParser)

    fun parseProgram(): CobolProgramIr {
        val programId = parseIdentificationDivision()
        val fileSelects = if (scanner.isWord("ENVIRONMENT")) {
            parseEnvironmentDivision()
        } else {
            emptyList()
        }
        val (fileDescs, workingStorage, linkageSection) = if (scanner.isWord("DATA")) {
            dataParser.parseDataDivision()
        } else {
            Triple(emptyList<FileDescIr>(), emptyList<DataItemIr>(), emptyList<DataItemIr>())
        }
        val (usingParams, paragraphs) = if (scanner.isWord("PROCEDURE")) {
            procParser.parseProcedureDivision()
        } else {
            emptyList<String>() to emptyList()
        }
        val raw = CobolProgramIr(
            programId = programId,
            fileSelects = fileSelects,
            fileDescs = fileDescs,
            dataItems = workingStorage,
            linkageItems = linkageSection,
            usingParams = usingParams,
            paragraphs = paragraphs,
        )
        return SymbolResolver(raw).resolve()
    }

    fun parseCopybook(): List<DataItemIr> = dataParser.parseCopybook()

    private fun parseIdentificationDivision(): String {
        scanner.consume("IDENTIFICATION")
        scanner.consume("DIVISION")
        scanner.consume(".")
        scanner.consume("PROGRAM-ID")
        scanner.consume(".")
        val id = scanner.consume(CobolTokenType.WORD).text
        scanner.consume(".")
        // Skip any remaining identification metadata until DATA/ENVIRONMENT/PROCEDURE DIVISION
        while (!scanner.eof && !scanner.isWord("DATA")
            && !scanner.isWord("ENVIRONMENT") && !scanner.isWord("PROCEDURE")
        ) {
            scanner.consume()
        }
        return id
    }

    private fun parseEnvironmentDivision(): List<FileSelectIr> {
        scanner.consume("ENVIRONMENT")
        scanner.consume("DIVISION")
        scanner.consume(".")
        val selects = mutableListOf<FileSelectIr>()
        while (!scanner.eof && !scanner.isWord("DATA") && !scanner.isWord("PROCEDURE")) {
            when {
                scanner.isWord("INPUT-OUTPUT") -> {
                    scanner.consume("INPUT-OUTPUT")
                    scanner.consume("SECTION")
                    scanner.consume(".")
                }
                scanner.isWord("FILE-CONTROL") -> {
                    scanner.consume("FILE-CONTROL")
                    scanner.consume(".")
                }
                scanner.isWord("SELECT") -> {
                    selects.add(parseSelectClause())
                }
                else -> scanner.consume()
            }
        }
        return selects
    }

    private fun parseSelectClause(): FileSelectIr {
        scanner.consume("SELECT")
        val fileName = scanner.consume(CobolTokenType.WORD).text
        var assignTo = fileName
        var org = FileOrgIr.SEQUENTIAL
        var status: FieldRefIr? = null

        while (!scanner.eof && !scanner.isSymbol(".")) {
            if (scanner.tryConsume(",") || scanner.tryConsume(";")) continue
            when {
                scanner.tryConsume("ASSIGN") -> {
                    scanner.tryConsume("TO")
                    val tok = scanner.consume()
                    assignTo = if (tok.type == CobolTokenType.STRING) {
                        unquoteCobol(tok.text)
                    } else {
                        tok.text
                    }
                }
                scanner.tryConsume("ORGANIZATION") -> {
                    scanner.tryConsume("IS")
                    if (scanner.tryConsume("LINE")) {
                        scanner.consume("SEQUENTIAL")
                        org = FileOrgIr.LINE_SEQUENTIAL
                    } else {
                        scanner.consume("SEQUENTIAL")
                        org = FileOrgIr.SEQUENTIAL
                    }
                }
                scanner.tryConsume("LINE") -> {
                    scanner.consume("SEQUENTIAL")
                    org = FileOrgIr.LINE_SEQUENTIAL
                }
                scanner.tryConsume("FILE") || scanner.isWord("STATUS") -> {
                    scanner.consume("STATUS")
                    scanner.tryConsume("IS")
                    status = exprParser.parseFieldRef()
                }
                else -> scanner.consume()
            }
        }
        scanner.consume(".")
        return FileSelectIr(fileName, assignTo, org, status)
    }

    companion object {
        fun parse(
            source: String,
            fixedFormat: Boolean = true,
            copybookResolver: (String) -> String? = { null },
        ): CobolProgramIr = CobolParser(
            CobolLexer.scanner(source, fixedFormat),
            copybookResolver = copybookResolver,
            fixedFormat = fixedFormat,
        ).parseProgram()

        fun parseCopybook(
            source: String,
            fixedFormat: Boolean = true,
            copybookResolver: (String) -> String? = { null },
        ): List<DataItemIr> = CobolParser(
            CobolLexer.scanner(source, fixedFormat),
            copybookResolver = copybookResolver,
            fixedFormat = fixedFormat,
        ).parseCopybook()
    }
}
