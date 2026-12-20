package kobalt26.transpiler.ir

enum class UsageIr {
    DISPLAY,
    COMP,
    COMP_3,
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
    val recordItem: DataItemIr,
)

sealed interface ValueSpecIr {
    data class StringLiteral(val text: String) : ValueSpecIr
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
    val value: ValueSpecIr? = null,
    val blankWhenZero: Boolean = false,
    val redefines: String? = null,
    val occurs: Int? = null,
    val children: List<DataItemIr> = emptyList(),
    val copybookClass: String? = null,
) {
    val isFiller: Boolean get() = name == "FILLER"
    val isCondition: Boolean get() = level == 88
    val isGroup: Boolean get() = pic == null && !isCondition
}

data class FieldRefIr(
    val name: String,
    val qualifiers: List<String> = emptyList(),
    val subscript: ExprIr? = null,
    val resolvedPath: List<String> = emptyList(),
)

sealed interface ExprIr {
    data class Ref(val ref: FieldRefIr) : ExprIr
    data class StringLit(val text: String) : ExprIr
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

sealed interface StatementIr {
    data class Move(val source: ExprIr, val targets: List<FieldRefIr>) : StatementIr
    data class Add(
        val source: ExprIr,
        val target: FieldRefIr? = null,
        val toOperand: ExprIr? = null,
        val giving: FieldRefIr? = null,
        val rounded: Boolean = false,
        val onSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr
    data class Subtract(
        val source: ExprIr,
        val target: FieldRefIr? = null,
        val fromOperand: ExprIr? = null,
        val giving: FieldRefIr? = null,
        val rounded: Boolean = false,
        val onSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr
    data class Multiply(
        val source: ExprIr,
        val byOperand: ExprIr,
        val giving: FieldRefIr? = null,
        val rounded: Boolean = false,
        val onSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr
    data class Divide(
        val first: ExprIr,
        val second: ExprIr,
        val isBy: Boolean,
        val giving: FieldRefIr? = null,
        val remainder: FieldRefIr? = null,
        val rounded: Boolean = false,
        val onSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr
    data class Initialize(val targets: List<FieldRefIr>) : StatementIr
    data class Compute(
        val target: FieldRefIr,
        val expression: ExprIr,
        val rounded: Boolean = false,
        val onSizeError: List<StatementIr> = emptyList(),
    ) : StatementIr
    data class SetTrue(val target: FieldRefIr) : StatementIr
    data class If(
        val condition: ExprIr,
        val thenBranch: List<StatementIr>,
        val elseBranch: List<StatementIr> = emptyList(),
    ) : StatementIr
    data class Evaluate(
        val subject: ExprIr,
        val branches: List<WhenBranchIr>,
        val otherBranch: List<StatementIr> = emptyList(),
    ) : StatementIr
    data class Perform(
        val target: String,
        val thru: String? = null,
        val varying: VaryingIr? = null,
        val until: ExprIr? = null,
    ) : StatementIr
    data class InlinePerform(
        val varying: VaryingIr? = null,
        val until: ExprIr? = null,
        val body: List<StatementIr>,
    ) : StatementIr
    data class Open(val entries: List<Pair<OpenModeIr, List<String>>>) : StatementIr
    data class Read(
        val fileName: String,
        val into: FieldRefIr? = null,
        val atEnd: List<StatementIr> = emptyList(),
        val notAtEnd: List<StatementIr> = emptyList(),
    ) : StatementIr
    data class Write(
        val record: FieldRefIr,
        val from: ExprIr? = null,
    ) : StatementIr
    data class Close(val fileNames: List<String>) : StatementIr
    data class GoTo(val target: String) : StatementIr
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
)
