package com.ledgeriq.budget;

import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Envelope budgeting. Main envelopes are accounts a paycheck lands in; receiving envelopes sit under them.
 * Envelope balances are always SUM(envelope_entry.amount). Ready to Assign = account balance - envelope balances.
 */
@Service
public class BudgetService {

    private static final Set<String> TYPES = Set.of("BILL", "SPENDING", "OUTBOUND", "CARD_PAYMENT", "LOAN_PAYMENT");
    private static final Set<String> TARGETS = Set.of("NONE", "MONTHLY", "PER_PAYCHECK", "BY_DATE");

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public BudgetService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record Envelope(long id, long mainEnvelopeId, String name, String type, Long destinationAccountId,
                           Long linkedCardAccountId, String targetType, BigDecimal targetAmount, LocalDate targetDate,
                           int sortOrder, BigDecimal balance, BigDecimal assignedThisMonth, BigDecimal spentThisMonth,
                           BigDecimal needed) {}

    public record MainEnvelope(long id, long accountId, String accountName, String name, int sortOrder,
                               BigDecimal accountBalance, BigDecimal envelopesTotal, BigDecimal readyToAssign,
                               List<Envelope> envelopes) {}

    public record Budget(List<MainEnvelope> mains, int uncategorizedCount) {}

    public record EnvelopeInput(Long mainEnvelopeId, String name, String type, Long destinationAccountId,
                                Long linkedCardAccountId, String targetType, BigDecimal targetAmount,
                                LocalDate targetDate, Integer sortOrder) {}

    public record AssignItem(long envelopeId, BigDecimal amount) {}

    public List<MainEnvelope> mains(long userId) {
        LocalDate monthStart = LocalDate.now(clock).withDayOfMonth(1);
        List<MainEnvelope> mains = jdbc.query("""
                SELECT m.id, m.account_id, COALESCE(a.display_name, a.name) AS account_name, m.name, m.sort_order,
                       COALESCE(a.current_balance, 0) AS balance
                FROM main_envelope m JOIN account a ON a.id = m.account_id
                WHERE m.user_id = ? AND m.archived_at IS NULL ORDER BY m.sort_order, m.id
                """, (rs, i) -> new MainEnvelope(rs.getLong("id"), rs.getLong("account_id"), rs.getString("account_name"),
                rs.getString("name"), rs.getInt("sort_order"), rs.getBigDecimal("balance"), null, null,
                new ArrayList<>()), userId);

        List<MainEnvelope> out = new ArrayList<>();
        for (MainEnvelope m : mains) {
            List<Envelope> envs = jdbc.query("""
                    SELECT e.*,
                           COALESCE((SELECT sum(amount) FROM envelope_entry WHERE envelope_id = e.id), 0) AS balance,
                           COALESCE((SELECT sum(amount) FROM envelope_entry WHERE envelope_id = e.id
                                     AND entry_type = 'ASSIGN' AND created_at >= ?::date), 0) AS assigned_month,
                           COALESCE((SELECT -sum(ee.amount) FROM envelope_entry ee JOIN txn t ON t.id = ee.txn_id
                                     WHERE ee.envelope_id = e.id AND ee.entry_type = 'SPEND' AND t.posted_date >= ?::date), 0) AS spent_month
                    FROM envelope e WHERE e.main_envelope_id = ? AND e.archived_at IS NULL
                    ORDER BY e.sort_order, e.id
                    """, (rs, i) -> {
                BigDecimal balance = rs.getBigDecimal("balance");
                BigDecimal target = rs.getBigDecimal("target_amount");
                BigDecimal assigned = rs.getBigDecimal("assigned_month");
                String targetType = rs.getString("target_type");
                BigDecimal needed = needed(targetType, target, assigned, balance, Db.date(rs, "target_date"));
                return new Envelope(rs.getLong("id"), rs.getLong("main_envelope_id"), rs.getString("name"),
                        rs.getString("type"), Db.nullableLong(rs, "destination_account_id"),
                        Db.nullableLong(rs, "linked_card_account_id"), targetType, Db.money(target),
                        Db.date(rs, "target_date"), rs.getInt("sort_order"), Db.money(balance), Db.money(assigned),
                        Db.money(rs, "spent_month"), Db.money(needed));
            }, monthStart, monthStart, m.id());
            BigDecimal total = envs.stream().map(Envelope::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
            out.add(new MainEnvelope(m.id(), m.accountId(), m.accountName(), m.name(), m.sortOrder(),
                    Db.money(m.accountBalance()), Db.money(total), Db.money(m.accountBalance().subtract(total)), envs));
        }
        return out;
    }

    public Budget budget(long userId) {
        Integer uncategorized = jdbc.queryForObject("""
                SELECT count(*) FROM txn t JOIN account a ON a.id = t.account_id
                WHERE t.user_id = ? AND t.transfer_group_id IS NULL AND t.source <> 'MIRROR' AND a.archived_at IS NULL
                  AND t.posted_date >= current_date - 60
                  AND (a.type = 'CREDIT' OR EXISTS (SELECT 1 FROM main_envelope m WHERE m.account_id = a.id AND m.archived_at IS NULL))
                  AND NOT (t.amount > 0 AND t.paycheck_id IS NOT NULL)
                  AND NOT EXISTS (SELECT 1 FROM envelope_entry ee WHERE ee.txn_id = t.id AND ee.entry_type = 'SPEND')
                """, Integer.class, userId);
        return new Budget(mains(userId), uncategorized == null ? 0 : uncategorized);
    }

    /** How much more this envelope wants right now to meet its target. */
    static BigDecimal needed(String targetType, BigDecimal target, BigDecimal assignedThisMonth, BigDecimal balance,
                             LocalDate targetDate) {
        if (target == null || "NONE".equals(targetType)) return BigDecimal.ZERO;
        BigDecimal n = switch (targetType) {
            case "MONTHLY" -> target.subtract(assignedThisMonth);
            case "PER_PAYCHECK" -> target;
            case "BY_DATE" -> target.subtract(balance);
            default -> BigDecimal.ZERO;
        };
        return n.max(BigDecimal.ZERO);
    }

    // ------------------------------------------------------------------ main envelopes

    @Transactional
    public long createMain(long userId, long accountId, String name) {
        Map<String, Object> a = jdbc.queryForMap("SELECT id, type, name FROM account WHERE id = ? AND user_id = ?",
                accountId, userId);
        if (!"DEPOSITORY".equals(a.get("type"))) throw ApiException.badRequest("A main envelope must be a bank account.");
        Integer existing = jdbc.queryForObject(
                "SELECT count(*) FROM main_envelope WHERE account_id = ? AND archived_at IS NULL", Integer.class, accountId);
        if (existing != null && existing > 0) throw ApiException.badRequest("That account is already a main envelope.");
        return jdbc.queryForObject("""
                INSERT INTO main_envelope (user_id, account_id, name, sort_order)
                VALUES (?, ?, ?, (SELECT COALESCE(max(sort_order), 0) + 1 FROM main_envelope WHERE user_id = ?)) RETURNING id
                """, Long.class, userId, accountId, name == null || name.isBlank() ? a.get("name") : name.trim(), userId);
    }

    public void renameMain(long userId, long id, String name, Integer sortOrder) {
        mainRow(userId, id);
        if (name != null && !name.isBlank()) jdbc.update("UPDATE main_envelope SET name = ? WHERE id = ?", name.trim(), id);
        if (sortOrder != null) jdbc.update("UPDATE main_envelope SET sort_order = ? WHERE id = ?", sortOrder, id);
    }

    /** Only once its envelopes are archived or moved; history stays. */
    public void archiveMain(long userId, long id) {
        mainRow(userId, id);
        Integer open = jdbc.queryForObject(
                "SELECT count(*) FROM envelope WHERE main_envelope_id = ? AND archived_at IS NULL", Integer.class, id);
        if (open != null && open > 0) {
            throw ApiException.badRequest("Move or archive its " + open + " envelope(s) first.");
        }
        jdbc.update("UPDATE main_envelope SET archived_at = now() WHERE id = ?", id);
    }

    // ------------------------------------------------------------------ envelopes

    @Transactional
    public long createEnvelope(long userId, EnvelopeInput in) {
        if (in.mainEnvelopeId() == null) throw ApiException.badRequest("Choose the main envelope it belongs to.");
        mainRow(userId, in.mainEnvelopeId());
        validate(in);
        return jdbc.queryForObject("""
                INSERT INTO envelope (main_envelope_id, name, type, destination_account_id, linked_card_account_id,
                    target_type, target_amount, target_date, sort_order)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, COALESCE(?, (SELECT COALESCE(max(sort_order), 0) + 1 FROM envelope WHERE main_envelope_id = ?)))
                RETURNING id
                """, Long.class, in.mainEnvelopeId(), in.name().trim(), in.type(), in.destinationAccountId(),
                in.linkedCardAccountId(), in.targetType() == null ? "NONE" : in.targetType(), in.targetAmount(),
                in.targetDate(), in.sortOrder(), in.mainEnvelopeId());
    }

    @Transactional
    public void updateEnvelope(long userId, long id, EnvelopeInput in) {
        Map<String, Object> e = envelopeRow(userId, id);
        EnvelopeInput merged = new EnvelopeInput(
                in.mainEnvelopeId() != null ? in.mainEnvelopeId() : ((Number) e.get("main_envelope_id")).longValue(),
                in.name() != null ? in.name() : (String) e.get("name"),
                in.type() != null ? in.type() : (String) e.get("type"),
                in.destinationAccountId() != null ? in.destinationAccountId() : toLong(e.get("destination_account_id")),
                in.linkedCardAccountId() != null ? in.linkedCardAccountId() : toLong(e.get("linked_card_account_id")),
                in.targetType() != null ? in.targetType() : (String) e.get("target_type"),
                in.targetAmount() != null ? in.targetAmount() : (BigDecimal) e.get("target_amount"),
                in.targetDate() != null ? in.targetDate()
                        : e.get("target_date") == null ? null : ((java.sql.Date) e.get("target_date")).toLocalDate(),
                in.sortOrder() != null ? in.sortOrder() : ((Number) e.get("sort_order")).intValue());
        validate(merged);
        if (merged.mainEnvelopeId().longValue() != ((Number) e.get("main_envelope_id")).longValue()) {
            mainRow(userId, merged.mainEnvelopeId());
        }
        jdbc.update("""
                UPDATE envelope SET main_envelope_id = ?, name = ?, type = ?, destination_account_id = ?,
                    linked_card_account_id = ?, target_type = ?, target_amount = ?, target_date = ?, sort_order = ?
                WHERE id = ?
                """, merged.mainEnvelopeId(), merged.name().trim(), merged.type(), merged.destinationAccountId(),
                merged.linkedCardAccountId(), merged.targetType(), merged.targetAmount(), merged.targetDate(),
                merged.sortOrder(), id);
    }

    /** Archives an envelope. Any money left in it must go to another envelope (or back to Ready to Assign). */
    @Transactional
    public void archiveEnvelope(long userId, long id, Long moveBalanceTo) {
        envelopeRow(userId, id);
        BigDecimal balance = balance(id);
        if (balance.signum() != 0) {
            if (moveBalanceTo != null) {
                move(userId, id, moveBalanceTo, balance);
            } else {
                jdbc.update("INSERT INTO envelope_entry (envelope_id, entry_type, amount, note) VALUES (?, 'ASSIGN', ?, 'Returned on archive')",
                        id, balance.negate());
            }
        }
        jdbc.update("UPDATE envelope SET archived_at = now() WHERE id = ?", id);
    }

    // ------------------------------------------------------------------ money in and between envelopes

    /** Gives money from a main envelope's Ready to Assign to its envelopes (negative amounts take it back). */
    @Transactional
    public void assign(long userId, long mainEnvelopeId, List<AssignItem> items, Long paycheckId) {
        mainRow(userId, mainEnvelopeId);
        BigDecimal total = BigDecimal.ZERO;
        for (AssignItem it : items) {
            Map<String, Object> e = envelopeRow(userId, it.envelopeId());
            if (((Number) e.get("main_envelope_id")).longValue() != mainEnvelopeId) {
                throw ApiException.badRequest("Envelope " + e.get("name") + " belongs to another main envelope.");
            }
            total = total.add(it.amount());
        }
        BigDecimal ready = readyToAssign(mainEnvelopeId);
        if (total.compareTo(ready.add(new BigDecimal("0.005"))) > 0) {
            throw ApiException.badRequest("Only $" + ready.setScale(2, java.math.RoundingMode.HALF_UP)
                    + " is ready to assign; this assigns $" + total.setScale(2, java.math.RoundingMode.HALF_UP) + ".");
        }
        for (AssignItem it : items) {
            if (it.amount().signum() == 0) continue;
            jdbc.update("INSERT INTO envelope_entry (envelope_id, entry_type, amount, paycheck_id) VALUES (?, 'ASSIGN', ?, ?)",
                    it.envelopeId(), it.amount(), paycheckId);
        }
    }

    @Transactional
    public void move(long userId, long fromId, long toId, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) throw ApiException.badRequest("Move a positive amount.");
        if (fromId == toId) throw ApiException.badRequest("Pick two different envelopes.");
        Map<String, Object> from = envelopeRow(userId, fromId);
        Map<String, Object> to = envelopeRow(userId, toId);
        if (((Number) from.get("main_envelope_id")).longValue() != ((Number) to.get("main_envelope_id")).longValue()) {
            throw ApiException.badRequest("Envelopes in different accounts can't trade money directly. "
                    + "Transfer it at the bank; the app will see it arrive.");
        }
        jdbc.update("INSERT INTO envelope_entry (envelope_id, entry_type, amount, related_envelope_id) VALUES (?, 'MOVE', ?, ?)",
                fromId, amount.negate(), toId);
        jdbc.update("INSERT INTO envelope_entry (envelope_id, entry_type, amount, related_envelope_id) VALUES (?, 'MOVE', ?, ?)",
                toId, amount, fromId);
    }

    /** The most recent assignment batch for this main envelope, for the "Same as last time" button. */
    public List<AssignItem> lastAssignment(long userId, long mainEnvelopeId) {
        mainRow(userId, mainEnvelopeId);
        return jdbc.query("""
                SELECT ee.envelope_id, sum(ee.amount) AS amount FROM envelope_entry ee
                JOIN envelope e ON e.id = ee.envelope_id
                WHERE e.main_envelope_id = ? AND e.archived_at IS NULL AND ee.entry_type = 'ASSIGN' AND ee.note IS NULL
                  AND ee.created_at = (SELECT max(x.created_at) FROM envelope_entry x JOIN envelope y ON y.id = x.envelope_id
                                       WHERE y.main_envelope_id = ? AND x.entry_type = 'ASSIGN' AND x.note IS NULL AND x.amount > 0)
                GROUP BY ee.envelope_id HAVING sum(ee.amount) > 0
                """, (rs, i) -> new AssignItem(rs.getLong("envelope_id"), Db.money(rs, "amount")),
                mainEnvelopeId, mainEnvelopeId);
    }

    BigDecimal readyToAssign(long mainEnvelopeId) {
        return jdbc.queryForObject("""
                SELECT COALESCE(a.current_balance, 0) - COALESCE((SELECT sum(ee.amount) FROM envelope_entry ee
                    JOIN envelope e ON e.id = ee.envelope_id WHERE e.main_envelope_id = m.id), 0)
                FROM main_envelope m JOIN account a ON a.id = m.account_id WHERE m.id = ?
                """, BigDecimal.class, mainEnvelopeId);
    }

    BigDecimal balance(long envelopeId) {
        return jdbc.queryForObject("SELECT COALESCE(sum(amount), 0) FROM envelope_entry WHERE envelope_id = ?",
                BigDecimal.class, envelopeId);
    }

    private void validate(EnvelopeInput in) {
        if (in.name() == null || in.name().isBlank()) throw ApiException.badRequest("Give the envelope a name.");
        if (in.type() == null || !TYPES.contains(in.type())) {
            throw ApiException.badRequest("Type must be one of " + TYPES + ".");
        }
        if (in.targetType() != null && !TARGETS.contains(in.targetType())) {
            throw ApiException.badRequest("Target must be one of " + TARGETS + ".");
        }
        if ("CARD_PAYMENT".equals(in.type()) && in.linkedCardAccountId() == null) {
            throw ApiException.badRequest("Pick the card this envelope pays.");
        }
        if ("BY_DATE".equals(in.targetType()) && in.targetDate() == null) {
            throw ApiException.badRequest("A by-date target needs a date.");
        }
    }

    private Map<String, Object> mainRow(long userId, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM main_envelope WHERE id = ? AND user_id = ? AND archived_at IS NULL", id, userId);
        if (rows.isEmpty()) throw ApiException.notFound("Main envelope");
        return rows.get(0);
    }

    private Map<String, Object> envelopeRow(long userId, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT e.* FROM envelope e JOIN main_envelope m ON m.id = e.main_envelope_id
                WHERE e.id = ? AND m.user_id = ? AND e.archived_at IS NULL
                """, id, userId);
        if (rows.isEmpty()) throw ApiException.notFound("Envelope");
        return rows.get(0);
    }

    private static Long toLong(Object o) {
        return o == null ? null : ((Number) o).longValue();
    }
}
