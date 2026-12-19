package com.ledgeriq.budget;

import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BudgetController {

    private final BudgetService budget;
    private final JdbcTemplate jdbc;

    public BudgetController(BudgetService budget, JdbcTemplate jdbc) {
        this.budget = budget;
        this.jdbc = jdbc;
    }

    public record NewMain(Long accountId, String name) {}

    public record MainPatch(String name, Integer sortOrder) {}

    public record AssignRequest(Long mainEnvelopeId, List<BudgetService.AssignItem> items, Long paycheckId) {}

    public record MoveRequest(Long fromEnvelopeId, Long toEnvelopeId, BigDecimal amount) {}

    public record ArchiveRequest(Long moveBalanceTo) {}

    public record Paycheck(long id, LocalDate depositDate, LocalDate officialPayDate, BigDecimal netTotal,
                           List<Deposit> deposits) {}

    public record Deposit(long txnId, long accountId, String accountName, BigDecimal amount) {}

    public record Rule(Long id, Integer priority, String pattern, Long accountId, BigDecimal amountMin,
                       BigDecimal amountMax, Long envelopeId, Boolean markAsTransfer) {}

    @GetMapping("/api/budget")
    public BudgetService.Budget get(HttpServletRequest req) {
        return budget.budget(Db.userId(req));
    }

    @PostMapping("/api/budget/mains")
    public BudgetService.Budget createMain(@RequestBody NewMain body, HttpServletRequest req) {
        if (body.accountId() == null) throw ApiException.badRequest("Choose the account.");
        long userId = Db.userId(req);
        budget.createMain(userId, body.accountId(), body.name());
        return budget.budget(userId);
    }

    @PatchMapping("/api/budget/mains/{id}")
    public BudgetService.Budget patchMain(@PathVariable long id, @RequestBody MainPatch body, HttpServletRequest req) {
        long userId = Db.userId(req);
        budget.renameMain(userId, id, body.name(), body.sortOrder());
        return budget.budget(userId);
    }

    @PostMapping("/api/budget/mains/{id}/archive")
    public BudgetService.Budget archiveMain(@PathVariable long id, HttpServletRequest req) {
        long userId = Db.userId(req);
        budget.archiveMain(userId, id);
        return budget.budget(userId);
    }

    @PostMapping("/api/budget/envelopes")
    public BudgetService.Budget createEnvelope(@RequestBody BudgetService.EnvelopeInput body, HttpServletRequest req) {
        long userId = Db.userId(req);
        budget.createEnvelope(userId, body);
        return budget.budget(userId);
    }

    @PatchMapping("/api/budget/envelopes/{id}")
    public BudgetService.Budget updateEnvelope(@PathVariable long id, @RequestBody BudgetService.EnvelopeInput body,
                                               HttpServletRequest req) {
        long userId = Db.userId(req);
        budget.updateEnvelope(userId, id, body);
        return budget.budget(userId);
    }

    @PostMapping("/api/budget/envelopes/{id}/archive")
    public BudgetService.Budget archiveEnvelope(@PathVariable long id, @RequestBody(required = false) ArchiveRequest body,
                                                HttpServletRequest req) {
        long userId = Db.userId(req);
        budget.archiveEnvelope(userId, id, body == null ? null : body.moveBalanceTo());
        return budget.budget(userId);
    }

    @PostMapping("/api/budget/assign")
    public BudgetService.Budget assign(@RequestBody AssignRequest body, HttpServletRequest req) {
        if (body.mainEnvelopeId() == null || body.items() == null) throw ApiException.badRequest("Nothing to assign.");
        long userId = Db.userId(req);
        budget.assign(userId, body.mainEnvelopeId(), body.items(), body.paycheckId());
        return budget.budget(userId);
    }

    @PostMapping("/api/budget/move")
    public BudgetService.Budget move(@RequestBody MoveRequest body, HttpServletRequest req) {
        if (body.fromEnvelopeId() == null || body.toEnvelopeId() == null) throw ApiException.badRequest("Pick both envelopes.");
        long userId = Db.userId(req);
        budget.move(userId, body.fromEnvelopeId(), body.toEnvelopeId(), body.amount());
        return budget.budget(userId);
    }

    @GetMapping("/api/budget/last-assignment")
    public List<BudgetService.AssignItem> lastAssignment(@RequestParam long mainEnvelopeId, HttpServletRequest req) {
        return budget.lastAssignment(Db.userId(req), mainEnvelopeId);
    }

    @GetMapping("/api/paychecks")
    public List<Paycheck> paychecks(HttpServletRequest req) {
        long userId = Db.userId(req);
        List<Paycheck> pays = jdbc.query(
                "SELECT * FROM paycheck WHERE user_id = ? ORDER BY deposit_date DESC LIMIT 12",
                (rs, i) -> new Paycheck(rs.getLong("id"), Db.date(rs, "deposit_date"), Db.date(rs, "official_pay_date"),
                        Db.money(rs, "net_total"), new java.util.ArrayList<>()), userId);
        for (Paycheck p : pays) {
            p.deposits().addAll(jdbc.query("""
                    SELECT t.id, t.account_id, COALESCE(a.display_name, a.name) AS name, t.amount
                    FROM txn t JOIN account a ON a.id = t.account_id WHERE t.paycheck_id = ? ORDER BY t.amount DESC
                    """, (rs, i) -> new Deposit(rs.getLong("id"), rs.getLong("account_id"), rs.getString("name"),
                    Db.money(rs, "amount")), p.id()));
        }
        return pays;
    }

    // ------------------------------------------------------------------ rules and settings

    @GetMapping("/api/rules")
    public List<Rule> rules(HttpServletRequest req) {
        return jdbc.query("SELECT * FROM categorization_rule WHERE user_id = ? ORDER BY priority, id",
                (rs, i) -> new Rule(rs.getLong("id"), rs.getInt("priority"), rs.getString("pattern"),
                        Db.nullableLong(rs, "account_id"), rs.getBigDecimal("amount_min"), rs.getBigDecimal("amount_max"),
                        Db.nullableLong(rs, "envelope_id"), rs.getBoolean("mark_as_transfer")), Db.userId(req));
    }

    @PostMapping("/api/rules")
    public List<Rule> createRule(@RequestBody Rule r, HttpServletRequest req) {
        if (r.pattern() == null || r.pattern().isBlank()) throw ApiException.badRequest("A rule needs text to match.");
        if (r.envelopeId() == null && !Boolean.TRUE.equals(r.markAsTransfer())) {
            throw ApiException.badRequest("A rule needs an envelope, or must mark matches as transfers.");
        }
        jdbc.update("""
                INSERT INTO categorization_rule (user_id, priority, pattern, account_id, amount_min, amount_max,
                    envelope_id, mark_as_transfer) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, Db.userId(req), r.priority() == null ? 100 : r.priority(), r.pattern().trim(), r.accountId(),
                r.amountMin(), r.amountMax(), r.envelopeId(), Boolean.TRUE.equals(r.markAsTransfer()));
        return rules(req);
    }

    @DeleteMapping("/api/rules/{id}")
    public List<Rule> deleteRule(@PathVariable long id, HttpServletRequest req) {
        jdbc.update("DELETE FROM categorization_rule WHERE id = ? AND user_id = ?", id, Db.userId(req));
        return rules(req);
    }

    @GetMapping("/api/settings")
    public Map<String, String> settings(HttpServletRequest req) {
        Map<String, String> out = new java.util.TreeMap<>();
        jdbc.query("SELECT key, value FROM app_setting WHERE user_id = ?",
                rs -> { out.put(rs.getString("key"), rs.getString("value")); }, Db.userId(req));
        return out;
    }

    /** Known keys: payroll_pattern, forecast_floor, forecast_account_id. */
    @PutMapping("/api/settings")
    public Map<String, String> putSettings(@RequestBody Map<String, String> body, HttpServletRequest req) {
        long userId = Db.userId(req);
        for (Map.Entry<String, String> e : body.entrySet()) {
            if (e.getValue() == null || e.getValue().isBlank()) {
                jdbc.update("DELETE FROM app_setting WHERE user_id = ? AND key = ?", userId, e.getKey());
            } else {
                jdbc.update("""
                        INSERT INTO app_setting (user_id, key, value) VALUES (?, ?, ?)
                        ON CONFLICT (user_id, key) DO UPDATE SET value = EXCLUDED.value
                        """, userId, e.getKey(), e.getValue().trim());
            }
        }
        return settings(req);
    }
}
