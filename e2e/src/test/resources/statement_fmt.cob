       IDENTIFICATION DIVISION.
       PROGRAM-ID. STATEMENT-FMT.

       DATA DIVISION.
       WORKING-STORAGE SECTION.
       01  WS-NUMS.
           05  WS-PRICE         PIC S9(5)V99 COMP-3 VALUE 123.45.
           05  WS-QTY           PIC 9(3) VALUE 10.
           05  WS-EXT           PIC S9(7)V99 COMP-3 VALUE 0.
           05  WS-NEG           PIC S9(5)V99 COMP-3 VALUE -123.45.
           05  WS-SMALL-NEG     PIC S9(5)V99 COMP-3 VALUE -0.50.
           05  WS-ZERO          PIC S9(5)V99 COMP-3 VALUE 0.
           05  WS-DIVIDEND      PIC 9(4) VALUE 100.
           05  WS-DIVISOR       PIC 9(2) VALUE 7.
           05  WS-QUOT          PIC 9(4) VALUE 0.
           05  WS-REM           PIC 9(4) VALUE 0.
           05  WS-SUM           PIC 9(5) VALUE 0.
           05  WS-DIFF          PIC S9(5) VALUE 0.
           05  WS-DIV-ERR       PIC X(1) VALUE 'N'.
           05  WS-DATE-NUM      PIC 9(8) VALUE 12202026.

       01  WS-EDITED.
           05  ED-Z-POS         PIC ZZZ,ZZ9.99-.
           05  ED-Z-NEG         PIC ZZZ,ZZ9.99-.
           05  ED-Z-ZERO        PIC ZZZ,ZZ9.99-.
           05  ED-FLOAT-NEG     PIC ---,--9.99.
           05  ED-FLOAT-SM      PIC ---,--9.99.
           05  ED-FLOAT-POS     PIC ---,--9.99.
           05  ED-PLUS-POS      PIC +++,++9.99.
           05  ED-PLUS-NEG      PIC +++,++9.99.
           05  ED-DOLLAR-CR     PIC $$$,$$9.99CR.
           05  ED-DOLLAR-POS    PIC $$$,$$9.99CR.
           05  ED-STAR          PIC ***,**9.99.
           05  ED-BLANK-Z       PIC ZZZ,ZZ9.99 BLANK WHEN ZERO.
           05  ED-BLANK-NZ      PIC ZZZ,ZZ9.99 BLANK WHEN ZERO.
           05  ED-DATE          PIC 99/99/9999.

       01  WS-INIT-REC.
           05  IR-CODE          PIC X(4) VALUE "KEEP".
           05  FILLER           PIC X(2) VALUE "::".
           05  IR-AMT           PIC 9(4) VALUE 9876.

       PROCEDURE DIVISION.
       0000-MAIN.
           MULTIPLY WS-PRICE BY WS-QTY GIVING WS-EXT ROUNDED
           ADD WS-DIVIDEND TO WS-DIVISOR GIVING WS-SUM
           SUBTRACT WS-DIVIDEND FROM WS-DIVISOR GIVING WS-DIFF
           DIVIDE WS-DIVIDEND BY WS-DIVISOR
               GIVING WS-QUOT REMAINDER WS-REM
           DIVIDE WS-DIVIDEND BY 0 GIVING WS-QUOT
               ON SIZE ERROR
                   MOVE "Y" TO WS-DIV-ERR
           END-DIVIDE

           MOVE WS-EXT TO ED-Z-POS
           MOVE WS-NEG TO ED-Z-NEG
           MOVE WS-ZERO TO ED-Z-ZERO
           MOVE WS-NEG TO ED-FLOAT-NEG
           MOVE WS-SMALL-NEG TO ED-FLOAT-SM
           MOVE WS-PRICE TO ED-FLOAT-POS
           MOVE WS-PRICE TO ED-PLUS-POS
           MOVE WS-NEG TO ED-PLUS-NEG
           MOVE WS-NEG TO ED-DOLLAR-CR
           MOVE WS-PRICE TO ED-DOLLAR-POS
           MOVE WS-PRICE TO ED-STAR
           MOVE WS-ZERO TO ED-BLANK-Z
           MOVE WS-PRICE TO ED-BLANK-NZ
           MOVE WS-DATE-NUM TO ED-DATE

           INITIALIZE WS-INIT-REC

           DISPLAY "EXT=" WS-EXT " SUM=" WS-SUM " DIFF=" WS-DIFF
           DISPLAY "Q=" WS-QUOT " R=" WS-REM " ERR=" WS-DIV-ERR
           DISPLAY "ZPOS=[" ED-Z-POS "]"
           DISPLAY "ZNEG=[" ED-Z-NEG "]"
           DISPLAY "ZZER=[" ED-Z-ZERO "]"
           DISPLAY "FNEG=[" ED-FLOAT-NEG "]"
           DISPLAY "FSM =[" ED-FLOAT-SM "]"
           DISPLAY "FPOS=[" ED-FLOAT-POS "]"
           DISPLAY "PPOS=[" ED-PLUS-POS "]"
           DISPLAY "PNEG=[" ED-PLUS-NEG "]"
           DISPLAY "DCR =[" ED-DOLLAR-CR "]"
           DISPLAY "DPOS=[" ED-DOLLAR-POS "]"
           DISPLAY "STAR=[" ED-STAR "]"
           DISPLAY "BLZ =[" ED-BLANK-Z "]"
           DISPLAY "BLNZ=[" ED-BLANK-NZ "]"
           DISPLAY "DATE=[" ED-DATE "]"
           DISPLAY "INIT=[" WS-INIT-REC "]"
           STOP RUN.
