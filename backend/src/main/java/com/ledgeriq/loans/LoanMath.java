package com.ledgeriq.loans;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Federal student loan math. Pure functions, no Spring.
 *
 * Federal Direct loans accrue simple daily interest: principal x effective rate / 365.
 * Payments go to unpaid interest first, then principal.
 */
public final class LoanMath {

    public static final int SCALE = 4;
    private static final BigDecimal DAYS_PER_YEAR = BigDecimal.valueOf(365);

    private LoanMath() {}

    /** Snapshot of one loan used by the calculations. Rates are decimals (0.0453 = 4.53%). */
    public record Loan(long id, BigDecimal principal, BigDecimal unpaidInterest,
                       BigDecimal effectiveRate, BigDecimal monthlyPayment) {
        public BigDecimal balance() {
            return principal.add(unpaidInterest);
        }
    }

    public record DailyAccrual(LocalDate date, BigDecimal amount) {}

    public record PaymentSplit(long loanId, BigDecimal toInterest, BigDecimal toPrincipal) {
        public BigDecimal total() {
            return toInterest.add(toPrincipal);
        }
    }

    public record Projection(int months, BigDecimal totalInterest, LocalDate payoffDate,
                             List<BigDecimal> balanceByMonth) {}

    /** One day of interest on the given principal. */
    public static BigDecimal dailyInterest(BigDecimal principal, BigDecimal effectiveRate) {
        return principal.multiply(effectiveRate).divide(DAYS_PER_YEAR, SCALE, RoundingMode.HALF_UP);
    }

    /** Daily accrual rows for every day after {@code accruedThrough} up to and including {@code upTo}. */
    public static List<DailyAccrual> accrue(Loan loan, LocalDate accruedThrough, LocalDate upTo) {
        List<DailyAccrual> out = new ArrayList<>();
        BigDecimal perDay = dailyInterest(loan.principal(), loan.effectiveRate());
        for (LocalDate d = accruedThrough.plusDays(1); !d.isAfter(upTo); d = d.plusDays(1)) {
            out.add(new DailyAccrual(d, perDay));
        }
        return out;
    }

    /**
     * Splits one payment across loans the way the servicer bills them: each loan gets a share
     * proportional to its monthly payment, applied to interest first and then principal.
     * Anything a paid-off loan can't absorb goes to the remaining loans, highest rate first.
     */
    public static List<PaymentSplit> allocatePayment(List<Loan> loans, BigDecimal payment) {
        if (payment.signum() <= 0 || loans.isEmpty()) {
            return List.of();
        }
        BigDecimal totalMonthly = loans.stream().map(Loan::monthlyPayment).reduce(BigDecimal.ZERO, BigDecimal::add);
        int n = loans.size();
        BigDecimal[] share = new BigDecimal[n];
        BigDecimal assigned = BigDecimal.ZERO;
        for (int i = 0; i < n; i++) {
            if (i == n - 1) {
                share[i] = payment.subtract(assigned);
            } else if (totalMonthly.signum() == 0) {
                share[i] = payment.divide(BigDecimal.valueOf(n), SCALE, RoundingMode.DOWN);
                assigned = assigned.add(share[i]);
            } else {
                share[i] = payment.multiply(loans.get(i).monthlyPayment())
                        .divide(totalMonthly, SCALE, RoundingMode.DOWN);
                assigned = assigned.add(share[i]);
            }
        }

        BigDecimal[] toInterest = new BigDecimal[n];
        BigDecimal[] toPrincipal = new BigDecimal[n];
        BigDecimal leftover = BigDecimal.ZERO;
        for (int i = 0; i < n; i++) {
            Loan l = loans.get(i);
            BigDecimal s = share[i];
            BigDecimal interest = s.min(l.unpaidInterest());
            BigDecimal principal = s.subtract(interest).min(l.principal());
            toInterest[i] = interest;
            toPrincipal[i] = principal;
            leftover = leftover.add(s.subtract(interest).subtract(principal));
        }

        if (leftover.signum() > 0) {
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < n; i++) order.add(i);
            order.sort(Comparator.comparing((Integer i) -> loans.get(i).effectiveRate()).reversed());
            for (int i : order) {
                if (leftover.signum() <= 0) break;
                Loan l = loans.get(i);
                BigDecimal interestRoom = l.unpaidInterest().subtract(toInterest[i]);
                BigDecimal addI = leftover.min(interestRoom);
                toInterest[i] = toInterest[i].add(addI);
                leftover = leftover.subtract(addI);
                BigDecimal principalRoom = l.principal().subtract(toPrincipal[i]);
                BigDecimal addP = leftover.min(principalRoom);
                toPrincipal[i] = toPrincipal[i].add(addP);
                leftover = leftover.subtract(addP);
            }
        }

        List<PaymentSplit> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new PaymentSplit(loans.get(i).id(), toInterest[i], toPrincipal[i]));
        }
        return out;
    }

    /**
     * Month-by-month payoff projection. Each month every loan receives its regular payment;
     * the extra amount, plus the payments of loans already paid off, goes to the highest-rate loan.
     * Interest per month is approximated as balance-of-principal x rate x days-in-month / 365.
     */
    public static Projection project(List<Loan> loans, BigDecimal extraPerMonth, LocalDate start) {
        int n = loans.size();
        BigDecimal[] principal = new BigDecimal[n];
        BigDecimal[] interest = new BigDecimal[n];
        for (int i = 0; i < n; i++) {
            principal[i] = loans.get(i).principal();
            interest[i] = loans.get(i).unpaidInterest();
        }
        BigDecimal budget = loans.stream().map(Loan::monthlyPayment).reduce(BigDecimal.ZERO, BigDecimal::add)
                .add(extraPerMonth.max(BigDecimal.ZERO));
        List<Integer> byRate = new ArrayList<>();
        for (int i = 0; i < n; i++) byRate.add(i);
        byRate.sort(Comparator.comparing((Integer i) -> loans.get(i).effectiveRate()).reversed());

        BigDecimal totalInterest = BigDecimal.ZERO;
        List<BigDecimal> balances = new ArrayList<>();
        balances.add(sum(principal).add(sum(interest)).setScale(2, RoundingMode.HALF_UP));
        LocalDate month = start;
        int months = 0;
        while (sum(principal).add(sum(interest)).compareTo(new BigDecimal("0.005")) > 0 && months < 600) {
            int days = month.lengthOfMonth();
            for (int i = 0; i < n; i++) {
                BigDecimal accrued = principal[i].multiply(loans.get(i).effectiveRate())
                        .multiply(BigDecimal.valueOf(days)).divide(DAYS_PER_YEAR, SCALE, RoundingMode.HALF_UP);
                interest[i] = interest[i].add(accrued);
                totalInterest = totalInterest.add(accrued);
            }
            BigDecimal remaining = budget;
            for (int i = 0; i < n; i++) {
                BigDecimal pay = loans.get(i).monthlyPayment().min(principal[i].add(interest[i])).min(remaining);
                remaining = remaining.subtract(pay);
                BigDecimal[] r = apply(principal[i], interest[i], pay);
                principal[i] = r[0];
                interest[i] = r[1];
            }
            for (int i : byRate) {
                if (remaining.signum() <= 0) break;
                BigDecimal pay = remaining.min(principal[i].add(interest[i]));
                remaining = remaining.subtract(pay);
                BigDecimal[] r = apply(principal[i], interest[i], pay);
                principal[i] = r[0];
                interest[i] = r[1];
            }
            months++;
            month = month.plusMonths(1);
            balances.add(sum(principal).add(sum(interest)).setScale(2, RoundingMode.HALF_UP));
            if (budget.signum() == 0) break;
        }
        return new Projection(months, totalInterest.setScale(2, RoundingMode.HALF_UP),
                start.plusMonths(Math.max(months - 1, 0)), balances);
    }

    private static BigDecimal[] apply(BigDecimal principal, BigDecimal interest, BigDecimal pay) {
        BigDecimal toI = pay.min(interest);
        BigDecimal toP = pay.subtract(toI);
        return new BigDecimal[] {principal.subtract(toP), interest.subtract(toI)};
    }

    private static BigDecimal sum(BigDecimal[] xs) {
        BigDecimal s = BigDecimal.ZERO;
        for (BigDecimal x : xs) s = s.add(x);
        return s;
    }
}
