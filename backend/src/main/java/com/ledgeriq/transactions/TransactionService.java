package com.ledgeriq.transactions;

import com.ledgeriq.accounts.AccountService;
import com.ledgeriq.loans.LoanService;
import com.ledgeriq.planning.PlanningMath;
import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TransactionService {

    private final JdbcTemplate jdbc;
    private final AccountService accounts;
    private final LoanService loans;
    private final BigDecimal paycheckMinimum;

    public TransactionService(JdbcTemplate jdbc, AccountService accounts, LoanService loans,
                              @Value("${ledgeriq.paycheck-minimum:100}") BigDecimal paycheckMinimum) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.loans = loans;
        this.paycheckMinimum = paycheckMinimum;
    }

    public record Allocation(long envelopeId, BigDecimal amount) {}

    public record AllocationView(long envelopeId, String envelopeName, BigDecimal amount) {}

    public record Txn(long id, long accountId, String accountName, String accountType, LocalDate date,
                      BigDecimal amount, String merchant, String description, String category, boolean pending,
                      String source, boolean transfer, String notes, List<AllocationView> allocations) {}

    public record Query(Long accountId, LocalDate from, LocalDate to, String q, boolean uncategorized,
                        int limit, int offset) {}

    // ------------------------------------------------------------------ reading

    public List<Txn> list(long userId, Query q) {
        StringBuilder sql = new StringBuilder("""
                SELECT t.*, COALESCE(a.display_name, a.name) AS account_name, a.type AS account_type
                FROM txn t JOIN account a ON a.id = t.account_id
                WHERE t.user_id = ? AND a.archived_at IS NULL
                """);
        List<Object> args = new ArrayList<>();
        args.add(userId);
        if (q.accountId() != null) {
            sql.append(" AND t.account_id = ?");
            args.add(q.accountId());
        }
        if (q.from() != null) {
            sql.append(" AND t.posted_date >= ?");
            args.add(q.from());
        }
        if (q.to() != null) {
            sql.append(" AND t.posted_date <= ?");
            args.add(q.to());
        }
        if (q.q() != null && !q.q().isBlank()) {
            sql.append(" AND (t.merchant_name ILIKE ? OR t.raw_description ILIKE ? OR t.notes ILIKE ?)");
            String like = "%" + q.q().trim().replace("%", "\\%").replace("_", "\\_") + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (q.uncategorized()) {
            sql.append(" AND t.transfer_group_id IS NULL AND t.source <> 'MIRROR' AND a.type IN ('DEPOSITORY','CREDIT')")
               .append(" AND NOT EXISTS (SELECT 1 FROM envelope_entry ee WHERE ee.txn_id = t.id AND ee.entry_type = 'SPEND')")
               .append(" AND (a.type = 'CREDIT' OR EXISTS (SELECT 1 FROM main_envelope m WHERE m.account_id = a.id AND m.archived_at IS NULL))")
               .append(" AND NOT (t.amount > 0 AND t.paycheck_id IS NOT NULL)");
        }
        sql.append(" ORDER BY t.posted_date DESC, t.id DESC LIMIT ? OFFSET ?");
        args.add(Math.min(Math.max(q.limit(), 1), 500));
        args.add(Math.max(q.offset(), 0));

        List<Txn> rows = jdbc.query(sql.toString(), (rs, i) -> new Txn(
                rs.getLong("id"), rs.getLong("account_id"), rs.getString("account_name"),
                rs.getString("account_type"), Db.date(rs, "posted_date"), Db.money(rs, "amount"),
                rs.getString("merchant_name"), rs.getString("raw_description"), rs.getString("plaid_category"),
                rs.getBoolean("pending"), rs.getString("source"), rs.getObject("transfer_group_id") != null,
                rs.getString("notes"), new ArrayList<>()), args.toArray());

        if (!rows.isEmpty()) {
            Map<Long, Txn> byId = new java.util.HashMap<>();
            for (Txn t : rows) byId.put(t.id(), t);
            String in = String.join(",", rows.stream().map(t -> "?").toList());
            jdbc.query("SELECT ee.txn_id, ee.envelope_id, e.name, ee.amount FROM envelope_entry ee "
                            + "JOIN envelope e ON e.id = ee.envelope_id WHERE ee.entry_type = 'SPEND' AND ee.txn_id IN (" + in + ")",
                    rs -> {
                        Txn t = byId.get(rs.getLong("txn_id"));
                        t.allocations().add(new AllocationView(rs.getLong("envelope_id"), rs.getString("name"),
                                Db.money(rs, "amount")));
                    }, rows.stream().map(Txn::id).toArray());
        }
        return rows;
    }

    // ------------------------------------------------------------------ allocating

    /**
     * Puts a transaction (or parts of it) into envelopes. Replaces any earlier allocation.
     * Card purchases also move the same money into that card's payment envelope.
     * Money put into a LOAN_PAYMENT envelope is applied to the student loans.
     */
    @Transactional
    public void allocate(long userId, long txnId, List<Allocation> allocations) {
        Map<String, Object> t = txnRow(userId, txnId);
        BigDecimal amount = (BigDecimal) t.get("amount");
        String accountType = (String) t.get("account_type");
        long accountId = ((Number) t.get("account_id")).longValue();
        LocalDate date = ((java.sql.Date) t.get("posted_date")).toLocalDate();

        BigDecimal sum = allocations.stream().map(Allocation::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (!allocations.isEmpty() && sum.compareTo(amount) != 0) {
            throw ApiException.badRequest("The split adds up to " + sum.setScale(2) + " but the transaction is "
                    + amount.setScale(2) + ".");
        }

        jdbc.update("DELETE FROM envelope_entry WHERE txn_id = ? AND entry_type IN ('SPEND','CARD_SHIFT')", txnId);
        loans.reversePayment(txnId);
        jdbc.update("UPDATE txn SET transfer_group_id = NULL, updated_at = now() WHERE id = ?", txnId);

        Long cardEnvelope = null;
        if ("CREDIT".equals(accountType)) {
            List<Long> ids = jdbc.queryForList(
                    "SELECT id FROM envelope WHERE linked_card_account_id = ? AND archived_at IS NULL", Long.class, accountId);
            cardEnvelope = ids.isEmpty() ? null : ids.get(0);
        }

        BigDecimal toLoans = BigDecimal.ZERO;
        for (Allocation a : allocations) {
            Map<String, Object> env = envelopeRow(userId, a.envelopeId());
            jdbc.update("INSERT INTO envelope_entry (envelope_id, entry_type, amount, txn_id) VALUES (?, 'SPEND', ?, ?)",
                    a.envelopeId(), a.amount(), txnId);
            if (cardEnvelope != null && cardEnvelope != a.envelopeId()) {
                jdbc.update("INSERT INTO envelope_entry (envelope_id, entry_type, amount, txn_id, related_envelope_id) "
                        + "VALUES (?, 'CARD_SHIFT', ?, ?, ?)", cardEnvelope, a.amount().negate(), txnId, a.envelopeId());
            }
            if ("LOAN_PAYMENT".equals(env.get("type")) && a.amount().signum() < 0) {
                toLoans = toLoans.add(a.amount().negate());
            }
        }
        if (toLoans.signum() > 0) {
            loans.applyPayment(userId, toLoans, date, txnId);
        }
    }

    /** Marks a transaction as a transfer between your own accounts: it leaves the budget alone. */
    @Transactional
    public void markTransfer(long userId, long txnId) {
        txnRow(userId, txnId);
        jdbc.update("DELETE FROM envelope_entry WHERE txn_id = ? AND entry_type IN ('SPEND','CARD_SHIFT')", txnId);
        loans.reversePayment(txnId);
        Long group = jdbc.queryForObject("INSERT INTO transfer_group (type) VALUES ('INTERNAL') RETURNING id", Long.class);
        jdbc.update("UPDATE txn SET transfer_group_id = ?, updated_at = now() WHERE id = ?", group, txnId);
    }

    public void setNotes(long userId, long txnId, String notes) {
        txnRow(userId, txnId);
        jdbc.update("UPDATE txn SET notes = ?, updated_at = now() WHERE id = ?", notes, txnId);
    }

    /** A transaction typed in by hand on a manual account. */
    @Transactional
    public long createManual(long userId, long accountId, LocalDate date, BigDecimal amount, String description) {
        AccountService.Account a = accounts.get(userId, accountId);
        if ("PLAID".equals(a.source())) throw ApiException.badRequest("Linked accounts get their transactions from the bank.");
        Long id = jdbc.queryForObject("""
                INSERT INTO txn (user_id, account_id, external_id, source, posted_date, amount, raw_description)
                VALUES (?, ?, 'manual:' || gen_random_uuid(), 'MANUAL', ?, ?, ?) RETURNING id
                """, Long.class, userId, accountId, date, amount, description == null ? "" : description);
        accounts.recomputeManualBalance(accountId);
        return id;
    }

    @Transactional
    public void deleteManual(long userId, long txnId) {
        Map<String, Object> t = txnRow(userId, txnId);
        if (!"MANUAL".equals(t.get("source"))) throw ApiException.badRequest("Only hand-entered transactions can be deleted.");
        loans.reversePayment(txnId);
        jdbc.update("DELETE FROM txn WHERE id = ?", txnId);
        accounts.recomputeManualBalance(((Number) t.get("account_id")).longValue());
    }

    // ------------------------------------------------------------------ after new transactions arrive

    /** Runs everything that should happen when new transactions land: rules, mirrors, paychecks. */
    @Transactional
    public void processNew(long userId, List<Long> newTxnIds) {
        if (newTxnIds.isEmpty()) return;
        applyRules(userId, newTxnIds);
        mirror(userId, newTxnIds);
        detectPaychecks(userId);
    }

    /** First matching rule (lowest priority number) wins, for transactions that aren't allocated yet. */
    public int applyRules(long userId, List<Long> txnIds) {
        List<Map<String, Object>> rules = jdbc.queryForList(
                "SELECT * FROM categorization_rule WHERE user_id = ? ORDER BY priority, id", userId);
        if (rules.isEmpty()) return 0;
        int applied = 0;
        for (Long id : txnIds) {
            Map<String, Object> t = txnRow(userId, id);
            boolean allocated = Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM envelope_entry WHERE txn_id = ? AND entry_type = 'SPEND')", Boolean.class, id));
            if (allocated || t.get("transfer_group_id") != null || "MIRROR".equals(t.get("source"))) continue;
            String text = (String.valueOf(t.get("merchant_name")) + " " + t.get("raw_description")).toLowerCase(Locale.ROOT);
            BigDecimal amount = (BigDecimal) t.get("amount");
            for (Map<String, Object> r : rules) {
                if (!text.contains(((String) r.get("pattern")).toLowerCase(Locale.ROOT))) continue;
                if (r.get("account_id") != null && ((Number) r.get("account_id")).longValue()
                        != ((Number) t.get("account_id")).longValue()) continue;
                if (r.get("amount_min") != null && amount.compareTo((BigDecimal) r.get("amount_min")) < 0) continue;
                if (r.get("amount_max") != null && amount.compareTo((BigDecimal) r.get("amount_max")) > 0) continue;
                if (Boolean.TRUE.equals(r.get("mark_as_transfer"))) {
                    markTransfer(userId, id);
                } else if (r.get("envelope_id") != null) {
                    allocate(userId, id, List.of(new Allocation(((Number) r.get("envelope_id")).longValue(), amount)));
                }
                applied++;
                break;
            }
        }
        return applied;
    }

    /**
     * Copies transfers seen in linked accounts into accounts that can't be linked (Apple Savings):
     * $500 leaving Wintrust as "APPLE GS SAVINGS" becomes an estimated +$500 in Apple Savings.
     */
    public void mirror(long userId, List<Long> txnIds) {
        List<Map<String, Object>> targets = jdbc.queryForList(
                "SELECT id, mirror_pattern FROM account WHERE user_id = ? AND mirror_pattern IS NOT NULL AND archived_at IS NULL",
                userId);
        if (targets.isEmpty()) return;
        java.util.Set<Long> touched = new java.util.HashSet<>();
        for (Long id : txnIds) {
            Map<String, Object> t = txnRow(userId, id);
            if ("MIRROR".equals(t.get("source")) || Boolean.TRUE.equals(t.get("pending"))) continue;
            String desc = t.get("merchant_name") + " " + t.get("raw_description");
            for (Map<String, Object> target : targets) {
                long targetId = ((Number) target.get("id")).longValue();
                if (targetId == ((Number) t.get("account_id")).longValue()) continue;
                if (!PlanningMath.mirrorMatches((String) target.get("mirror_pattern"), desc)) continue;
                int n = jdbc.update("""
                        INSERT INTO txn (user_id, account_id, external_id, source, posted_date, amount, raw_description, mirrored_from_id)
                        VALUES (?, ?, ?, 'MIRROR', ?, ?, ?, ?) ON CONFLICT (account_id, external_id) DO NOTHING
                        """, userId, targetId, "mirror:" + id, t.get("posted_date"),
                        ((BigDecimal) t.get("amount")).negate(), "Transfer (estimated from " + t.get("account_name") + ")", id);
                if (n > 0) touched.add(targetId);
            }
        }
        touched.forEach(accounts::recomputeManualBalance);
    }

    /**
     * Groups same-day deposits into main-envelope accounts into one paycheck (Wintrust remainder + $500 to
     * Capital One on the same Wednesday). A deposit counts if it matches the payroll pattern setting, or,
     * without one, if it looks like payroll/direct deposit and is at least the minimum amount.
     */
    public void detectPaychecks(long userId) {
        List<String> setting = jdbc.queryForList(
                "SELECT value FROM app_setting WHERE user_id = ? AND key = 'payroll_pattern'", String.class, userId);
        String pattern = setting.isEmpty() ? null : setting.get(0).toLowerCase(Locale.ROOT);
        List<Map<String, Object>> deposits = jdbc.queryForList("""
                SELECT t.id, t.posted_date, t.amount, COALESCE(t.merchant_name, '') || ' ' || t.raw_description AS text
                FROM txn t JOIN main_envelope m ON m.account_id = t.account_id AND m.archived_at IS NULL
                WHERE t.user_id = ? AND t.amount > 0 AND t.paycheck_id IS NULL AND t.pending = false
                  AND t.transfer_group_id IS NULL AND t.source = 'PLAID' AND t.posted_date >= current_date - 45
                """, userId);
        for (Map<String, Object> d : deposits) {
            String text = ((String) d.get("text")).toLowerCase(Locale.ROOT);
            boolean match = pattern != null
                    ? PlanningMath.mirrorMatches(pattern, text)
                    : ((BigDecimal) d.get("amount")).compareTo(paycheckMinimum) >= 0
                        && (text.contains("payroll") || text.contains("dir dep") || text.contains("direct dep")
                            || text.contains("dirdep") || text.contains(" ppd") || text.contains("salary"));
            if (!match) continue;
            Object date = d.get("posted_date");
            Long pay = jdbc.queryForObject("""
                    INSERT INTO paycheck (user_id, deposit_date, official_pay_date) VALUES (?, ?, ?::date + 2)
                    ON CONFLICT (user_id, deposit_date) DO UPDATE SET deposit_date = EXCLUDED.deposit_date
                    RETURNING id
                    """, Long.class, userId, date, date);
            jdbc.update("UPDATE txn SET paycheck_id = ? WHERE id = ?", pay, d.get("id"));
            jdbc.update("UPDATE paycheck SET net_total = (SELECT COALESCE(sum(amount), 0) FROM txn WHERE paycheck_id = ?) WHERE id = ?",
                    pay, pay);
        }
    }

    // ------------------------------------------------------------------ helpers

    Map<String, Object> txnRow(long userId, long txnId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT t.*, a.type AS account_type, COALESCE(a.display_name, a.name) AS account_name
                FROM txn t JOIN account a ON a.id = t.account_id WHERE t.id = ? AND t.user_id = ?
                """, txnId, userId);
        if (rows.isEmpty()) throw ApiException.notFound("Transaction");
        return rows.get(0);
    }

    private Map<String, Object> envelopeRow(long userId, long envelopeId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT e.* FROM envelope e JOIN main_envelope m ON m.id = e.main_envelope_id
                WHERE e.id = ? AND m.user_id = ? AND e.archived_at IS NULL
                """, envelopeId, userId);
        if (rows.isEmpty()) throw ApiException.notFound("Envelope");
        return rows.get(0);
    }
}
