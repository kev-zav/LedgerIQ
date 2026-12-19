package com.ledgeriq.loans;

import com.ledgeriq.accounts.AccountService;
import com.ledgeriq.planning.PlanningMath;
import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LoanService {

    private final JdbcTemplate jdbc;
    private final AccountService accounts;
    private final Clock clock;

    public LoanService(JdbcTemplate jdbc, AccountService accounts, Clock clock) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.clock = clock;
    }

    public record Loan(long id, String servicer, String groupCode, String loanType, BigDecimal regulatoryRate,
                       BigDecimal effectiveRate, BigDecimal principal, BigDecimal unpaidInterest,
                       BigDecimal balance, BigDecimal dailyInterest, BigDecimal monthlyPayment, int dueDay,
                       LocalDate accruedThrough) {}

    public record LoanInput(String servicer, String groupCode, String loanType, BigDecimal regulatoryRate,
                            BigDecimal effectiveRate, BigDecimal principal, BigDecimal unpaidInterest,
                            BigDecimal monthlyPayment, Integer dueDay, LocalDate asOf) {}

    public record Summary(List<Loan> loans, BigDecimal totalBalance, BigDecimal totalPrincipal,
                          BigDecimal totalUnpaidInterest, BigDecimal dailyInterest, BigDecimal monthlyPayment,
                          LocalDate nextDueDate) {}

    private static final RowMapper<Loan> MAPPER = (rs, i) -> {
        BigDecimal p = rs.getBigDecimal("principal");
        BigDecimal ui = rs.getBigDecimal("unpaid_interest");
        BigDecimal eff = rs.getBigDecimal("effective_rate");
        return new Loan(rs.getLong("id"), rs.getString("servicer"), rs.getString("group_code"),
                rs.getString("loan_type"), rs.getBigDecimal("regulatory_rate"), eff, Db.money(p), Db.money(ui),
                Db.money(p.add(ui)), Db.money(LoanMath.dailyInterest(p, eff)), Db.money(rs, "monthly_payment"),
                rs.getInt("due_day"), Db.date(rs, "accrued_through"));
    };

    public List<Loan> list(long userId) {
        return jdbc.query("SELECT * FROM student_loan WHERE user_id = ? ORDER BY servicer, group_code", MAPPER, userId);
    }

    public Summary summary(long userId) {
        List<Loan> loans = list(userId);
        BigDecimal bal = BigDecimal.ZERO, prin = BigDecimal.ZERO, ui = BigDecimal.ZERO, daily = BigDecimal.ZERO,
                monthly = BigDecimal.ZERO;
        LocalDate next = null;
        LocalDate today = LocalDate.now(clock);
        for (Loan l : loans) {
            bal = bal.add(l.balance());
            prin = prin.add(l.principal());
            ui = ui.add(l.unpaidInterest());
            daily = daily.add(l.dailyInterest());
            monthly = monthly.add(l.monthlyPayment());
            LocalDate d = PlanningMath.nextDueDate(l.dueDay(), today);
            if (next == null || d.isBefore(next)) next = d;
        }
        return new Summary(loans, bal, prin, ui, daily, monthly, next);
    }

    /** Creates or replaces one loan group, e.g. CRI "AA". Rates are percentages in, decimals stored. */
    @Transactional
    public Loan upsert(long userId, LoanInput in) {
        if (in.servicer() == null || in.groupCode() == null || in.effectiveRate() == null || in.principal() == null
                || in.monthlyPayment() == null || in.dueDay() == null) {
            throw ApiException.badRequest("Servicer, group, effective rate, principal, monthly payment and due day are required.");
        }
        BigDecimal eff = pctToDecimal(in.effectiveRate());
        BigDecimal reg = pctToDecimal(in.regulatoryRate() == null ? in.effectiveRate() : in.regulatoryRate());
        LocalDate asOf = in.asOf() == null ? LocalDate.now(clock) : in.asOf();

        List<BigDecimal> oldRate = jdbc.queryForList(
                "SELECT effective_rate FROM student_loan WHERE user_id = ? AND servicer = ? AND group_code = ?",
                BigDecimal.class, userId, in.servicer().trim(), in.groupCode().trim());
        Long id = jdbc.queryForObject("""
                INSERT INTO student_loan (user_id, servicer, group_code, loan_type, regulatory_rate, effective_rate,
                    principal, unpaid_interest, monthly_payment, due_day, accrued_through)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, servicer, group_code) DO UPDATE SET loan_type = EXCLUDED.loan_type,
                    regulatory_rate = EXCLUDED.regulatory_rate, effective_rate = EXCLUDED.effective_rate,
                    principal = EXCLUDED.principal, unpaid_interest = EXCLUDED.unpaid_interest,
                    monthly_payment = EXCLUDED.monthly_payment, due_day = EXCLUDED.due_day,
                    accrued_through = EXCLUDED.accrued_through
                RETURNING id
                """, Long.class, userId, in.servicer().trim(), in.groupCode().trim(),
                in.loanType() == null ? "" : in.loanType().trim(), reg, eff, in.principal(),
                Db.orZero(in.unpaidInterest()), in.monthlyPayment(), in.dueDay(), asOf);

        // Interest accrued after the as-of date is recalculated from the new figures.
        jdbc.update("DELETE FROM loan_entry WHERE loan_id = ? AND type = 'INTEREST_ACCRUAL' AND entry_date > ?", id, asOf);

        if (!oldRate.isEmpty() && oldRate.get(0).compareTo(eff) != 0) {
            jdbc.update("""
                    INSERT INTO alert (user_id, type, severity, message, dedupe_key) VALUES (?, 'LOAN_RATE', 'WARN', ?, ?)
                    ON CONFLICT (user_id, dedupe_key) DO NOTHING
                    """, userId, "Loan " + in.groupCode() + " effective rate changed from "
                            + oldRate.get(0).movePointRight(2).stripTrailingZeros().toPlainString() + "% to "
                            + eff.movePointRight(2).stripTrailingZeros().toPlainString() + "%. A rate discount may have ended.",
                    "loan-rate:" + id + ":" + eff.toPlainString());
        }
        ensureLoanAccount(userId, in.servicer().trim());
        accrue(userId, LocalDate.now(clock));
        return jdbc.query("SELECT * FROM student_loan WHERE id = ?", MAPPER, id).get(0);
    }

    /** Adds one day of interest per loan for every day not yet accrued, through {@code today}. */
    @Transactional
    public void accrue(long userId, LocalDate today) {
        List<Loan> loans = list(userId);
        for (Loan l : loans) {
            List<java.util.Map<String, Object>> raw = jdbc.queryForList(
                    "SELECT principal, effective_rate FROM student_loan WHERE id = ?", l.id());
            BigDecimal principal = (BigDecimal) raw.get(0).get("principal");
            BigDecimal rate = (BigDecimal) raw.get(0).get("effective_rate");
            LoanMath.Loan m = new LoanMath.Loan(l.id(), principal, BigDecimal.ZERO, rate, l.monthlyPayment());
            BigDecimal added = BigDecimal.ZERO;
            for (LoanMath.DailyAccrual d : LoanMath.accrue(m, l.accruedThrough(), today)) {
                int n = jdbc.update("""
                        INSERT INTO loan_entry (loan_id, entry_date, type, amount) VALUES (?, ?, 'INTEREST_ACCRUAL', ?)
                        ON CONFLICT DO NOTHING
                        """, l.id(), d.date(), d.amount());
                if (n > 0) added = added.add(d.amount());
            }
            if (today.isAfter(l.accruedThrough())) {
                jdbc.update("UPDATE student_loan SET unpaid_interest = unpaid_interest + ?, accrued_through = ? WHERE id = ?",
                        added, today, l.id());
            }
        }
        refreshLoanAccounts(userId);
    }

    public void accrueAll(LocalDate today) {
        for (Long userId : jdbc.queryForList("SELECT DISTINCT user_id FROM student_loan", Long.class)) {
            accrue(userId, today);
        }
    }

    /**
     * Applies a payment (positive amount) across the user's loans: billed shares, interest first.
     * Idempotent per transaction: an earlier application for the same transaction is reversed first.
     */
    @Transactional
    public void applyPayment(long userId, BigDecimal amount, LocalDate date, Long txnId) {
        if (txnId != null) reversePayment(txnId);
        if (amount.signum() <= 0) return;
        List<java.util.Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, principal, unpaid_interest, effective_rate, monthly_payment FROM student_loan "
                        + "WHERE user_id = ? ORDER BY servicer, group_code", userId);
        if (rows.isEmpty()) return;
        List<LoanMath.Loan> loans = rows.stream().map(r -> new LoanMath.Loan(((Number) r.get("id")).longValue(),
                (BigDecimal) r.get("principal"), (BigDecimal) r.get("unpaid_interest"),
                (BigDecimal) r.get("effective_rate"), (BigDecimal) r.get("monthly_payment"))).toList();
        for (LoanMath.PaymentSplit s : LoanMath.allocatePayment(loans, amount)) {
            if (s.toInterest().signum() > 0) {
                jdbc.update("INSERT INTO loan_entry (loan_id, entry_date, type, amount, txn_id) VALUES (?, ?, 'PAYMENT_INTEREST', ?, ?)",
                        s.loanId(), date, s.toInterest().negate(), txnId);
            }
            if (s.toPrincipal().signum() > 0) {
                jdbc.update("INSERT INTO loan_entry (loan_id, entry_date, type, amount, txn_id) VALUES (?, ?, 'PAYMENT_PRINCIPAL', ?, ?)",
                        s.loanId(), date, s.toPrincipal().negate(), txnId);
            }
            jdbc.update("UPDATE student_loan SET unpaid_interest = unpaid_interest - ?, principal = principal - ? WHERE id = ?",
                    s.toInterest(), s.toPrincipal(), s.loanId());
        }
        refreshLoanAccounts(userId);
    }

    /** Undoes the loan entries created for a transaction (e.g. when it is re-categorized). */
    @Transactional
    public void reversePayment(long txnId) {
        jdbc.update("""
                UPDATE student_loan l SET
                    unpaid_interest = l.unpaid_interest - COALESCE(e.i, 0),
                    principal = l.principal - COALESCE(e.p, 0)
                FROM (SELECT loan_id,
                             sum(amount) FILTER (WHERE type = 'PAYMENT_INTEREST') AS i,
                             sum(amount) FILTER (WHERE type = 'PAYMENT_PRINCIPAL') AS p
                      FROM loan_entry WHERE txn_id = ? GROUP BY loan_id) e
                WHERE l.id = e.loan_id
                """, txnId);
        jdbc.update("DELETE FROM loan_entry WHERE txn_id = ?", txnId);
    }

    public LoanMath.Projection projection(long userId, BigDecimal extra) {
        List<java.util.Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, principal, unpaid_interest, effective_rate, monthly_payment FROM student_loan WHERE user_id = ?",
                userId);
        List<LoanMath.Loan> loans = rows.stream().map(r -> new LoanMath.Loan(((Number) r.get("id")).longValue(),
                (BigDecimal) r.get("principal"), (BigDecimal) r.get("unpaid_interest"),
                (BigDecimal) r.get("effective_rate"), (BigDecimal) r.get("monthly_payment"))).toList();
        return LoanMath.project(loans, extra == null ? BigDecimal.ZERO : extra, LocalDate.now(clock).withDayOfMonth(1).plusMonths(1));
    }

    /** Keeps one LOAN account per servicer whose balance is the sum of its loans, for net worth. */
    private void ensureLoanAccount(long userId, String servicer) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM account WHERE user_id = ? AND type = 'LOAN' AND source = 'MANUAL' AND subtype = 'student' AND name = ?",
                Integer.class, userId, "Student loans (" + servicer + ")");
        if (n != null && n > 0) return;
        long inst = accounts.manualInstitution(userId, servicer, "MANUAL");
        jdbc.update("""
                INSERT INTO account (user_id, institution_id, name, type, subtype, source, current_balance, balance_as_of, freshness)
                VALUES (?, ?, ?, 'LOAN', 'student', 'MANUAL', 0, now(), 'ESTIMATED')
                """, userId, inst, "Student loans (" + servicer + ")");
    }

    private void refreshLoanAccounts(long userId) {
        jdbc.update("""
                UPDATE account a SET current_balance = s.total, balance_as_of = now(), freshness = 'ESTIMATED'
                FROM (SELECT servicer, sum(principal + unpaid_interest) AS total FROM student_loan
                      WHERE user_id = ? GROUP BY servicer) s
                WHERE a.user_id = ? AND a.type = 'LOAN' AND a.subtype = 'student' AND a.source = 'MANUAL'
                  AND a.name = 'Student loans (' || s.servicer || ')'
                """, userId, userId);
    }

    private static BigDecimal pctToDecimal(BigDecimal pct) {
        // Accept 5.39 (percent) or 0.0539 (decimal).
        return pct.compareTo(BigDecimal.ONE) >= 0 ? pct.movePointLeft(2).setScale(6, RoundingMode.HALF_UP) : pct;
    }
}
