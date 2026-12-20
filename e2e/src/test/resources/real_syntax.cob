       IDENTIFICATION DIVISION.
       PROGRAM-ID. REAL-SYNTAX.

       ENVIRONMENT DIVISION.
       INPUT-OUTPUT SECTION.
       FILE-CONTROL.
           SELECT RPT-FILE ASSIGN TO "real_rpt.dat"
               ORGANIZATION IS LINE SEQUENTIAL.

       DATA DIVISION.
       FILE SECTION.
       FD  RPT-FILE.
       01  RPT-REC              PIC X(40).

       WORKING-STORAGE SECTION.
       01  WS-DATA.
           05  WS-BANNER        PIC X(30) VALUE "HELLO FROM A CONTINUED
      -        " COBOL LINE".
           05  WS-FRAC          PIC S9(2)V999 COMPUTATIONAL-3
                                VALUE .125.
           05  WS-COUNT         PIC S9(4) COMPUTATIONAL VALUE 0.
           05  WS-SCORE         PIC S9(4) VALUE 0.
           05  WS-QUOTED        PIC X(3) VALUE SPACES.

       PROCEDURE DIVISION.
       MAIN-SEC SECTION.
       0000-START.
           OPEN OUTPUT RPT-FILE
           MOVE -5 TO WS-SCORE
           ADD +12 TO WS-SCORE
           IF WS-SCORE IS GREATER THAN OR EQUAL TO 7
               AND WS-SCORE IS NOT EQUAL TO 0
               PERFORM 1000-BUMP 3 TIMES
           END-IF
           IF WS-FRAC LESS THAN 1
               MOVE QUOTE TO WS-QUOTED
           END-IF
           MOVE WS-BANNER TO RPT-REC
           WRITE RPT-REC AFTER ADVANCING 1 LINE
           CLOSE RPT-FILE
           DISPLAY "SCORE=" WS-SCORE " CNT=" WS-COUNT
               " FRAC=" WS-FRAC " Q=[" WS-QUOTED "]"
           STOP RUN.

       1000-BUMP.
           ADD 1 TO WS-COUNT.
