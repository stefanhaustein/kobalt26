       IDENTIFICATION DIVISION.
       PROGRAM-ID. LEDGER-BATCH.

       ENVIRONMENT DIVISION.
       INPUT-OUTPUT SECTION.
       FILE-CONTROL.
           SELECT TX-IN ASSIGN TO "ledger_in.dat"
               ORGANIZATION IS LINE SEQUENTIAL
               FILE STATUS IS WS-IN-STAT.
           SELECT RPT-OUT ASSIGN TO "ledger_out.dat"
               ORGANIZATION IS LINE SEQUENTIAL
               FILE STATUS IS WS-OUT-STAT.

       DATA DIVISION.
       FILE SECTION.
       FD  TX-IN.
       01  IN-REC.
           05  IN-ACCT          PIC X(6).
           05  IN-KIND          PIC X(1).
               88  IN-CREDIT    VALUE 'C'.
               88  IN-DEBIT     VALUE 'D'.
           05  IN-AMT           PIC 9(5)V99.
       FD  RPT-OUT.
       01  RPT-LINE             PIC X(40).

       WORKING-STORAGE SECTION.
       01  WS-FLAGS.
           05  WS-IN-STAT       PIC X(2) VALUE SPACES.
           05  WS-OUT-STAT      PIC X(2) VALUE SPACES.
           05  WS-EOF           PIC X(1) VALUE 'N'.
               88  AT-EOF       VALUE 'Y'.

       01  WS-TOTALS.
           05  WS-COUNT         PIC 9(3) VALUE 0.
           05  WS-BALANCE       PIC S9(7)V99 COMP-3 VALUE 0.

       01  WS-OUT-BUF.
           05  OB-ACCT          PIC X(6).
           05  FILLER           PIC X(1) VALUE " ".
           05  OB-KIND          PIC X(1).
           05  FILLER           PIC X(1) VALUE " ".
           05  OB-AMT           PIC ZZZ,ZZ9.99-.
           05  FILLER           PIC X(5) VALUE " BAL=".
           05  OB-BAL           PIC ---,--9.99.

       PROCEDURE DIVISION.
       0000-MAIN.
           OPEN INPUT TX-IN OUTPUT RPT-OUT
           WRITE RPT-LINE FROM "LEDGER REPORT"
           PERFORM UNTIL AT-EOF
               READ TX-IN
                   AT END
                       SET AT-EOF TO TRUE
                   NOT AT END
                       ADD 1 TO WS-COUNT
                       IF IN-CREDIT
                           ADD IN-AMT TO WS-BALANCE
                           MOVE IN-AMT TO OB-AMT
                       ELSE
                           SUBTRACT IN-AMT FROM WS-BALANCE
                           COMPUTE OB-AMT = 0 - IN-AMT
                       END-IF
                       MOVE IN-ACCT TO OB-ACCT
                       MOVE IN-KIND TO OB-KIND
                       MOVE WS-BALANCE TO OB-BAL
                       WRITE RPT-LINE FROM WS-OUT-BUF
               END-READ
           END-PERFORM
           CLOSE TX-IN RPT-OUT
           DISPLAY "COUNT=" WS-COUNT " BAL=" WS-BALANCE
               " IN=" WS-IN-STAT " OUT=" WS-OUT-STAT
           STOP RUN.
