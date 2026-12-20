# kobalt26

Prototype and design notes for a COBOL DSL and runtime in Kotlin. The goal is to establish the
feasibility of mechanical migration of COBOL programs onto the JVM, so behavior can be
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
- **Paragraph references**: Typed paragraph properties via delegates instead of raw strings, so
  references are checked by the Kotlin compiler and tracked by IDE navigation and rename tools.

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
val PROCESS_TX by paragraph {
    if (!TX_VALID) goTo(PROCESS_TX_EXIT)
    if (TX_CREDIT) {
        add(TX_AMOUNT, to = WS_BALANCE, rounded = true, onSizeError = {
            move("Y", to = WS_OVERFLOW)
        })
    } else {
        subtract(TX_AMOUNT, from = WS_BALANCE)
    }
    move(TX_DATE, to = WS_LAST_DATE)
    perform(LOG_ENTRY, thru = LOG_ENTRY_EXIT)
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
  as `CobolGroup` subclasses with property delegates (Kotlin does not support structural types for
  inline nested lambdas). Each 01-level group is backed by a contiguous byte array, with fields
  claiming offsets in declaration order and accessed via qualified paths.
- **Field declarations**: Elementary fields use `pic("...")` with optional clauses such as usage
  and value, covering alphanumeric, numeric, binary/packed, and (planned) edited pictures with one
  API.
- **Program scope**: 01-level items and paragraphs are declared directly on the `CobolProgram`
  subclass. If a 01-level item collides with a paragraph name, `paragraph(name = ...)` allows a
  disambiguated Kotlin property name; COBOL sections use nested section classes for scoped
  paragraph names.

```cobol
       01  TX-RECORD.
           05  REC-TYPE         PIC X(1).
               88  TX-DETAIL    VALUE 'D'.
           05  RAW-PAYLOAD      PIC X(15).
           05  DETAIL-DATA REDEFINES RAW-PAYLOAD.
               10  TX-DATE      PIC 9(8).
               10  TX-AMOUNT    PIC S9(5)V99.
       01  WS-TOTAL             PIC S9(7)V99 COMP-3 VALUE 0.

       PROCESS-TX.
           ADD TX-AMOUNT TO WS-TOTAL.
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

class TxSummary : CobolProgram() {
    val TX_RECORD by group(::TxRecord)
    val WS_TOTAL by pic("S9(7)V99", usage = COMP_3, value = "0")

    val PROCESS_TX by paragraph {
        add(TX_RECORD.DETAIL_DATA.TX_AMOUNT, to = WS_TOTAL)
    }
}
```

### Encoding and Collating

- **Standard Java charsets**: Character encoding, `SPACE` and `'0'` byte values, and native unsigned
  byte collating order delegate to `java.nio.charset.Charset` (such as `IBM037`, `IBM1047`, or
  `ISO_8859_1`), configured per program instance.
- **Zoned-decimal sign overpunch**: A small encoding config pairs the `Charset` with a
  `ZonedSignConvention` (EBCDIC zoned nibbles vs ASCII IBM-style overpunch matching `cobc -std=ibm`,
  derived from the charset by default) and an optional collating override for
  `PROGRAM COLLATING SEQUENCE`.
- **Encoding-independent fields**: COMP-3 packed decimals and big-endian COMP binary integers use
  the same byte layout regardless of character encoding.

## Prototype Scope

The initial prototype targets a small COBOL subset that exercises the main semantic challenges,
verified against `cobc -std=ibm`.

### Implemented in the prototype

- **Data division (`runtime`)**: `CobolGroup` backed by a contiguous byte array, `pic("...")`
  covering X, A, 9, S9, V, COMP-3, and COMP, REDEFINES, level-88 conditions (`cond88` supporting
  SET ... TO TRUE and value ranges), fixed-size 1-based OCCURS, and `CobolEncoding` for both EBCDIC
  and ASCII.
- **Control flow (`runtime`)**: Ordered paragraphs with implicit fall-through, PERFORM,
  PERFORM ... THRU, PERFORM ... UNTIL/VARYING, GO TO (including jumping to an EXIT paragraph inside
  a PERFORM ... THRU), nested section classes, and STOP RUN.
- **Operations (`runtime`)**: MOVE (elementary and group, with COBOL padding and truncation), ADD,
  SUBTRACT, COMPUTE with ROUNDED and ON SIZE ERROR, encoding-aware comparisons, IF/ELSE, EVALUATE
  (via Kotlin `when`), and DISPLAY.
- **Transpiler (`transpiler`)**: Minimal COBOL-to-Kotlin source generator using
  [parsek](https://github.com/kobjects/parsek) behind an internal IR with qualified field
  resolution, covering the prototype subset above.
- **Verification (`runtime` and `e2e`)**: Unit tests in `runtime` covering EBCDIC/ASCII byte
  layouts, collating order, and a direct hand-translated `tx_summary` test; differential tests in
  `e2e` transpiling `tx_summary.cob`, compiling the generated Kotlin, and comparing its output
  against `cobc -std=ibm`.

### Out of scope for the prototype

- File I/O (SELECT/FD, QSAM/VSAM, OPEN/READ/WRITE)
- Host subsystems (EXEC SQL, EXEC CICS, EXEC DLI, JCL)
- Complex verbs and clauses (SORT/MERGE, INSPECT, STRING/UNSTRING, SEARCH, CORRESPONDING, OCCURS
  DEPENDING ON, reference modification, intrinsic functions)
- XML/JSON statements, REPORT WRITER, ALTER, and OO COBOL

## Running Tests

```bash
./gradlew check
```

The `e2e` differential test requires GnuCOBOL (`cobc`) on `PATH`. To run tests without `cobc`:

```bash
./gradlew :runtime:test :transpiler:test
```
