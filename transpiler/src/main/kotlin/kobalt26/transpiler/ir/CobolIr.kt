package kobalt26.transpiler.ir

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
    data class StringLiteral(val text: String) : ValueSpecIr
    data class AllLiteral(val text: String) : ValueSpecIr
    data class NumberLiteral(val text: String) : ValueSpecIr
    data class Figurative(val name: String) : ValueSpecIr
    data class ConditionValues(val entries: List<ConditionEntryIr>) : ValueSpecIr
}

sealed interface ConditionEntryIr {
    data class Single(val value: ValueSpecIr) : ConditionEntryIr
    data class Range(val from: ValueSpecIr, val to: ValueSpecIr) : ConditionEntryIr
}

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
    val occurs: Int? = null,
    val indexedBy: List<String> = emptyList(),
    val children: List<DataItemIr> = emptyList(),
    val copybookClass: String? = null,
    val isAnonymous: Boolean = false,
    val emitName: String? = null,
) {
    val kotlinName: String get() = emitName ?: name
    val isFiller: Boolean get() = name == "FILLER" || isAnonymous
    val isCondition: Boolean get() = level == 88
    val isIndex: Boolean get() = usage == UsageIr.INDEX && children.isEmpty()
    val isGroup: Boolean get() = pic == null && !isCondition && !isIndex
}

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

data class InspectTallyIr(
    val counter: FieldRefIr,
    val mode: String,
    val pattern: ExprIr? = null,
    val before: ExprIr? = null,
    val after: ExprIr? = null,
)

data class InspectReplaceIr(
    val mode: String,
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
    data class StringLit(val text: String) : ExprIr
    data class AllLit(val text: String) : ExprIr
    data class NumberLit(val text: String) : ExprIr
    data class Figurative(val name: String) : ExprIr
    data class Unary(val op: String, val operand: ExprIr) : ExprIr
    data class Binary(val op: String, val left: ExprIr, val right: ExprIr) : ExprIr
}

data class VaryingIr(
    val variable: FieldRefIr,
    val from: ExprIr,
    val by: ExprIr,
    val until: ExprIr,
)

data class WhenBranchIr(
    val match: ExprIr,
    val body: List<StatementIr>,
)

data class CorrPairIr(
    val source: FieldRefIr,
    val target: FieldRefIr,
)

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
    data class Add(
        val sources: List<ExprIr>,
        val toTargets: List<ArithTargetIr> = emptyList(),
        val toOperand: ExprIr? = null,
        val giving: List<ArithTargetIr> = emptyList(),
        val onSizeError: List<StatementIr> = emptyList(),
        val notOnSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(onSizeError, notOnSizeError)
    }
    data class AddCorresponding(
        val source: FieldRefIr,
        val target: FieldRefIr,
        val rounded: Boolean = false,
        val onSizeError: List<StatementIr> = emptyList(),
        val notOnSizeError: List<StatementIr> = emptyList(),
        val pairs: List<CorrPairIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(onSizeError, notOnSizeError)
    }
    data class Subtract(
        val sources: List<ExprIr>,
        val fromTargets: List<ArithTargetIr> = emptyList(),
        val fromOperand: ExprIr? = null,
        val giving: List<ArithTargetIr> = emptyList(),
        val onSizeError: List<StatementIr> = emptyList(),
        val notOnSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(onSizeError, notOnSizeError)
    }
    data class SubtractCorresponding(
        val source: FieldRefIr,
        val target: FieldRefIr,
        val rounded: Boolean = false,
        val onSizeError: List<StatementIr> = emptyList(),
        val notOnSizeError: List<StatementIr> = emptyList(),
        val pairs: List<CorrPairIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(onSizeError, notOnSizeError)
    }
    data class Multiply(
        val source: ExprIr,
        val byTargets: List<ArithTargetIr> = emptyList(),
        val byOperand: ExprIr? = null,
        val giving: List<ArithTargetIr> = emptyList(),
        val onSizeError: List<StatementIr> = emptyList(),
        val notOnSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(onSizeError, notOnSizeError)
    }
    data class Divide(
        val first: ExprIr,
        val secondTargets: List<ArithTargetIr> = emptyList(),
        val secondOperand: ExprIr? = null,
        val isBy: Boolean,
        val giving: List<ArithTargetIr> = emptyList(),
        val remainder: FieldRefIr? = null,
        val onSizeError: List<StatementIr> = emptyList(),
        val notOnSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(onSizeError, notOnSizeError)
    }
    data class Initialize(val targets: List<FieldRefIr>) : StatementIr
    data class Compute(
        val targets: List<ArithTargetIr>,
        val expression: ExprIr,
        val onSizeError: List<StatementIr> = emptyList(),
        val notOnSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(onSizeError, notOnSizeError)
    }
    data class SetTrue(val targets: List<FieldRefIr>) : StatementIr
    data class SetIndex(
        val indices: List<FieldRefIr>,
        val mode: String,
        val value: ExprIr,
    ) : StatementIr
    data class StringStmt(
        val parts: List<StringPartIr>,
        val into: FieldRefIr,
        val pointer: FieldRefIr? = null,
        val onOverflow: List<StatementIr> = emptyList(),
        val notOnOverflow: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(onOverflow, notOnOverflow)
    }
    data class UnstringStmt(
        val source: ExprIr,
        val delimiters: List<UnstringDelimIr> = emptyList(),
        val into: List<FieldRefIr>,
        val pointer: FieldRefIr? = null,
        val tallying: FieldRefIr? = null,
        val onOverflow: List<StatementIr> = emptyList(),
        val notOnOverflow: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(onOverflow, notOnOverflow)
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
    data class If(
        val condition: ExprIr,
        val thenBranch: List<StatementIr>,
        val elseBranch: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(thenBranch, elseBranch)
    }
    data class Evaluate(
        val subject: ExprIr,
        val branches: List<WhenBranchIr>,
        val otherBranch: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = branches.map { it.body } + listOf(otherBranch)
    }
    data class Perform(
        val target: String,
        val thru: String? = null,
        val times: ExprIr? = null,
        val varying: List<VaryingIr> = emptyList(),
        val until: ExprIr? = null,
        val testAfter: Boolean = false,
    ) : StatementIr
    data class InlinePerform(
        val times: ExprIr? = null,
        val varying: List<VaryingIr> = emptyList(),
        val until: ExprIr? = null,
        val testAfter: Boolean = false,
        val body: List<StatementIr>,
    ) : StatementIr {
        override fun childStatementLists() = listOf(body)
    }
    data class Open(val entries: List<Pair<OpenModeIr, List<String>>>) : StatementIr
    data class Read(
        val fileName: String,
        val into: FieldRefIr? = null,
        val atEnd: List<StatementIr> = emptyList(),
        val notAtEnd: List<StatementIr> = emptyList(),
    ) : StatementIr {
        override fun childStatementLists() = listOf(atEnd, notAtEnd)
    }
    data class Write(
        val record: FieldRefIr,
        val from: ExprIr? = null,
    ) : StatementIr
    data class Close(val fileNames: List<String>) : StatementIr
    data class GoTo(val target: String) : StatementIr
    data class GoToDepending(val targets: List<String>, val selector: FieldRefIr) : StatementIr
    data class SentenceBlock(val statements: List<StatementIr>) : StatementIr {
        override fun childStatementLists() = listOf(statements)
    }
    data object NextSentence : StatementIr
    data object Continue : StatementIr
    data class Call(
        val programName: String,
        val usingArgs: List<FieldRefIr> = emptyList(),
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
    data class Figurative(val name: String) : AlphabetAtomIr
}

sealed interface AlphabetEntryIr {
    data class Single(val atom: AlphabetAtomIr) : AlphabetEntryIr
    data class Range(val from: AlphabetAtomIr, val to: AlphabetAtomIr) : AlphabetEntryIr
    data class Also(val atoms: List<AlphabetAtomIr>) : AlphabetEntryIr
}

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
)
