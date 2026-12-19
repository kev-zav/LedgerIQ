package com.ledgeriq.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class CsvParserTest {

    @Test
    void appleCardExportPurchasesBecomeOutflows() {
        String csv = "Transaction Date,Clearing Date,Description,Merchant,Category,Type,Amount (USD),Purchased By\n"
                + "12/03/2026,12/04/2026,\"TRADER JOE'S #123, CHICAGO\",Trader Joe's,Grocery,Purchase,54.21,Kevin\n"
                + "12/10/2026,12/10/2026,ACH DEPOSIT INTERNET TRANSFER,Payment,Payment,Payment,-200.00,Kevin\n";
        var r = CsvParser.parse(csv, CsvParser.AccountKind.CREDIT);
        assertEquals(2, r.rows().size());
        assertEquals(LocalDate.of(2026, 12, 3), r.rows().get(0).date());
        assertEquals("TRADER JOE'S #123, CHICAGO", r.rows().get(0).description());
        assertEquals(0, new BigDecimal("-54.21").compareTo(r.rows().get(0).amount()));
        assertEquals(0, new BigDecimal("200.00").compareTo(r.rows().get(1).amount()));
    }

    @Test
    void savingsExportUsesTypeColumn() {
        String csv = "Transaction Date,Posted Date,Activity,Description,Type,Amount\r\n"
                + "2026-12-01,2026-12-01,Deposit,Transfer from Wintrust,Deposit,500.00\r\n"
                + "2026-12-15,2026-12-15,Withdrawal,Transfer to Wintrust,Withdrawal,120.00\r\n"
                + "2026-12-31,2026-12-31,Interest,Interest Paid,Interest,21.37\r\n";
        var r = CsvParser.parse(csv, CsvParser.AccountKind.DEPOSITORY);
        assertEquals(3, r.rows().size());
        assertEquals(0, new BigDecimal("500.00").compareTo(r.rows().get(0).amount()));
        assertEquals(0, new BigDecimal("-120.00").compareTo(r.rows().get(1).amount()));
        assertEquals(0, new BigDecimal("21.37").compareTo(r.rows().get(2).amount()));
    }

    @Test
    void amountsWithSymbolsAndParentheses() {
        assertEquals(0, new BigDecimal("-1234.50").compareTo(CsvParser.parseAmount("($1,234.50)")));
        assertEquals(0, new BigDecimal("-9.99").compareTo(CsvParser.parseAmount("-$9.99")));
    }

    @Test
    void identicalRowsGetDistinctIds() {
        String csv = "Date,Description,Amount\n12/01/2026,COFFEE,-4.00\n12/01/2026,COFFEE,-4.00\n";
        var r = CsvParser.parse(csv, CsvParser.AccountKind.DEPOSITORY);
        assertEquals(2, r.rows().size());
        assertNotEquals(CsvParser.externalId(r.rows().get(0)), CsvParser.externalId(r.rows().get(1)));
        // Re-importing the same file produces the same ids, so it is skipped as duplicates.
        var again = CsvParser.parse(csv, CsvParser.AccountKind.DEPOSITORY);
        assertEquals(CsvParser.externalId(r.rows().get(1)), CsvParser.externalId(again.rows().get(1)));
    }

    @Test
    void missingColumnsGiveAWarning() {
        var r = CsvParser.parse("Foo,Bar\n1,2\n", CsvParser.AccountKind.DEPOSITORY);
        assertTrue(r.rows().isEmpty());
        assertEquals(1, r.warnings().size());
    }
}
