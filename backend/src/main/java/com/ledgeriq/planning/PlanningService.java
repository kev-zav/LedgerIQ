package com.ledgeriq.planning;

import com.ledgeriq.budget.BudgetService;
import com.ledgeriq.loans.LoanService;
import com.ledgeriq.web.Db;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class PlanningService {

    private final JdbcTemplate jdbc;
    private final BudgetService budget;
    private final LoanService loans;
    private final Clock clock;

    public PlanningService(JdbcTemplate jdbc, BudgetService budget, LoanService loans, Clock clock) {
        this.jdbc = jdbc;
        this.budget = budget;
        this.loans = loans;
        this.clock = clock;
    }

    public record Recurring(long id, long accountId, String accountName, String name, BigDecimal amount,
                            String frequency, LocalDate lastSeen, LocalDate nextExpected, boolean income, String status) {}

    public record ForecastView(Long accountId, String accountName, BigDecimal floor, List<PlanningMath.Point> points,
                               PlanningMath.Point low, List<PlanningMath.Event> events, boolean belowFloor) {}

    public record NetWorthPoint(LocalDate date, BigDecimal value) {}

    public record Credit(BigDecimal totalLimit, BigDecimal totalUsed, BigDecimal utilization, int cards) {}

    public record Alert(long id, String type, String severity, String message,
                        java.time.OffsetDateTime createdAt, boolean read) {}

    public record Dashboard(BigDecimal netWorth, BigDecimal netWorthChange30d, BigDecimal assets, BigDecimal liabilities,
                            List<NetWorthPoint> netWorthSeries, List<BudgetService.MainEnvelope> mains,
                            int uncategorizedCount, ForecastView forecast, List<PlanningMath.Event> upcoming,
                            Credit credit, LoanService.Summary loans, List<Alert> alerts) {}

    // ------------------------------------------------------------------ recurring

    public int detectRecurring(long userId) {
        LocalDate today = LocalDate.now(clock);
        List<PlanningMath.Txn> history = jdbc.query("""
                SELECT t.account_id, t.posted_date, t.amount, t.merchant_name, t.raw_description
                FROM txn t JOIN account a ON a.id = t.account_id
                WHERE t.user_id = ? AND t.posted_date >= ? AND t.pending = false AND t.source <> 'MIRROR'
                  AND t.transfer_group_id IS NULL AND a.type IN ('DEPOSITORY','CREDIT') AND a.archived_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM envelope_entry ee JOIN envelope e ON e.id = ee.envelope_id
                                  WHERE ee.txn_id = t.id AND e.type IN ('CARD_PAYMENT','LOAN_PAYMENT'))
                """, (rs, i) -> {
            String merchant = rs.getString("merchant_name");
            String desc = rs.getString("raw_description");
            return new PlanningMath.Txn(rs.getLong("account_id"), Db.date(rs, "posted_date"), rs.getBigDecimal("amount"),
                    PlanningMath.merchantKey(merchant, desc), merchant != null ? merchant : desc);
        }, userId, today.minusDays(200));

        int created = 0;
        for (PlanningMath.Series s : PlanningMath.detectRecurring(history)) {
            List<Long> inserted = jdbc.queryForList("""
                    INSERT INTO recurring_series (user_id, account_id, merchant_key, display_name, expected_amount, frequency,
                        last_seen_date, next_expected_date, is_income)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (account_id, merchant_key) DO UPDATE SET expected_amount = EXCLUDED.expected_amount,
                        frequency = EXCLUDED.frequency, last_seen_date = EXCLUDED.last_seen_date,
                        next_expected_date = EXCLUDED.next_expected_date,
                        status = CASE WHEN recurring_series.status = 'IGNORED' THEN 'IGNORED' ELSE 'ACTIVE' END
                    RETURNING (xmax = 0)::int
                    """, Long.class, userId, s.accountId(), s.merchantKey(), s.displayName(), s.expectedAmount(),
                    s.frequency().name(), s.lastSeen(), s.nextExpected(), s.income());
            if (!inserted.isEmpty() && inserted.get(0) == 1L) {
                created++;
                if (!s.income()) {
                    alert(userId, "RECURRING", "INFO", "New recurring charge: " + s.displayName() + " $"
                            + s.expectedAmount().abs().setScale(2) + " " + s.frequency().name().toLowerCase() + ".",
                            "recurring:" + s.accountId() + ":" + s.merchantKey());
                }
            }
        }
        // Expected but not seen for a week past its date.
        jdbc.update("UPDATE recurring_series SET status = 'MISSED' WHERE user_id = ? AND status = 'ACTIVE' AND next_expected_date < ?",
                userId, today.minusDays(7));
        return created;
    }

    public List<Recurring> recurring(long userId) {
        return jdbc.query("""
                SELECT r.*, COALESCE(a.display_name, a.name) AS account_name FROM recurring_series r
                JOIN account a ON a.id = r.account_id WHERE r.user_id = ? ORDER BY r.status, r.next_expected_date
                """, (rs, i) -> new Recurring(rs.getLong("id"), rs.getLong("account_id"), rs.getString("account_name"),
                rs.getString("display_name"), Db.money(rs, "expected_amount"), rs.getString("frequency"),
                Db.date(rs, "last_seen_date"), Db.date(rs, "next_expected_date"), rs.getBoolean("is_income"),
                rs.getString("status")), userId);
    }

    public void setRecurringStatus(long userId, long id, String status) {
        jdbc.update("UPDATE recurring_series SET status = ? WHERE id = ? AND user_id = ?", status, id, userId);
    }

    // ------------------------------------------------------------------ forecast

    public ForecastView forecast(long userId, Long accountId, int days) {
        LocalDate today = LocalDate.now(clock);
        Long acct = accountId != null ? accountId : defaultForecastAccount(userId);
        BigDecimal floor = new BigDecimal(setting(userId, "forecast_floor", "25"));
        if (acct == null) {
            return new ForecastView(null, null, floor, List.of(), null, List.of(), false);
        }
        Map<String, Object> a = jdbc.queryForMap(
                "SELECT COALESCE(display_name, name) AS name, COALESCE(current_balance, 0) AS bal FROM account WHERE id = ? AND user_id = ?",
                acct, userId);
        LocalDate end = today.plusDays(days);
        List<PlanningMath.Event> events = new ArrayList<>();

        LoanService.Summary loanSummary = loans.summary(userId);
        BigDecimal loanMonthly = loanSummary.monthlyPayment();
        Long loanAccount = loanPaymentAccount(userId);
        if (!loanSummary.loans().isEmpty() && acct.equals(loanAccount)) {
            int dueDay = loanSummary.loans().get(0).dueDay();
            for (LocalDate d = PlanningMath.nextDueDate(dueDay, today); d.isBefore(end); d = PlanningMath.nextDueDate(dueDay, d.plusDays(1))) {
                events.add(new PlanningMath.Event(d, loanMonthly.negate(), "Student loans"));
            }
        }

        for (Recurring r : recurring(userId)) {
            if (!"ACTIVE".equals(r.status()) || r.accountId() != acct) continue;
            if (loanMonthly.signum() > 0 && r.amount().negate().compareTo(loanMonthly) == 0) continue;
            PlanningMath.Frequency f = PlanningMath.Frequency.valueOf(r.frequency());
            for (LocalDate d = PlanningMath.nextOnOrAfter(r.nextExpected(), f, today); d.isBefore(end);
                 d = PlanningMath.nextOnOrAfter(d, f, d.plusDays(1))) {
                events.add(new PlanningMath.Event(d, r.amount(), r.name()));
            }
        }

        jdbc.query("""
                SELECT c.due_date, c.statement_balance, COALESCE(a.display_name, a.name) AS name,
                       (SELECT m.account_id FROM envelope e JOIN main_envelope m ON m.id = e.main_envelope_id
                        WHERE e.linked_card_account_id = a.id AND e.archived_at IS NULL LIMIT 1) AS pay_from
                FROM credit_card_detail c JOIN account a ON a.id = c.account_id
                WHERE a.user_id = ? AND c.due_date IS NOT NULL AND c.statement_balance > 0 AND a.archived_at IS NULL
                """, rs -> {
            Long payFrom = Db.nullableLong(rs, "pay_from");
            LocalDate due = Db.date(rs, "due_date");
            if ((payFrom == null ? acct.equals(defaultForecastAccount(userId)) : acct.equals(payFrom))
                    && !due.isBefore(today) && due.isBefore(end)) {
                events.add(new PlanningMath.Event(due, rs.getBigDecimal("statement_balance").negate(), rs.getString("name")));
            }
        }, userId);

        PlanningMath.Forecast f = PlanningMath.forecast((BigDecimal) a.get("bal"), today, days, events);
        boolean below = f.low() != null && f.low().balance().compareTo(floor) < 0;
        return new ForecastView(acct, (String) a.get("name"), floor, f.points(), f.low(), f.events(), below);
    }

    // ------------------------------------------------------------------ dashboard

    public Dashboard dashboard(long userId) {
        LocalDate today = LocalDate.now(clock);
        Map<String, Object> nw = jdbc.queryForMap("""
                SELECT COALESCE(sum(current_balance) FILTER (WHERE type IN ('DEPOSITORY','INVESTMENT','OTHER')), 0) AS assets,
                       COALESCE(sum(current_balance) FILTER (WHERE type IN ('CREDIT','LOAN')), 0) AS liabilities
                FROM account WHERE user_id = ? AND archived_at IS NULL
                """, userId);
        BigDecimal assets = (BigDecimal) nw.get("assets");
        BigDecimal liabilities = (BigDecimal) nw.get("liabilities");
        BigDecimal netWorth = assets.subtract(liabilities);

        List<NetWorthPoint> series = jdbc.query("""
                SELECT s.snapshot_date,
                       sum(CASE WHEN a.type IN ('CREDIT','LOAN') THEN -s.balance ELSE s.balance END) AS value
                FROM balance_snapshot s JOIN account a ON a.id = s.account_id
                WHERE a.user_id = ? AND a.archived_at IS NULL AND s.snapshot_date >= ?
                GROUP BY s.snapshot_date ORDER BY s.snapshot_date
                """, (rs, i) -> new NetWorthPoint(Db.date(rs, "snapshot_date"), Db.money(rs, "value")),
                userId, today.minusDays(180));
        BigDecimal change = null;
        for (NetWorthPoint p : series) {
            if (!p.date().isAfter(today.minusDays(30))) change = netWorth.subtract(p.value());
        }

        Map<String, Object> cr = jdbc.queryForMap("""
                SELECT COALESCE(sum(credit_limit), 0) AS lim, COALESCE(sum(GREATEST(current_balance, 0)), 0) AS used, count(*) AS n
                FROM account WHERE user_id = ? AND type = 'CREDIT' AND archived_at IS NULL
                """, userId);
        BigDecimal lim = (BigDecimal) cr.get("lim");
        BigDecimal used = (BigDecimal) cr.get("used");
        Credit credit = new Credit(Db.money(lim), Db.money(used),
                lim.signum() == 0 ? null : used.multiply(BigDecimal.valueOf(100)).divide(lim, 1, java.math.RoundingMode.HALF_UP),
                ((Number) cr.get("n")).intValue());

        ForecastView fc = forecast(userId, null, 45);
        List<PlanningMath.Event> upcoming = fc.events().stream()
                .filter(e -> e.date().isBefore(today.plusDays(15))).toList();

        BudgetService.Budget b = budget.budget(userId);
        return new Dashboard(Db.money(netWorth), Db.money(change), Db.money(assets), Db.money(liabilities), series,
                b.mains(), b.uncategorizedCount(), fc, upcoming, credit, loans.summary(userId), alerts(userId));
    }

    // ------------------------------------------------------------------ alerts

    public List<Alert> alerts(long userId) {
        return jdbc.query("""
                SELECT * FROM alert WHERE user_id = ? AND resolved_at IS NULL ORDER BY created_at DESC LIMIT 50
                """, (rs, i) -> new Alert(rs.getLong("id"), rs.getString("type"), rs.getString("severity"),
                rs.getString("message"), Db.ts(rs, "created_at"), rs.getObject("read_at") != null), userId);
    }

    public void dismissAlert(long userId, long id) {
        jdbc.update("UPDATE alert SET read_at = now(), resolved_at = now() WHERE id = ? AND user_id = ?", id, userId);
    }

    /** Daily checks that turn into alerts. Each alert has a dedupe key so it appears once. */
    public void runAlertChecks(long userId) {
        LocalDate today = LocalDate.now(clock);
        String month = YearMonth.from(today).toString();

        ForecastView fc = forecast(userId, null, 30);
        if (fc.belowFloor()) {
            alert(userId, "FORECAST", "WARN", fc.accountName() + " is projected to drop to $"
                    + fc.low().balance().toPlainString() + " on " + fc.low().date() + ", below your $"
                    + fc.floor().toPlainString() + " floor.", "floor:" + fc.low().date());
        }
        jdbc.query("""
                SELECT e.id, e.name, sum(ee.amount) AS bal FROM envelope e
                JOIN main_envelope m ON m.id = e.main_envelope_id
                JOIN envelope_entry ee ON ee.envelope_id = e.id
                WHERE m.user_id = ? AND e.archived_at IS NULL GROUP BY e.id, e.name HAVING sum(ee.amount) < 0
                """, rs -> {
            alert(userId, "OVERSPENT", "WARN", rs.getString("name") + " is overspent by $"
                    + Db.money(rs.getBigDecimal("bal").negate()) + ". Move money in to cover it.",
                    "overspent:" + rs.getLong("id") + ":" + month);
        }, userId);
        if (today.getDayOfMonth() <= 3) {
            jdbc.query("SELECT id, COALESCE(display_name, name) AS name FROM account WHERE user_id = ? AND source = 'FILE_IMPORT' AND archived_at IS NULL",
                    rs -> {
                        alert(userId, "IMPORT", "INFO", "Statements have closed. Export " + rs.getString("name")
                                + " from Wallet and send it to LedgerIQ.", "import:" + rs.getLong("id") + ":" + month);
                    }, userId);
        }
    }

    void alert(long userId, String type, String severity, String message, String key) {
        jdbc.update("""
                INSERT INTO alert (user_id, type, severity, message, dedupe_key) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (user_id, dedupe_key) DO NOTHING
                """, userId, type, severity, message, key);
    }

    // ------------------------------------------------------------------ helpers

    private Long defaultForecastAccount(long userId) {
        String s = setting(userId, "forecast_account_id", null);
        if (s != null) return Long.valueOf(s);
        List<Long> ids = jdbc.queryForList(
                "SELECT account_id FROM main_envelope WHERE user_id = ? AND archived_at IS NULL ORDER BY sort_order, id LIMIT 1",
                Long.class, userId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private Long loanPaymentAccount(long userId) {
        List<Long> ids = jdbc.queryForList("""
                SELECT m.account_id FROM envelope e JOIN main_envelope m ON m.id = e.main_envelope_id
                WHERE m.user_id = ? AND e.type = 'LOAN_PAYMENT' AND e.archived_at IS NULL LIMIT 1
                """, Long.class, userId);
        return ids.isEmpty() ? defaultForecastAccount(userId) : ids.get(0);
    }

    private String setting(long userId, String key, String fallback) {
        List<String> v = jdbc.queryForList("SELECT value FROM app_setting WHERE user_id = ? AND key = ?", String.class, userId, key);
        return v.isEmpty() ? fallback : v.get(0);
    }
}
