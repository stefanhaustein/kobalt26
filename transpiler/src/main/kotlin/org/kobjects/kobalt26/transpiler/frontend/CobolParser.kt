package org.kobjects.kobalt26.transpiler.frontend

import org.kobjects.kobalt26.transpiler.ir.AlphabetAtomIr
import org.kobjects.kobalt26.transpiler.ir.AlphabetEntryIr
import org.kobjects.kobalt26.transpiler.ir.CobolProgramIr
import org.kobjects.kobalt26.transpiler.ir.DataItemIr
import org.kobjects.kobalt26.transpiler.ir.FieldRefIr
import org.kobjects.kobalt26.transpiler.ir.FileOrgIr
import org.kobjects.kobalt26.transpiler.ir.FileSelectIr
import org.kobjects.kobalt26.transpiler.ir.SwitchIr
import org.kobjects.kobalt26.transpiler.ir.SymbolResolver
import org.kobjects.kobalt26.transpiler.ir.UserClassIr
import org.kobjects.parsek.tokenizer.Scanner

class CobolParser(
    private val scanner: Scanner<CobolTokenType>,
    private val copybookResolver: (String) -> String? = { null },
    private val fixedFormat: Boolean = true,
) {
    private val exprParser = ExpressionParser(scanner)
    private val dataParser = DataDivisionParser(scanner, copybookResolver, fixedFormat)
    private val procParser = ProcedureDivisionParser(scanner, exprParser)

    private data class EnvDivisionResult(
        val fileSelects: List<FileSelectIr> = emptyList(),
        val collatingAlphabet: List<AlphabetEntryIr>? = null,
        val userClasses: List<UserClassIr> = emptyList(),
        val switches: List<SwitchIr> = emptyList(),
        val currencySymbol: Char = '$',
        val decimalPointIsComma: Boolean = false,
    )

    private class SpecialNamesState {
        val alphabets = mutableMapOf<String, List<AlphabetEntryIr>?>()
        val userClasses = mutableListOf<UserClassIr>()
        val switches = mutableListOf<SwitchIr>()
        var currencySymbol: Char = '$'
        var decimalPointIsComma: Boolean = false
    }

    fun parseProgram(): CobolProgramIr {
        val programId = parseIdentificationDivision()
        val env = if (scanner.isWord("ENVIRONMENT")) {
            parseEnvironmentDivision()
        } else {
            EnvDivisionResult()
        }
        dataParser.configure(decimalPointIsComma = env.decimalPointIsComma)
        val (fileDescs, workingStorage, linkageSection) = if (scanner.isWord("DATA")) {
            dataParser.parseDataDivision()
        } else {
            Triple(emptyList(), emptyList(), emptyList())
        }
        val conditionNames = mutableSetOf<String>()
        fun collectConditions(items: List<DataItemIr>) {
            for (item in items) {
                if (item.isCondition) conditionNames.add(item.name)
                collectConditions(item.children)
            }
        }
        for (fd in fileDescs) collectConditions(fd.recordItems)
        collectConditions(workingStorage)
        collectConditions(linkageSection)
        for (sw in env.switches) {
            sw.onStatusName?.let(conditionNames::add)
            sw.offStatusName?.let(conditionNames::add)
        }
        val classNames = env.userClasses.mapTo(mutableSetOf()) { it.name }
        exprParser.configure(
            conditionNames,
            classNames,
            decimalPointIsComma = env.decimalPointIsComma,
        )

        val (usingParams, paragraphs) = if (scanner.isWord("PROCEDURE")) {
            procParser.parseProcedureDivision()
        } else {
            emptyList<String>() to emptyList()
        }
        val raw = CobolProgramIr(
            programId = programId,
            fileSelects = env.fileSelects,
            fileDescs = fileDescs,
            dataItems = workingStorage,
            linkageItems = linkageSection,
            usingParams = usingParams,
            paragraphs = paragraphs,
            programCollatingAlphabet = env.collatingAlphabet,
            userClasses = env.userClasses,
            switches = env.switches,
            currencySymbol = env.currencySymbol,
            decimalPointIsComma = env.decimalPointIsComma,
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

    private fun parseEnvironmentDivision(): EnvDivisionResult {
        scanner.consume("ENVIRONMENT")
        scanner.consume("DIVISION")
        scanner.consume(".")
        val selects = mutableListOf<FileSelectIr>()
        var collatingName: String? = null
        val special = SpecialNamesState()
        while (!scanner.eof && !scanner.isWord("DATA") && !scanner.isWord("PROCEDURE")) {
            when {
                scanner.isWord("OBJECT-COMPUTER") -> {
                    collatingName = parseObjectComputer() ?: collatingName
                }
                scanner.isWord("SPECIAL-NAMES") -> {
                    parseSpecialNames(special)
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
        return EnvDivisionResult(
            fileSelects = selects,
            collatingAlphabet = collatingName?.let { special.alphabets[it] },
            userClasses = special.userClasses,
            switches = special.switches,
            currencySymbol = special.currencySymbol,
            decimalPointIsComma = special.decimalPointIsComma,
        )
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

    private fun parseSpecialNames(special: SpecialNamesState) {
        scanner.consume("SPECIAL-NAMES")
        scanner.consume(".")
        while (!scanner.eof && !scanner.isSymbol(".") && !isEnvHeaderStart()) {
            when {
                scanner.tryConsume("ALPHABET") -> {
                    val name = scanner.consume(CobolTokenType.WORD).text
                    scanner.tryConsume("IS")
                    special.alphabets[name] = parseAlphabetSpec()
                }
                scanner.tryConsume("CLASS") -> {
                    val name = scanner.consume(CobolTokenType.WORD).text
                    scanner.tryConsume("IS")
                    special.userClasses.add(
                        UserClassIr(name, parseAlphabetEntries(allowAlso = false)),
                    )
                }
                scanner.tryConsume("CURRENCY") -> {
                    scanner.tryConsume("SIGN")
                    scanner.tryConsume("IS")
                    if (!scanner.eof && !scanner.isSymbol(".")) {
                        val tok = scanner.consume()
                        val raw = if (tok.type == CobolTokenType.STRING) {
                            unquoteCobol(tok.text)
                        } else {
                            tok.text
                        }
                        require(raw.length == 1) {
                            "CURRENCY SIGN must be a single character, got '$raw'"
                        }
                        special.currencySymbol = raw[0]
                    }
                }
                scanner.tryConsume("DECIMAL-POINT") -> {
                    scanner.tryConsume("IS")
                    scanner.consume("COMMA")
                    special.decimalPointIsComma = true
                }
                scanner.current.type == CobolTokenType.WORD && looksLikeSwitchClause() -> {
                    special.switches.add(parseSwitchClause())
                }
                else -> scanner.consume()
            }
        }
        scanner.tryConsume(".")
    }

    private fun looksLikeSwitchClause(): Boolean {
        val name = scanner.current.text
        if (name in SPECIAL_NAMES_KEYWORDS) return false
        if (name.startsWith("SWITCH")) return true
        val l1 = scanner.lookAhead(1).text
        if (l1 == "ON" || l1 == "OFF") return true
        if (l1 == "IS") {
            val l3 = scanner.lookAhead(3).text
            if (l3 == "ON" || l3 == "OFF") return true
        }
        val l2 = scanner.lookAhead(2).text
        return l2 == "ON" || l2 == "OFF"
    }

    private fun parseSwitchClause(): SwitchIr {
        val sysName = scanner.consume(CobolTokenType.WORD).text
        var mnemonic: String? = null
        var onStatus: String? = null
        var offStatus: String? = null
        if (scanner.tryConsume("IS")) {
            mnemonic = scanner.consume(CobolTokenType.WORD).text
        } else if (scanner.current.type == CobolTokenType.WORD
            && !scanner.isWordIn("ON", "OFF")
            && scanner.current.text !in SPECIAL_NAMES_KEYWORDS
            && scanner.lookAhead(1).text in setOf("ON", "OFF")
        ) {
            mnemonic = scanner.consume(CobolTokenType.WORD).text
        }
        while (scanner.isWordIn("ON", "OFF")) {
            val isOn = scanner.consume().text == "ON"
            scanner.tryConsume("STATUS")
            scanner.tryConsume("IS")
            val statusName = scanner.consume(CobolTokenType.WORD).text
            if (isOn) onStatus = statusName else offStatus = statusName
        }
        return SwitchIr(sysName, mnemonic, onStatus, offStatus)
    }

    private fun parseAlphabetSpec(): List<AlphabetEntryIr>? {
        if (scanner.tryConsumeAny("NATIVE", "STANDARD-1", "STANDARD-2", "EBCDIC")) {
            return null
        }
        return parseAlphabetEntries(allowAlso = true)
    }

    private fun parseAlphabetEntries(allowAlso: Boolean): List<AlphabetEntryIr> {
        val entries = mutableListOf<AlphabetEntryIr>()
        while (!scanner.eof && isAlphabetAtomStart()) {
            val first = parseAlphabetAtom()
            when {
                scanner.tryConsumeAny("THRU", "THROUGH") -> {
                    val second = parseAlphabetAtom()
                    entries.add(AlphabetEntryIr.Range(first, second))
                }
                allowAlso && scanner.isWord("ALSO") -> {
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
        private val SPECIAL_NAMES_KEYWORDS = setOf(
            "ALPHABET", "CLASS", "CURRENCY", "DECIMAL-POINT", "SYMBOLIC", "CHARACTERS",
            "ON", "OFF", "STATUS", "IS", "ARE", "IN",
        )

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
