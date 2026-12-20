       01  ACCT-RECORD.
           05  ACCT-ID          PIC X(6).
           05  ACCT-BAL         PIC S9(7)V99 COMP-3.
           05  ACCT-STATUS      PIC X(1).
               88  ACCT-ACTIVE  VALUE 'A'.
               88  ACCT-FROZEN  VALUE 'F'.
