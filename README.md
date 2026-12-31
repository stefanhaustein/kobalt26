# kobalt26

Design notes and minimal prototype for a COBOL DSL and runtime in Kotlin. The goal is to establish the
feasibility of mechanical migrations of COBOL programs, so behavior can be
tested against the original COBOL before refactoring into idiomatic Kotlin.

Kotlin fits this approach because its pragmatic DSL features (property delegates, named and default
arguments, operator overloading, and trailing lambdas) represent COBOL data layouts, level-88
conditions, 1-based tables, optional verb clauses, and paragraphs with little boilerplate, while
remaining ordinary Kotlin code that IDE tools can analyze and refactor.

This is not a modernized COBOL language (for a COBOL-inspired JVM language, see
[Kobol](https://github.com/kobol-lang/kobol)). Preserving COBOL behavior takes priority over
idiomatic style in migrated code.

- **Target semantics**: IBM Enterprise COBOL.
- **Local verification**: GnuCOBOL (`cobc -std=ibm`) as a local reference compiler for differential
  testing.

## Design Notes

### DSL Style

- **Control flow and statements**: Native Kotlin if/else statements with lowercase DSL functions
  and named arguments (such as move, add, subtract, perform, and goTo), avoiding deferred-execution
  infix chains.
- **Paragraph references**: Paragraphs are ordinary Kotlin functions registered in execution order
  via `registerProcedure()`, and referenced as typed method references (`::PROCESS_TX`). This
  avoids constructor delegate bloat on large programs, keeps references compiler-checked, and lets
  paragraphs become normal function calls during later refactoring.

```cobol
       PROCESS-TX.
           IF NOT TX-VALID
               GO TO PROCESS-TX-EXIT
           END-IF
           IF TX-CREDIT
               ADD TX-AMOUNT TO WS-BALANCE ROUNDED
                   ON SIZE ERROR
                       MOVE 'Y' TO WS-OVERFLOW
               END-ADD
           ELSE
               SUBTRACT TX-AMOUNT FROM WS-BALANCE
           END-IF
           MOVE TX-DATE TO WS-LAST-DATE
           PERFORM LOG-ENTRY THRU LOG-ENTRY-EXIT.
```

```kotlin
fun PROCESS_TX() {
    if (!TX_VALID) {
        goTo(::PROCESS_TX_EXIT)
    }
    if (TX_CREDIT) {
        add(
            TX_AMOUNT,
            to = WS_BALANCE,
            rounded = true,
            onSizeError = {
                move("Y", to = WS_OVERFLOW)
            },
        )
    } else {
        subtract(TX_AMOUNT, from = WS_BALANCE)
    }
    move(TX_DATE, to = WS_LAST_DATE)
    perform(::LOG_ENTRY, thru = ::LOG_ENTRY_EXIT)
}
```

### Identifier Mapping

COBOL user-defined names map to Kotlin identifiers using a reversible rule:

1. Convert to uppercase (COBOL identifiers are case-insensitive).
2. Swap `_` and `-` (COBOL hyphens become underscores; COBOL-2002+ underscores become hyphens).
3. Prepend `_` if the identifier starts with a digit (for example `0000-MAIN`).
4. Wrap in backticks only if the result contains `-` (which only happens when the COBOL name
   contained `_`).

| COBOL | Kotlin |
|---|---|
| `WS-BALANCE` | `WS_BALANCE` |
| `0000-MAIN` | `_0000_MAIN` |
| `100` | `_100` |
| `CLASS` | `CLASS` |
| `WS_BALANCE` (COBOL-2002+) | `` `WS-BALANCE` `` |
| `WS-A_B` | `` `WS_A-B` `` |
| `0000_MAIN` | `` `_0000-MAIN` `` |

Because Kotlin keywords and the DSL functions are lowercase, uppercase names do not collide with
them. Standard COBOL-85 names need no backticks, the original COBOL name can be reconstructed from
a property name at runtime, and migrated identifiers remain easy to spot during later refactoring.

### Data Division and Copybooks

- **Records and copybooks**: 01-level records, nested sub-groups, and shared copybooks are modeled
  as CobolGroup subclasses with property delegates (Kotlin does not support structural types for
  inline nested lambdas; deeply nested groups are hoisted to top-level classes to keep class file
  names short). Each 01-level group is backed by a contiguous byte array, with fields claiming
  offsets in declaration order and accessed via qualified paths.
- **Field declarations**: Elementary fields use `pic("...")` with optional clauses such as usage,
  value, and blankWhenZero, covering alphanumeric, numeric, binary/packed, and edited pictures with
  one API.
- **Program scope**: 01-level items and paragraph methods live directly on the CobolProgram
  subclass. Duplicate paragraph names across sections are disambiguated by suffixing the Kotlin
  method name and passing the COBOL name via `paragraph(::fn, name = ...)`.

```cobol
       01  TX-RECORD.
           05  REC-TYPE         PIC X(1).
               88  TX-DETAIL    VALUE 'D'.
           05  RAW-PAYLOAD      PIC X(15).
           05  DETAIL-DATA REDEFINES RAW-PAYLOAD.
               10  TX-DATE      PIC 9(8).
               10  TX-AMOUNT    PIC S9(5)V99.
       01  WS-TOTAL             PIC S9(7)V99 COMP-3 VALUE 0.
```

```kotlin
class TxRecord : CobolGroup() {
    val REC_TYPE by pic("X(1)")
    val TX_DETAIL by cond88(REC_TYPE, "D")
    val RAW_PAYLOAD by pic("X(15)")
    class DetailData : CobolGroup() {
        val TX_DATE by pic("9(8)")
        val TX_AMOUNT by pic("S9(5)V99")
    }
    val DETAIL_DATA by redefines(RAW_PAYLOAD, ::DetailData)
}
val TX_RECORD by group(::TxRecord)
val WS_TOTAL by pic("S9(7)V99", usage = COMP_3, value = 0)
```

Procedure statements reference nested fields by qualified path (such as
`TX_RECORD.DETAIL_DATA.TX_AMOUNT`). When `TX-RECORD` comes from a copybook (`COPY TX-RECORD.`),
`TxRecord` is emitted as a standalone top-level class while the program keeps
`val TX_RECORD by group(::TxRecord)`.

### Encoding and Collating

- **Standard Java charsets**: Character encoding, space and zero byte values, and native unsigned
  byte collating order delegate to `java.nio.charset.Charset` (such as IBM037, IBM1047, or
  ISO_8859_1), configured per program instance.
- **Zoned-decimal sign overpunch**: A small encoding config pairs the Charset with a
  ZonedSignConvention (EBCDIC zoned nibbles vs ASCII IBM-style overpunch matching `cobc -std=ibm`,
  derived from the charset by default) and an optional collating override for PROGRAM COLLATING
  SEQUENCE.
- **Encoding-independent fields**: COMP-3 packed decimals and big-endian COMP binary integers use
  the same byte layout regardless of character encoding.

## Prototype Scope

The initial prototype targets a small COBOL subset that exercises the main semantic challenges,
verified against `cobc -std=ibm`.

### Implemented in the prototype

- **Data division** (runtime): CobolGroup backed by a contiguous byte array, `pic("...")` covering
  X, A, 9, S9, V, P, COMP-3, COMP, SIGN LEADING/TRAILING (including SEPARATE), numeric-edited and
  alphanumeric-edited masks, CURRENCY SIGN, DECIMAL-POINT IS COMMA, BLANK WHEN ZERO, JUSTIFIED
  RIGHT, REDEFINES, level-66 RENAMES, FILLER groups, elementary and group-level 88 conditions
  (cond88 supporting
  SET ... TO TRUE, value ranges, and ALL literals), 1-based multi-dimensional OCCURS (fixed-size
  and OCCURS DEPENDING ON) with INDEXED BY (CobolIndex), shared copybook classes, LINKAGE SECTION,
  and CobolEncoding for
  EBCDIC, ASCII, and custom ALPHABET / PROGRAM COLLATING SEQUENCE definitions.

- **Control flow** (runtime): Ordered paragraph methods registered via `registerProcedure()`
  (chunked automatically for large programs) with implicit fall-through, section-qualified
  paragraph references (OF/IN), PERFORM, PERFORM ... THRU, PERFORM ... TIMES/UNTIL/VARYING
  (including WITH TEST BEFORE/AFTER, multi-clause VARYING ... AFTER, and inline PERFORM), GO TO,
  GO TO ... DEPENDING ON, NEXT SENTENCE, CONTINUE, CALL ... USING (by reference, with persistent
  WORKING-STORAGE), GOBACK, and STOP RUN.

- **Operations** (runtime): MOVE (elementary, group, and CORRESPONDING), INITIALIZE (including
  REPLACING by category), ADD, SUBTRACT, MULTIPLY, DIVIDE (CORRESPONDING for ADD/SUBTRACT, GIVING,
  REMAINDER, multi-operand/multi-target, ROUNDED, ON SIZE ERROR, NOT ON SIZE ERROR), COMPUTE
  (including exponentiation `**`), reference modification (slice with arithmetic expressions),
  STRING, UNSTRING (including DELIMITER IN and COUNT IN), INSPECT (single-pass multi-clause
  TALLYING/REPLACING and CONVERTING), SEARCH (including VARYING) and SEARCH ALL (composite
  ASCENDING/DESCENDING keys and level-88 key conditions), encoding-aware comparisons, class
  conditions (NUMERIC, ALPHABETIC, ALPHABETIC-LOWER, ALPHABETIC-UPPER, and SPECIAL-NAMES CLASS),
  sign conditions, abbreviated combined relation conditions, SPECIAL-NAMES switches (SET ... TO
  ON/OFF), IF/ELSE, EVALUATE (including ALSO, ANY, THRU, NOT, and stacked WHEN clauses via Kotlin
  when), ACCEPT (input reader and FROM DATE/DAY/DAY-OF-WEEK/TIME via Clock), and DISPLAY (including
  UPON / WITH NO ADVANCING).

- **Sequential file I/O** (runtime): CobolFileSystem (LocalCobolFileSystem and
  InMemoryCobolFileSystem), SEQUENTIAL (fixed-length records) and LINE SEQUENTIAL files, multiple
  01-level FD records, FILE STATUS, OPEN (INPUT/OUTPUT/EXTEND), READ, WRITE, and CLOSE.

- **Transpiler** (transpiler): COBOL-to-Kotlin source generator using
  [parsek](https://github.com/kobjects/parsek) behind an internal IR with qualified field and
  subscript resolution, fixed-format column-7 continuation handling, and copybook generation.

- **Verification** (runtime and e2e): Unit tests in runtime covering EBCDIC/ASCII layouts,
  collating order, file I/O, edited pictures, and string/table ops; 7 differential tests in e2e
  transpiling COBOL fixtures and comparing against `cobc -std=ibm`; plus an opt-in NIST CCVS85
  corpus runner that downloads `newcob.val` into `e2e/build/nist` without checking third-party
  COBOL into the repository.

### Out of scope for the prototype

- Indexed/relative file I/O (VSAM KSDS/RRDS, REWRITE/DELETE/START)
- Host subsystems (EXEC SQL, EXEC CICS, EXEC DLI, JCL)
- Additional verbs and clauses (SORT/MERGE, intrinsic functions)
- XML/JSON statements, REPORT WRITER, ALTER, and OO COBOL

### NIST CCVS85 Diagnostic Snapshot

The opt-in NIST COBOL-85 runner exercises the `NC` (nucleus) module from `newcob.val` as a
diagnostic benchmark rather than a gated test suite. Current funnel numbers:

| Stage | Count | Notes |
|---|---|---|
| Extracted NC programs | 95 | |
| Transpiled to Kotlin | 92 | Remaining 3 (NC302M, NC303M, NC401M) are FIPS flagging tests using `ALTER` |
| Compiled with kotlinc | 92 | |
| Executed to completion | 92 | |
| Passed with 0 `FAIL*` lines | 90 | Remaining 2 (NC110M, NC113M) are manual visual-inspection tests with 0 `FAIL*` lines |

## Running Tests

```bash
./gradlew check
```

The e2e differential tests require GnuCOBOL (cobc) on PATH. To run tests without cobc:

```bash
./gradlew :runtime:test :transpiler:test
```

To run the opt-in NIST COBOL-85 corpus diagnostics (downloads `newcob.val.tar.gz` into
`e2e/build/nist`):

```bash
./gradlew :e2e:runNistCorpus
```
