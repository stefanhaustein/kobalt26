package org.kobjects.kobalt26.transpiler.ir

enum class UsageIr {
    DISPLAY,
    COMP,
    COMP_3,
    INDEX,
}

enum class SignModeIr {
    TRAILING,
    LEADING,
    TRAILING_SEPARATE,
    LEADING_SEPARATE,
}

enum class FileOrgIr {
    SEQUENTIAL,
    LINE_SEQUENTIAL,
}

enum class OpenModeIr {
    INPUT,
    OUTPUT,
    EXTEND,
}

enum class FigurativeIr {
    SPACES,
    ZEROS,
    QUOTES,
    LOW_VALUES,
    HIGH_VALUES,
}

enum class UnaryOpIr {
    NOT,
    PLUS,
    MINUS,
}

enum class BinaryOpIr(val isComparison: Boolean = false) {
    ADD,
    SUB,
    MUL,
    DIV,
    POW,
    EQ(isComparison = true),
    NEQ(isComparison = true),
    LT(isComparison = true),
    LE(isComparison = true),
    GT(isComparison = true),
    GE(isComparison = true),
    AND,
    OR,
}

enum class BuiltinClassIr {
    NUMERIC,
    ALPHABETIC,
    ALPHABETIC_LOWER,
    ALPHABETIC_UPPER,
}

enum class SetIndexModeIr {
    TO,
    UP,
    DOWN,
}

enum class InspectModeIr {
    CHARACTERS,
    ALL,
    LEADING,
    FIRST,
}

enum class InitializeCategoryIr {
    ALPHABETIC,
    ALPHANUMERIC,
    NUMERIC,
    ALPHANUMERIC_EDITED,
    NUMERIC_EDITED,
}

enum class AcceptSourceIr {
    DATE,
    DATE_YYYYMMDD,
    DAY,
    DAY_YYYYDDD,
    DAY_OF_WEEK,
    TIME,
}

data class ParaRefIr(
    val name: String,
    val section: String? = null,
)

data class EvalSubjectIr(
    val expr: ExprIr,
    val isBoolean: Boolean = false,
)

sealed interface EvalObjectIr {
    data object AnyMatch : EvalObjectIr
    data class ValueMatch(
        val value: ExprIr,
        val thru: ExprIr? = null,
        val negated: Boolean = false,
    ) : EvalObjectIr
}

data class EvalBranchIr(
    val clauses: List<List<EvalObjectIr>>,
    val body: List<StatementIr>,
)

data class FileSelectIr(
    val fileName: String,
    val assignTo: String,
    val organization: FileOrgIr = FileOrgIr.SEQUENTIAL,
    val fileStatus: FieldRefIr? = null,
)

data class FileDescIr(
    val fileName: String,
    val recordItems: List<DataItemIr>,
)

sealed interface ValueSpecIr {
    data class ConditionValues(val entries: List<ConditionEntryIr>) : ValueSpecIr
}

sealed interface ConditionEntryIr {
    data class Single(val value: LiteralIr) : ConditionEntryIr
    data class Range(val from: LiteralIr, val to: LiteralIr) : ConditionEntryIr
}

data class OccursKeyIr(
    val name: String,
    val ascending: Boolean,
)

data class DataItemIr(
    val level: Int,
    val name: String,
    val pic: String? = null,
    val usage: UsageIr = UsageIr.DISPLAY,
    val explicitUsage: Boolean = false,
    val value: ValueSpecIr? = null,
    val blankWhenZero: Boolean = false,
    val justifiedRight: Boolean = false,
    val signMode: SignModeIr? = null,
    val redefines: String? = null,
    val renamesTarget: FieldRefIr? = null,
    val renamesThru: FieldRefIr? = null,
    val occurs: Int? = null,
    val occursMin: Int? = null,
    val occursDependingOn: FieldRefIr? = null,
    val occursKeys: List<OccursKeyIr> = emptyList(),
    val indexedBy: List<String> = emptyList(),
    val children: List<DataItemIr> = emptyList(),
    val copybookRoot: String? = null,
    val isAnonymous: Boolean = false,
    val emitName: String? = null,
) {
    val kotlinName: String get() = emitName ?: name
    val isFiller: Boolean get() = name == "FILLER" || isAnonymous
    val isCondition: Boolean get() = level == 88
    val isRenames: Boolean get() = level == 66
    val isIndex: Boolean get() = usage == UsageIr.INDEX && children.isEmpty()
    val isGroup: Boolean get() = pic == null && !isCondition && !isIndex && !isRenames
}

fun List<DataItemIr>.singleCopybookRootOrNull(): DataItemIr? =
    singleOrNull()?.takeIf { it.level == 1 && it.isGroup }

data class RefModIr(
    val start: ExprIr,
    val length: ExprIr? = null,
)

data class FieldRefIr(
    val name: String,
    val qualifiers: List<String> = emptyList(),
    val subscripts: List<ExprIr> = emptyList(),
    val refMod: RefModIr? = null,
    val resolvedPath: List<String> = emptyList(),
    val occursDepths: List<Int> = emptyList(),
)

data class ArithTargetIr(
    val ref: FieldRefIr,
    val rounded: Boolean = false,
)

data class StringPartIr(
    val value: ExprIr,
    val delimitedBy: ExprIr? = null,
)

data class UnstringDelimIr(
    val value: ExprIr,
    val all: Boolean = false,
)

data class UnstringTargetIr(
    val field: FieldRefIr,
    val delimiter: FieldRefIr? = null,
    val count: FieldRefIr? = null,
)

data class InspectTallyIr(
    val counter: FieldRefIr,
    val mode: InspectModeIr,
    val pattern: ExprIr? = null,
    val before: ExprIr? = null,
    val after: ExprIr? = null,
)

data class InspectReplaceIr(
    val mode: InspectModeIr,
    val pattern: ExprIr? = null,
    val by: ExprIr,
    val before: ExprIr? = null,
    val after: ExprIr? = null,
)

data class InspectConvertIr(
    val from: ExprIr,
    val to: ExprIr,
    val before: ExprIr? = null,
    val after: ExprIr? = null,
)

sealed interface ExprIr {
    data class Ref(val ref: FieldRefIr) : ExprIr
    data class BoolLit(val value: Boolean) : ExprIr
    data class Unary(val op: UnaryOpIr, val operand: ExprIr) : ExprIr
    data class Binary(val op: BinaryOpIr, val left: ExprIr, val right: ExprIr) : ExprIr
    data class ClassTest(val target: ExprIr, val kind: BuiltinClassIr) : ExprIr
    data class UserClassTest(val target: ExprIr, val className: String) : ExprIr
}

sealed interface LiteralIr : ExprIr, ValueSpecIr {
    data class StringLit(val text: String) : LiteralIr
    data class AllLit(val text: String) : LiteralIr
    data class NumberLit(val text: String) : LiteralIr
    data class Figurative(val kind: FigurativeIr) : LiteralIr
}

data class VaryingIr(
    val variable: FieldRefIr,
    val from: ExprIr,
    val by: ExprIr,
    val until: ExprIr,
)

data class PerformControlIr(
    val times: ExprIr? = null,
    val varying: List<VaryingIr> = emptyList(),
    val until: ExprIr? = null,
    val testAfter: Boolean = false,
)

data class WhenBranchIr(
    val match: ExprIr,
    val body: List<StatementIr>,
)

data class SearchAllKeyCheckIr(
    val key: FieldRefIr,
    val value: ExprIr,
    val ascending: Boolean,
)

data class CorrPairIr(
    val source: FieldRefIr,
    val target: FieldRefIr,
)

enum class ArithVerbIr {
    ADD,
    SUBTRACT,
    MULTIPLY,
    DIVIDE_INTO,
    DIVIDE_BY,
}

data class HandlerPairIr(
    val on: List<StatementIr> = emptyList(),
    val notOn: List<StatementIr> = emptyList(),
) {
    val isEmpty: Boolean get() = on.isEmpty() && notOn.isEmpty()

    fun statementLists(): List<List<StatementIr>> = listOf(on, notOn)

    fun map(transform: (StatementIr) -> StatementIr): HandlerPairIr =
        if (isEmpty) this else HandlerPairIr(on.map(transform), notOn.map(transform))
}

sealed interface StatementIr {
    fun childStatementLists(): List<List<StatementIr>> = emptyList()

    data class Move(
        val source: ExprIr,
        val targets: List<FieldRefIr>,
        val rawLiteralTargets: Set<Int> = emptySet(),
    ) : StatementIr
    data class MoveCorresponding(
        val source: FieldRefIr,
        val targets: List<FieldRefIr>,
        val pairs: List<CorrPairIr> = emptyList(),
    ) : StatementIr
    data class Arithmetic(
        val verb: ArithVerbIr,
        val sources: List<ExprIr>,
        val inPlaceTargets: List<ArithTargetIr> = emptyList(),
        val givingOperand: ExprIr? = null,
        val givingTargets: List<ArithTargetIr> = emptyList(),
        val remainder: FieldRefIr? = null,
        val sizeError: HandlerPairIr = HandlerPairIr(),
    ) : StatementIr {
        override fun childStatementLists() = sizeError.statementLists()
    }
    data class ArithCorresponding(
        val verb: ArithVerbIr,
        val source: FieldRefIr,
        val target: FieldRefIr,
        val rounded: Boolean = false,
        val sizeError: HandlerPairIr = HandlerPairIr(),
        val pairs: List<CorrPairIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = sizeError.statementLists()
    }
    data class Initialize(
        val targets: List<FieldRefIr>,
        val replacing: List<Pair<InitializeCategoryIr, ExprIr>> = emptyList(),
    ) : StatementIr
    data class Compute(
        val targets: List<ArithTargetIr>,
        val expression: ExprIr,
        val sizeError: HandlerPairIr = HandlerPairIr(),
    ) : StatementIr {
        override fun childStatementLists() = sizeError.statementLists()
    }
    data class SetTrue(val targets: List<FieldRefIr>) : StatementIr
    data class SetSwitch(val updates: List<Pair<String, Boolean>>) : StatementIr
    data class SetIndex(
        val indices: List<FieldRefIr>,
        val mode: SetIndexModeIr,
        val value: ExprIr,
    ) : StatementIr
    data class StringStmt(
        val parts: List<StringPartIr>,
        val into: FieldRefIr,
        val pointer: FieldRefIr? = null,
        val overflow: HandlerPairIr = HandlerPairIr(),
    ) : StatementIr {
        override fun childStatementLists() = overflow.statementLists()
    }
    data class UnstringStmt(
        val source: ExprIr,
        val delimiters: List<UnstringDelimIr> = emptyList(),
        val into: List<UnstringTargetIr>,
        val pointer: FieldRefIr? = null,
        val tallying: FieldRefIr? = null,
        val overflow: HandlerPairIr = HandlerPairIr(),
    ) : StatementIr {
        override fun childStatementLists() = overflow.statementLists()
    }
    data class InspectStmt(
        val target: FieldRefIr,
        val tallying: List<InspectTallyIr> = emptyList(),
        val replacing: List<InspectReplaceIr> = emptyList(),
        val converting: InspectConvertIr? = null,
    ) : StatementIr
    data class Search(
        val table: FieldRefIr,
        val index: FieldRefIr? = null,
        val varying: FieldRefIr? = null,
        val atEnd: List<StatementIr> = emptyList(),
        val whenBranches: List<WhenBranchIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(atEnd) + whenBranches.map { it.body }
    }
    data class SearchAll(
        val table: FieldRefIr,
        val index: FieldRefIr? = null,
        val atEnd: List<StatementIr> = emptyList(),
        val condition: ExprIr,
        val keyChecks: List<SearchAllKeyCheckIr> = emptyList(),
        val body: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(atEnd, body)
    }
    data class If(
        val condition: ExprIr,
        val thenBranch: List<StatementIr>,
        val elseBranch: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(thenBranch, elseBranch)
    }
    data class Evaluate(
        val subjects: List<EvalSubjectIr>,
        val branches: List<EvalBranchIr>,
        val otherBranch: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = branches.map { it.body } + listOf(otherBranch)
    }
    data class Perform(
        val target: ParaRefIr,
        val thru: ParaRefIr? = null,
        val control: PerformControlIr = PerformControlIr(),
    ) : StatementIr
    data class InlinePerform(
        val control: PerformControlIr = PerformControlIr(),
        val body: List<StatementIr>,
    ) : StatementIr {
        override fun childStatementLists() = listOf(body)
    }
    data class Open(val entries: List<Pair<OpenModeIr, List<String>>>) : StatementIr
    data class Read(
        val fileName: String,
        val into: FieldRefIr? = null,
        val atEnd: HandlerPairIr = HandlerPairIr(),
    ) : StatementIr {
        override fun childStatementLists() = atEnd.statementLists()
    }
    data class Write(
        val record: FieldRefIr,
        val from: ExprIr? = null,
    ) : StatementIr
    data class Close(val fileNames: List<String>) : StatementIr
    data class GoTo(val target: ParaRefIr) : StatementIr
    data class GoToDepending(val targets: List<ParaRefIr>, val selector: FieldRefIr) : StatementIr
    data class SentenceBlock(val statements: List<StatementIr>) : StatementIr {
        override fun childStatementLists() = listOf(statements)
    }
    data object NextSentence : StatementIr
    data object Continue : StatementIr
    data class Call(
        val programName: String,
        val usingArgs: List<FieldRefIr> = emptyList(),
    ) : StatementIr
    data class Accept(
        val target: FieldRefIr,
        val from: AcceptSourceIr? = null,
    ) : StatementIr
    data class Display(val items: List<ExprIr>) : StatementIr
    data object Exit : StatementIr
    data object GoBack : StatementIr
    data object StopRun : StatementIr
}

data class ParagraphIr(
    val name: String,
    val statements: List<StatementIr>,
    val isSection: Boolean = false,
)

sealed interface AlphabetAtomIr {
    data class Literal(val text: String) : AlphabetAtomIr
    data class Ordinal(val value: Int) : AlphabetAtomIr
    data class Figurative(val kind: FigurativeIr) : AlphabetAtomIr
}

sealed interface AlphabetEntryIr {
    data class Single(val atom: AlphabetAtomIr) : AlphabetEntryIr
    data class Range(val from: AlphabetAtomIr, val to: AlphabetAtomIr) : AlphabetEntryIr
    data class Also(val atoms: List<AlphabetAtomIr>) : AlphabetEntryIr
}

data class UserClassIr(
    val name: String,
    val entries: List<AlphabetEntryIr>,
)

data class SwitchIr(
    val systemName: String,
    val mnemonicName: String? = null,
    val onStatusName: String? = null,
    val offStatusName: String? = null,
)

data class CobolProgramIr(
    val programId: String,
    val fileSelects: List<FileSelectIr> = emptyList(),
    val fileDescs: List<FileDescIr> = emptyList(),
    val dataItems: List<DataItemIr>,
    val linkageItems: List<DataItemIr> = emptyList(),
    val usingParams: List<String> = emptyList(),
    val paragraphs: List<ParagraphIr>,
    val mutableConditions: Set<List<String>> = emptySet(),
    val indices: List<String> = emptyList(),
    val programCollatingAlphabet: List<AlphabetEntryIr>? = null,
    val userClasses: List<UserClassIr> = emptyList(),
    val switches: List<SwitchIr> = emptyList(),
    val currencySymbol: Char = '$',
    val decimalPointIsComma: Boolean = false,
)
