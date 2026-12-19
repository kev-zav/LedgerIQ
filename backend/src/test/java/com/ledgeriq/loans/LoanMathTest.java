package com.ledgeriq.loans;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoanMathTest {

    // The four CRI loan groups as of 12/18/2026.
    static final List<LoanMath.Loan> CRI = List.of(
            new LoanMath.Loan(1, bd("3625.00"), bd("17.85"), bd("0.0450"), bd("50.00")),   // AA
            new LoanMath.Loan(2, bd("5500.00"), bd("33.30"), bd("0.0553"), bd("62.54")),   // AB
            new LoanMath.Loan(3, bd("2000.00"), bd("243.96"), bd("0.0553"), bd("27.92")),  // AC
            new LoanMath.Loan(4, bd("5500.00"), bd("32.46"), bd("0.0539"), bd("50.00")));  // AD

    @Test
    void dailyInterestMatchesServicer() {
        // Servicer shows $0.45, $0.83, $0.30, $0.81 per day, $2.39 total.
        assertEquals("0.45", round2(LoanMath.dailyInterest(bd("3625.00"), bd("0.0450"))));
        assertEquals("0.83", round2(LoanMath.dailyInterest(bd("5500.00"), bd("0.0553"))));
        assertEquals("0.30", round2(LoanMath.dailyInterest(bd("2000.00"), bd("0.0553"))));
        assertEquals("0.81", round2(LoanMath.dailyInterest(bd("5500.00"), bd("0.0539"))));
        // The servicer's "total daily interest" is the sum of the per-loan figures rounded to cents
        // (exact sum is 2.3954...).
        BigDecimal total = CRI.stream()
                .map(l -> LoanMath.dailyInterest(l.principal(), l.effectiveRate()).setScale(2, java.math.RoundingMode.HALF_UP))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals("2.39", total.toPlainString());
    }

    @Test
    void balancesAddUpToServicerTotal() {
        BigDecimal total = CRI.stream().map(LoanMath.Loan::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, bd("16952.57").compareTo(total));
    }

    @Test
    void accrueProducesOneRowPerDay() {
        var rows = LoanMath.accrue(CRI.get(0), LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 26));
        assertEquals(8, rows.size());
        assertEquals(LocalDate.of(2026, 12, 19), rows.get(0).date());
        assertEquals(LocalDate.of(2026, 12, 26), rows.get(7).date());
    }

    @Test
    void paymentSplitsByBilledAmountInterestFirst() {
        var splits = LoanMath.allocatePayment(CRI, bd("190.46"));
        assertEquals(4, splits.size());
        BigDecimal sum = splits.stream().map(LoanMath.PaymentSplit::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, bd("190.46").compareTo(sum));
        // AA billed $50: all $17.85 interest paid first, rest to principal.
        assertEquals(0, bd("17.85").compareTo(splits.get(0).toInterest()));
        assertEquals(0, bd("32.15").compareTo(splits.get(0).toPrincipal()));
        // AC billed $27.92 but has $243.96 of interest: the whole share goes to interest.
        assertEquals(0, bd("27.92").compareTo(splits.get(2).toInterest()));
        assertEquals(0, BigDecimal.ZERO.compareTo(splits.get(2).toPrincipal()));
    }

    @Test
    void overpaymentOnPaidOffLoanFlowsToHighestRate() {
        var loans = List.of(
                new LoanMath.Loan(1, bd("10.00"), bd("0"), bd("0.04"), bd("50.00")),
                new LoanMath.Loan(2, bd("1000.00"), bd("0"), bd("0.06"), bd("50.00")));
        var splits = LoanMath.allocatePayment(loans, bd("100.00"));
        assertEquals(0, bd("10.00").compareTo(splits.get(0).toPrincipal()));
        assertEquals(0, bd("90.00").compareTo(splits.get(1).toPrincipal()));
    }

    @Test
    void extraPaymentShortensPayoffAndCutsInterest() {
        LocalDate start = LocalDate.of(2027, 1, 1);
        var base = LoanMath.project(CRI, BigDecimal.ZERO, start);
        var extra = LoanMath.project(CRI, bd("100"), start);
        assertTrue(base.months() > 60, "standard payments take years: " + base.months());
        assertTrue(base.months() < 200, "but they do finish: " + base.months());
        assertTrue(extra.months() < base.months());
        assertTrue(extra.totalInterest().compareTo(base.totalInterest()) < 0);
        assertEquals(0, BigDecimal.ZERO.compareTo(extra.balanceByMonth().get(extra.balanceByMonth().size() - 1)));
    }

    static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    static String round2(BigDecimal b) {
        return b.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }
}
