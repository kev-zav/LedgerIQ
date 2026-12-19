package com.ledgeriq.planning;

import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Month-by-month picture. Income = paychecks. Spending = money spent from Spending and Bill envelopes
 * (card purchases count when they happen, card payments don't count again). Debt and saving are shown apart.
 */
@RestController
public class ReportController {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public ReportController(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record Month(String month, BigDecimal income, BigDecimal spending, BigDecimal debt, BigDecimal saved,
                       BigDecimal left) {}

    public record EnvelopeSpend(long envelopeId, String name, String type, BigDecimal thisMonth, BigDecimal average) {}

    public record Merchant(String name, BigDecimal total, int count) {}

    public record Report(List<Month> months, List<EnvelopeSpend> envelopes, List<Merchant> merchants,
                         BigDecimal savingsRate) {}

    @GetMapping("/api/reports")
    public Report report(@RequestParam(defaultValue = "6") int months, HttpServletRequest req) {
        long userId = Db.userId(req);
        int n = Math.min(Math.max(months, 2), 24);
        YearMonth current = YearMonth.from(LocalDate.now(clock));
        LocalDate from = current.minusMonths(n - 1).atDay(1);

        Map<String, BigDecimal[]> byMonth = new LinkedHashMap<>();
        for (int i = n - 1; i >= 0; i--) {
            byMonth.put(current.minusMonths(i).toString(), new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
        }
        jdbc.query("""
                SELECT to_char(deposit_date, 'YYYY-MM') AS m, sum(net_total) AS v FROM paycheck
                WHERE user_id = ? AND deposit_date >= ? GROUP BY 1
                """, rs -> { add(byMonth, rs.getString("m"), 0, rs.getBigDecimal("v")); }, userId, from);
        jdbc.query("""
                SELECT to_char(t.posted_date, 'YYYY-MM') AS m, e.type, -sum(ee.amount) AS v
                FROM envelope_entry ee JOIN envelope e ON e.id = ee.envelope_id JOIN txn t ON t.id = ee.txn_id
                JOIN main_envelope me ON me.id = e.main_envelope_id
                WHERE me.user_id = ? AND ee.entry_type = 'SPEND' AND t.posted_date >= ?
                  AND e.type IN ('SPENDING','BILL','LOAN_PAYMENT','OUTBOUND')
                GROUP BY 1, 2
                """, rs -> {
            int idx = switch (rs.getString("type")) {
                case "LOAN_PAYMENT" -> 2;
                case "OUTBOUND" -> 3;
                default -> 1;
            };
            add(byMonth, rs.getString("m"), idx, rs.getBigDecimal("v"));
        }, userId, from);

        List<Month> monthList = new ArrayList<>();
        BigDecimal incomeFull = BigDecimal.ZERO, spentFull = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal[]> e : byMonth.entrySet()) {
            BigDecimal[] v = e.getValue();
            monthList.add(new Month(e.getKey(), Db.money(v[0]), Db.money(v[1]), Db.money(v[2]), Db.money(v[3]),
                    Db.money(v[0].subtract(v[1]).subtract(v[2]))));
            if (!e.getKey().equals(current.toString())) {
                incomeFull = incomeFull.add(v[0]);
                spentFull = spentFull.add(v[1]).add(v[2]);
            }
        }
        BigDecimal rate = incomeFull.signum() > 0
                ? incomeFull.subtract(spentFull).multiply(BigDecimal.valueOf(100)).divide(incomeFull, 1, RoundingMode.HALF_UP)
                : null;

        LocalDate monthStart = current.atDay(1);
        List<EnvelopeSpend> envelopes = jdbc.query("""
                SELECT e.id, e.name, e.type,
                       COALESCE(-sum(ee.amount) FILTER (WHERE t.posted_date >= ?), 0) AS this_month,
                       COALESCE(-sum(ee.amount) FILTER (WHERE t.posted_date < ?), 0) AS earlier
                FROM envelope e JOIN main_envelope me ON me.id = e.main_envelope_id
                LEFT JOIN envelope_entry ee ON ee.envelope_id = e.id AND ee.entry_type = 'SPEND'
                LEFT JOIN txn t ON t.id = ee.txn_id AND t.posted_date >= ?
                WHERE me.user_id = ? AND e.archived_at IS NULL AND e.type IN ('SPENDING','BILL')
                GROUP BY e.id, e.name, e.type
                ORDER BY 4 DESC, 5 DESC
                """, (rs, i) -> new EnvelopeSpend(rs.getLong("id"), rs.getString("name"), rs.getString("type"),
                Db.money(rs, "this_month"),
                Db.money(rs.getBigDecimal("earlier").divide(BigDecimal.valueOf(n - 1), 2, RoundingMode.HALF_UP))),
                monthStart, monthStart, from, userId);

        List<Merchant> merchants = jdbc.query("""
                SELECT COALESCE(NULLIF(t.merchant_name, ''), t.raw_description) AS name, -sum(ee.amount) AS total, count(DISTINCT t.id) AS n
                FROM envelope_entry ee JOIN envelope e ON e.id = ee.envelope_id JOIN txn t ON t.id = ee.txn_id
                JOIN main_envelope me ON me.id = e.main_envelope_id
                WHERE me.user_id = ? AND ee.entry_type = 'SPEND' AND e.type IN ('SPENDING','BILL') AND t.posted_date >= ?
                GROUP BY 1 HAVING -sum(ee.amount) > 0 ORDER BY 2 DESC LIMIT 10
                """, (rs, i) -> new Merchant(rs.getString("name"), Db.money(rs, "total"), rs.getInt("n")),
                userId, LocalDate.now(clock).minusDays(90));

        return new Report(monthList, envelopes, merchants, rate);
    }

    private static void add(Map<String, BigDecimal[]> m, String month, int idx, BigDecimal v) {
        BigDecimal[] row = m.get(month);
        if (row != null && v != null) row[idx] = row[idx].add(v);
    }
}
