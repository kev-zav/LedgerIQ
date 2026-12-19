package com.ledgeriq.planning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanningMathTest {

    @Test
    void merchantKeyStripsNoise() {
        assertEquals("spotify usa", PlanningMath.merchantKey(null, "SPOTIFY USA 8774-2234"));
        assertEquals("netflix", PlanningMath.merchantKey("Netflix", "NETFLIX.COM 866"));
    }

    @Test
    void detectsBiweeklyPaycheckAndMonthlyBill() {
        List<PlanningMath.Txn> t = new ArrayList<>();
        LocalDate wed = LocalDate.of(2026, 10, 7);
        for (int i = 0; i < 6; i++) {
            t.add(new PlanningMath.Txn(1, wed.plusWeeks(2L * i), new BigDecimal("1742.10"), "acme payroll", "ACME PAYROLL"));
        }
        for (int i = 0; i < 4; i++) {
            t.add(new PlanningMath.Txn(1, LocalDate.of(2026, 9 + i, 26), new BigDecimal("-190.46"), "dept education", "DEPT EDUCATION"));
        }
        t.add(new PlanningMath.Txn(1, LocalDate.of(2026, 11, 2), new BigDecimal("-23.10"), "shell", "SHELL"));
        var series = PlanningMath.detectRecurring(t);
        assertEquals(2, series.size());
        var pay = series.stream().filter(PlanningMath.Series::income).findFirst().orElseThrow();
        assertEquals(PlanningMath.Frequency.BIWEEKLY, pay.frequency());
        assertEquals(wed.plusWeeks(12), pay.nextExpected());
        var loan = series.stream().filter(s -> !s.income()).findFirst().orElseThrow();
        assertEquals(PlanningMath.Frequency.MONTHLY, loan.frequency());
        assertEquals(LocalDate.of(2027, 1, 26), loan.nextExpected());
    }

    @Test
    void irregularMerchantIsNotRecurring() {
        List<PlanningMath.Txn> t = List.of(
                new PlanningMath.Txn(1, LocalDate.of(2026, 1, 1), new BigDecimal("-10"), "cafe", "CAFE"),
                new PlanningMath.Txn(1, LocalDate.of(2026, 1, 3), new BigDecimal("-50"), "cafe", "CAFE"),
                new PlanningMath.Txn(1, LocalDate.of(2026, 2, 19), new BigDecimal("-7"), "cafe", "CAFE"));
        assertTrue(PlanningMath.detectRecurring(t).isEmpty());
    }

    @Test
    void forecastFindsLowPoint() {
        LocalDate d = LocalDate.of(2026, 12, 19);
        var f = PlanningMath.forecast(new BigDecimal("300.00"), d, 30, List.of(
                new PlanningMath.Event(d.plusDays(4), new BigDecimal("1742.10"), "Paycheck"),
                new PlanningMath.Event(d.plusDays(7), new BigDecimal("-190.46"), "Student loans"),
                new PlanningMath.Event(d.plusDays(2), new BigDecimal("-280.00"), "Sapphire"),
                new PlanningMath.Event(d.plusDays(40), new BigDecimal("-999"), "out of range")));
        assertEquals(30, f.points().size());
        assertEquals(3, f.events().size());
        assertEquals(0, new BigDecimal("20.00").compareTo(f.low().balance()));
        assertEquals(d.plusDays(2), f.low().date());
    }

    @Test
    void dueDateClampsToShortMonths() {
        assertEquals(LocalDate.of(2026, 12, 26), PlanningMath.nextDueDate(26, LocalDate.of(2026, 12, 19)));
        assertEquals(LocalDate.of(2027, 1, 26), PlanningMath.nextDueDate(26, LocalDate.of(2026, 12, 27)));
        assertEquals(LocalDate.of(2027, 2, 28), PlanningMath.nextDueDate(31, LocalDate.of(2027, 2, 1)));
    }

    @Test
    void mirrorPatternAndReconciliation() {
        assertTrue(PlanningMath.mirrorMatches("apple savings", "APPLE GS SAVINGS TRANSFER"));
        assertFalse(PlanningMath.mirrorMatches("apple savings", "APPLE.COM/BILL"));
        var imported = List.of(
                new PlanningMath.Dated(100, LocalDate.of(2026, 12, 3), new BigDecimal("500.00")),
                new PlanningMath.Dated(101, LocalDate.of(2026, 12, 31), new BigDecimal("21.37")));
        var mirrors = List.of(
                new PlanningMath.Dated(1, LocalDate.of(2026, 12, 1), new BigDecimal("500.00")),
                new PlanningMath.Dated(2, LocalDate.of(2026, 12, 20), new BigDecimal("500.00")));
        var m = PlanningMath.matchMirrors(imported, mirrors);
        assertEquals(1, m.size());
        assertEquals(Long.valueOf(1L), m.get(100L));
    }
}
