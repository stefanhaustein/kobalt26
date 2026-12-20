package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.kobalt26.transpiler.ir.AlphabetAtomIr
import org.kobjects.kobalt26.transpiler.ir.AlphabetEntryIr
import org.kobjects.kobalt26.transpiler.ir.CobolProgramIr
import org.kobjects.kobalt26.transpiler.ir.DataItemIr
import org.kobjects.kobalt26.transpiler.ir.FieldRefIr
import org.kobjects.kobalt26.transpiler.ir.FileOrgIr
import org.kobjects.kobalt26.transpiler.ir.FileSelectIr
import org.kobjects.kobalt26.transpiler.ir.SymbolResolver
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
        val (fileSelects, collatingAlphabet) = if (scanner.isWord("ENVIRONMENT")) {
            parseEnvironmentDivision()
        } else {
            emptyList<FileSelectIr>() to null
        }
        val (fileDescs, workingStorage, linkageSection) = if (scanner.isWord("DATA")) {
            dataParser.parseDataDivision()
        } else {
            Triple(emptyList(), emptyList(), emptyList())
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
            programCollatingAlphabet = collatingAlphabet,
        )
        return SymbolResolver(raw).resolve()
    }

    fun parseCopybook(): List<DataItemIr> =
        SymbolResolver.disambiguateItems(dataParser.parseCopybook())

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

    private fun parseEnvironmentDivision(): Pair<List<FileSelectIr>, List<AlphabetEntryIr>?> {
        scanner.consume("ENVIRONMENT")
        scanner.consume("DIVISION")
        scanner.consume(".")
        val selects = mutableListOf<FileSelectIr>()
        var collatingName: String? = null
        val alphabets = mutableMapOf<String, List<AlphabetEntryIr>?>()
        while (!scanner.eof && !scanner.isWord("DATA") && !scanner.isWord("PROCEDURE")) {
            when {
                scanner.isWord("OBJECT-COMPUTER") -> {
                    collatingName = parseObjectComputer() ?: collatingName
                }
                scanner.isWord("SPECIAL-NAMES") -> {
                    parseSpecialNames(alphabets)
                }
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
        return selects to collatingName?.let { alphabets[it] }
    }

    private fun parseObjectComputer(): String? {
        scanner.consume("OBJECT-COMPUTER")
        scanner.consume(".")
        var collatingName: String? = null
        while (!scanner.eof && !scanner.isSymbol(".") && !isEnvHeaderStart()) {
            val consumedProgram = scanner.tryConsume("PROGRAM")
            if (scanner.tryConsume("COLLATING")) {
                scanner.tryConsume("SEQUENCE")
                scanner.tryConsume("IS")
                collatingName = scanner.consume(CobolTokenType.WORD).text
            } else if (!consumedProgram) {
                scanner.consume()
            }
        }
        scanner.tryConsume(".")
        return collatingName
    }

    private fun parseSpecialNames(alphabets: MutableMap<String, List<AlphabetEntryIr>?>) {
        scanner.consume("SPECIAL-NAMES")
        scanner.consume(".")
        while (!scanner.eof && !scanner.isSymbol(".") && !isEnvHeaderStart()) {
            if (scanner.tryConsume("ALPHABET")) {
                val name = scanner.consume(CobolTokenType.WORD).text
                scanner.tryConsume("IS")
                alphabets[name] = parseAlphabetSpec()
            } else {
                scanner.consume()
            }
        }
        scanner.tryConsume(".")
    }

    private fun parseAlphabetSpec(): List<AlphabetEntryIr>? {
        if (scanner.tryConsumeAny("NATIVE", "STANDARD-1", "STANDARD-2", "EBCDIC")) {
            return null
        }
        val entries = mutableListOf<AlphabetEntryIr>()
        while (!scanner.eof && isAlphabetAtomStart()) {
            val first = parseAlphabetAtom()
            when {
                scanner.tryConsumeAny("THRU", "THROUGH") -> {
                    val second = parseAlphabetAtom()
                    entries.add(AlphabetEntryIr.Range(first, second))
                }
                scanner.isWord("ALSO") -> {
                    val group = mutableListOf(first)
                    while (scanner.tryConsume("ALSO")) {
                        group.add(parseAlphabetAtom())
                    }
                    entries.add(AlphabetEntryIr.Also(group))
                }
                else -> entries.add(AlphabetEntryIr.Single(first))
            }
        }
        return entries
    }

    private fun isAlphabetAtomStart(): Boolean {
        val tok = scanner.current
        return tok.type == CobolTokenType.STRING
            || (tok.type == CobolTokenType.WORD && tok.text.all(Char::isDigit))
            || (tok.type == CobolTokenType.WORD && parseFigurative(tok.text) != null)
    }

    private fun parseAlphabetAtom(): AlphabetAtomIr {
        val tok = scanner.current
        return when {
            tok.type == CobolTokenType.STRING -> {
                scanner.consume()
                AlphabetAtomIr.Literal(unquoteCobol(tok.text))
            }
            tok.type == CobolTokenType.WORD && tok.text.all(Char::isDigit) -> {
                scanner.consume()
                AlphabetAtomIr.Ordinal(tok.text.toInt())
            }
            tok.type == CobolTokenType.WORD && parseFigurative(tok.text) != null -> {
                scanner.consume()
                AlphabetAtomIr.Figurative(requireNotNull(parseFigurative(tok.text)))
            }
            else -> throw scanner.exception("Unsupported ALPHABET item '${tok.text}'")
        }
    }

    private fun isEnvHeaderStart(): Boolean = scanner.isWordIn(
        "SPECIAL-NAMES", "INPUT-OUTPUT", "FILE-CONTROL", "I-O-CONTROL", "DATA", "PROCEDURE",
    )

    private fun parseSelectClause(): FileSelectIr {
        scanner.consume("SELECT")
        val fileName = scanner.consume(CobolTokenType.WORD).text
        var assignTo = fileName
        var org = FileOrgIr.SEQUENTIAL
        var status: FieldRefIr? = null

        while (!scanner.eof && !scanner.isSymbol(".")) {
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
