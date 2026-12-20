       IDENTIFICATION DIVISION.
       PROGRAM-ID. TX-SUMMARY.

       DATA DIVISION.
       WORKING-STORAGE SECTION.
       01  TX-TABLE.
           05  TX-ENTRY         PIC X(17) OCCURS 6 TIMES.

       01  TX-RECORD.
           05  REC-TYPE         PIC X(1).
               88  REC-HEADER   VALUE 'H'.
               88  REC-DETAIL   VALUE 'D'.
           05  RAW-PAYLOAD      PIC X(16).
           05  HEADER-DATA REDEFINES RAW-PAYLOAD.
               10  BATCH-ID     PIC X(6).
               10  BATCH-DATE   PIC 9(8).
               10  FILLER       PIC X(2).
           05  DETAIL-DATA REDEFINES RAW-PAYLOAD.
               10  TX-DATE      PIC 9(8).
               10  TX-DATE-PARTS REDEFINES TX-DATE.
                   15  TX-YEAR  PIC 9(4).
                   15  TX-MONTH PIC 9(2).
                       88  Q4-MONTH VALUE 10 THRU 12.
                   15  TX-DAY   PIC 9(2).
               10  TX-KIND      PIC X(1).
                   88  TX-CREDIT VALUE 'C'.
                   88  TX-DEBIT  VALUE 'D'.
               10  TX-AMOUNT    PIC 9(5)V99.

       01  WS-COUNTERS.
           05  WS-IDX           PIC S9(4) COMP VALUE 0.
           05  WS-COUNT         PIC S9(4) COMP VALUE 6.
           05  WS-OK-COUNT      PIC 9(3) VALUE 0.
           05  WS-SKIP-COUNT    PIC 9(3) VALUE 0.
           05  WS-Q4-COUNT      PIC 9(3) VALUE 0.

       01  WS-TOTALS.
           05  WS-BALANCE       PIC S9(7)V99 COMP-3 VALUE 0.
           05  WS-DEBIT-NET     PIC S9(5)V99 COMP-3 VALUE 0.
           05  WS-FEE           PIC S9(5)V99 COMP-3 VALUE 0.
           05  WS-TOTAL-FEES    PIC S9(7)V99 COMP-3 VALUE 0.
           05  WS-SMALL-CAP     PIC S9(3)V99 VALUE 0.
           05  WS-OVERFLOW      PIC X(1) VALUE 'N'.
               88  OVERFLOW-HIT VALUE 'Y'.

       01  WS-BATCH-LABEL       PIC X(6) VALUE SPACES.
       01  WS-LAST-PREFIX       PIC X(10) VALUE SPACES.

       PROCEDURE DIVISION.
       0000-MAIN.
           PERFORM 1000-LOAD-DATA
           PERFORM 2000-PROCESS-ALL
           GO TO 3000-SUMMARY.

       1000-LOAD-DATA.
           MOVE "HBCH00120261220  " TO TX-ENTRY(1)
           MOVE "D20261201C0012550" TO TX-ENTRY(2)
           MOVE "D20260702D0004025" TO TX-ENTRY(3)
           MOVE "X99999999?0000000" TO TX-ENTRY(4)
           MOVE "D20261203C0095075" TO TX-ENTRY(5)
           MOVE "D20261204Z0001000" TO TX-ENTRY(6).

       2000-PROCESS-ALL.
           PERFORM 2100-PROCESS-TX THRU 2100-PROCESS-TX-EXIT
               VARYING WS-IDX FROM 1 BY 1
               UNTIL WS-IDX > WS-COUNT.

       2100-PROCESS-TX.
           MOVE TX-ENTRY(WS-IDX) TO TX-RECORD
           IF REC-HEADER
               MOVE BATCH-ID TO WS-BATCH-LABEL
               GO TO 2100-PROCESS-TX-EXIT
           END-IF
           IF NOT REC-DETAIL
               ADD 1 TO WS-SKIP-COUNT
               GO TO 2100-PROCESS-TX-EXIT
           END-IF
           IF Q4-MONTH
               ADD 1 TO WS-Q4-COUNT
           END-IF
           MOVE TX-RECORD TO WS-LAST-PREFIX
           EVALUATE TRUE
               WHEN TX-CREDIT
                   ADD TX-AMOUNT TO WS-BALANCE
                   COMPUTE WS-FEE ROUNDED = TX-AMOUNT * 0.035
                   ADD WS-FEE TO WS-TOTAL-FEES
                   ADD TX-AMOUNT TO WS-SMALL-CAP
                       ON SIZE ERROR
                           SET OVERFLOW-HIT TO TRUE
                   END-ADD
                   ADD 1 TO WS-OK-COUNT
               WHEN TX-DEBIT
                   SUBTRACT TX-AMOUNT FROM WS-BALANCE
                   SUBTRACT TX-AMOUNT FROM WS-DEBIT-NET
                   ADD 1 TO WS-OK-COUNT
               WHEN OTHER
                   ADD 1 TO WS-SKIP-COUNT
           END-EVALUATE.

       2100-PROCESS-TX-EXIT.
           EXIT.

       3000-SUMMARY.
           DISPLAY "BATCH=" WS-BATCH-LABEL
           DISPLAY "OK=" WS-OK-COUNT " SKIP=" WS-SKIP-COUNT
               " Q4=" WS-Q4-COUNT
           DISPLAY "BAL=" WS-BALANCE " DEB=" WS-DEBIT-NET
           DISPLAY "FEES=" WS-TOTAL-FEES
           DISPLAY "CAP=" WS-SMALL-CAP " OVF=" WS-OVERFLOW.

       3100-SUMMARY-FOOTER.
           DISPLAY "LAST=" WS-LAST-PREFIX
           STOP RUN.
