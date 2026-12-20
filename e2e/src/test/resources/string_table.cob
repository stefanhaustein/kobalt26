       IDENTIFICATION DIVISION.
       PROGRAM-ID. STRING-TABLE.

       DATA DIVISION.
       WORKING-STORAGE SECTION.
       01  WS-SLICE             PIC X(8) VALUE "ABCDEFGH".
       01  WS-SUB               PIC X(4) VALUE SPACES.
       01  WS-FIRST             PIC X(8) VALUE "ADA     ".
       01  WS-LAST              PIC X(10) VALUE "LOVELACE  ".
       01  WS-JOINED            PIC X(16) VALUE SPACES.
       01  WS-SHORT             PIC X(5) VALUE SPACES.
       01  WS-PTR               PIC 9(2) VALUE 1.
       01  WS-OVF               PIC X(1) VALUE "N".

       01  WS-CSV               PIC X(16) VALUE "ONE,TWO;THREE   ".
       01  WS-P1                PIC X(5) VALUE SPACES.
       01  WS-P2                PIC X(5) VALUE SPACES.
       01  WS-P3                PIC X(5) VALUE SPACES.
       01  WS-TALLY             PIC 9(2) VALUE 0.

       01  WS-INSP              PIC X(12) VALUE "00a-b-c:ab--".
       01  WS-LEAD-ZERO         PIC 9(2) VALUE 0.
       01  WS-DASH-CNT          PIC 9(2) VALUE 0.

       01  CODE-TABLE.
           05  CODE-ENTRY OCCURS 4 TIMES INDEXED BY C-IDX.
               10  CE-KEY       PIC X(3).
               10  CE-NAME      PIC X(8).

       01  WS-LOOKUP            PIC X(3) VALUE SPACES.
       01  WS-FOUND             PIC X(8) VALUE SPACES.

       PROCEDURE DIVISION.
       0000-MAIN.
           MOVE WS-SLICE(3:4) TO WS-SUB
           MOVE "99" TO WS-SLICE(3:2)
           DISPLAY "SL=" WS-SUB "|" WS-SLICE "|" WS-SLICE(5:)

           STRING WS-FIRST DELIMITED BY SPACE
                  "-" DELIMITED BY SIZE
                  WS-LAST DELIMITED BY SPACE
               INTO WS-JOINED
               WITH POINTER WS-PTR
           END-STRING
           DISPLAY "STR=[" WS-JOINED "] PTR=" WS-PTR

           STRING WS-LAST DELIMITED BY SPACE
               INTO WS-SHORT
               ON OVERFLOW
                   MOVE "Y" TO WS-OVF
           END-STRING
           DISPLAY "SH=[" WS-SHORT "] OVF=" WS-OVF

           UNSTRING WS-CSV DELIMITED BY "," OR ";"
               INTO WS-P1 WS-P2 WS-P3
               TALLYING IN WS-TALLY
           END-UNSTRING
           DISPLAY "UN=[" WS-P1 "|" WS-P2 "|" WS-P3 "] T=" WS-TALLY

           INSPECT WS-INSP TALLYING WS-LEAD-ZERO FOR LEADING "0"
           INSPECT WS-INSP TALLYING WS-DASH-CNT FOR ALL "-"
           INSPECT WS-INSP REPLACING ALL "-" BY "/"
               BEFORE INITIAL ":"
           INSPECT WS-INSP CONVERTING "abc" TO "XYZ"
               BEFORE INITIAL ":"
           DISPLAY "INS=[" WS-INSP "] Z=" WS-LEAD-ZERO
               " D=" WS-DASH-CNT

           MOVE "USD" TO CE-KEY(1)
           MOVE "DOLLAR" TO CE-NAME(1)
           MOVE "EUR" TO CE-KEY(2)
           MOVE "EURO" TO CE-NAME(2)
           MOVE "GBP" TO CE-KEY(3)
           MOVE "POUND" TO CE-NAME(3)
           MOVE "CHF" TO CE-KEY(4)
           MOVE "FRANC" TO CE-NAME(4)

           MOVE "GBP" TO WS-LOOKUP
           PERFORM 1000-DO-SEARCH
           DISPLAY "S1=[" WS-FOUND "]"

           MOVE "JPY" TO WS-LOOKUP
           PERFORM 1000-DO-SEARCH
           DISPLAY "S2=[" WS-FOUND "]"
           STOP RUN.

       1000-DO-SEARCH.
           SET C-IDX TO 1
           SEARCH CODE-ENTRY
               AT END
                   MOVE "NOTFOUND" TO WS-FOUND
               WHEN CE-KEY(C-IDX) = WS-LOOKUP
                   MOVE CE-NAME(C-IDX) TO WS-FOUND
           END-SEARCH.
