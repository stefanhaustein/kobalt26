       IDENTIFICATION DIVISION.
       PROGRAM-ID. MULTI-OPS-2D.

       DATA DIVISION.
       WORKING-STORAGE SECTION.
       01  RATE-GRID.
           05  REGION-ROW OCCURS 2 TIMES INDEXED BY R-IDX.
               10  TIER-CELL    PIC 9(3) OCCURS 3 TIMES INDEXED BY T-IDX.

       01  WS-NUMS.
           05  WS-A             PIC 9(3)V99 VALUE 1.25.
           05  WS-B             PIC 9(3)V99 VALUE 2.30.
           05  WS-C             PIC 9(3)V9 VALUE 10.0.
           05  WS-D             PIC 9(3)V9 VALUE 10.0.
           05  WS-M1            PIC 9(3) VALUE 10.
           05  WS-M2            PIC 9(3) VALUE 25.
           05  WS-Q1            PIC 9(2) VALUE 0.
           05  WS-Q2            PIC 9(2) VALUE 0.
           05  WS-OK-CNT        PIC 9(2) VALUE 0.
           05  WS-ERR-CNT       PIC 9(2) VALUE 0.

       PROCEDURE DIVISION.
       0000-MAIN.
           SET R-IDX T-IDX TO 1
           MOVE 101 TO TIER-CELL(1, 1)
           MOVE 102 TO TIER-CELL(1, 2)
           MOVE 103 TO TIER-CELL(1, 3)
           MOVE 201 TO TIER-CELL(2, 1)
           MOVE 202 TO TIER-CELL(2, 2)
           MOVE 203 TO TIER-CELL(2, 3)
           DISPLAY "G=" TIER-CELL(R-IDX, T-IDX)
               "," TIER-CELL(R-IDX + 1, T-IDX + 2)

           ADD WS-A WS-B TO WS-C ROUNDED WS-D
           DISPLAY "C=" WS-C " D=" WS-D

           MULTIPLY 2 BY WS-M1 WS-M2
           DISPLAY "M=" WS-M1 "," WS-M2

           SUBTRACT 5 3 FROM 50 GIVING WS-Q1 WS-Q2
           DISPLAY "S=" WS-Q1 "," WS-Q2

           DIVIDE 10 BY 2 GIVING WS-Q1
               ON SIZE ERROR
                   ADD 1 TO WS-ERR-CNT
               NOT ON SIZE ERROR
                   ADD 1 TO WS-OK-CNT
           END-DIVIDE
           DIVIDE 10 BY 0 GIVING WS-Q1
               ON SIZE ERROR
                   ADD 1 TO WS-ERR-CNT
               NOT ON SIZE ERROR
                   ADD 1 TO WS-OK-CNT
           END-DIVIDE
           DISPLAY "Q1=" WS-Q1 " OK=" WS-OK-CNT " ERR=" WS-ERR-CNT
           STOP RUN.
