package com.ledgeriq.accounts;

import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

@Service
public class AccountService {

    private final JdbcTemplate jdbc;

    public AccountService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Account(long id, Long institutionId, String institutionName, String institutionStatus,
                          String name, String displayName, String mask, String type, String subtype, String source,
                          BigDecimal currentBalance, BigDecimal availableBalance, BigDecimal creditLimit,
                          OffsetDateTime balanceAsOf, String freshness, BigDecimal openingBalance,
                          LocalDate openingDate, String mirrorPattern, boolean hidden, LocalDate lastActivityDate,
                          CardDetail card) {}

    public record CardDetail(BigDecimal apr, BigDecimal promoApr, LocalDate promoEndDate,
                             BigDecimal statementBalance, LocalDate statementDate, LocalDate dueDate,
                             BigDecimal minimumPayment, Boolean autopayEnabled) {}

    private static final String SELECT = """
            SELECT a.*, i.name AS institution_name, i.status AS institution_status,
                   c.apr, c.promo_apr, c.promo_end_date, c.statement_balance, c.statement_date, c.due_date,
                   c.minimum_payment, c.autopay_enabled, c.account_id AS card_account_id
            FROM account a
            LEFT JOIN institution i ON i.id = a.institution_id
            LEFT JOIN credit_card_detail c ON c.account_id = a.id
            """;

    private static final RowMapper<Account> MAPPER = (rs, i) -> new Account(
            rs.getLong("id"), Db.nullableLong(rs, "institution_id"), rs.getString("institution_name"),
            rs.getString("institution_status"), rs.getString("name"), rs.getString("display_name"),
            rs.getString("mask"), rs.getString("type"), rs.getString("subtype"), rs.getString("source"),
            Db.money(rs, "current_balance"), Db.money(rs, "available_balance"), Db.money(rs, "credit_limit"),
            Db.ts(rs, "balance_as_of"), rs.getString("freshness"), Db.money(rs, "opening_balance"),
            Db.date(rs, "opening_date"), rs.getString("mirror_pattern"), rs.getBoolean("is_hidden"),
            Db.date(rs, "last_activity_date"),
            rs.getObject("card_account_id") == null ? null : new CardDetail(
                    rs.getBigDecimal("apr"), rs.getBigDecimal("promo_apr"), Db.date(rs, "promo_end_date"),
                    Db.money(rs, "statement_balance"), Db.date(rs, "statement_date"), Db.date(rs, "due_date"),
                    Db.money(rs, "minimum_payment"), (Boolean) rs.getObject("autopay_enabled")));

    public List<Account> list(long userId) {
        return jdbc.query(SELECT + " WHERE a.user_id = ? AND a.archived_at IS NULL "
                + "ORDER BY CASE a.type WHEN 'DEPOSITORY' THEN 0 WHEN 'CREDIT' THEN 1 WHEN 'INVESTMENT' THEN 2 "
                + "WHEN 'LOAN' THEN 3 ELSE 4 END, a.id", MAPPER, userId);
    }

    public Account get(long userId, long id) {
        List<Account> rows = jdbc.query(SELECT + " WHERE a.user_id = ? AND a.id = ?", MAPPER, userId, id);
        if (rows.isEmpty()) throw ApiException.notFound("Account");
        return rows.get(0);
    }

    /** Institution row for accounts that aren't from Plaid. */
    public long manualInstitution(long userId, String name, String source) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM institution WHERE user_id = ? AND name = ? AND source = ?", Long.class, userId, name, source);
        if (!ids.isEmpty()) return ids.get(0);
        return jdbc.queryForObject("INSERT INTO institution (user_id, name, source) VALUES (?, ?, ?) RETURNING id",
                Long.class, userId, name, source);
    }

    /**
     * Balance of a manual or file-import account: its opening balance (the balance at the END of the opening date)
     * plus every transaction dated after it.
     * Freshness is ESTIMATED while mirrored (not yet confirmed) rows exist after the latest import.
     */
    public void recomputeManualBalance(long accountId) {
        jdbc.update("""
                UPDATE account a SET
                    -- Cards report what is owed (positive), so purchases (negative) increase it.
                    current_balance = CASE WHEN a.type = 'CREDIT'
                        THEN COALESCE(a.opening_balance, 0) - COALESCE(t.total, 0)
                        ELSE COALESCE(a.opening_balance, 0) + COALESCE(t.total, 0) END,
                    balance_as_of = now(),
                    freshness = CASE WHEN EXISTS (
                            SELECT 1 FROM txn m WHERE m.account_id = a.id AND m.source = 'MIRROR'
                              AND m.posted_date > COALESCE(a.opening_date, DATE '1900-01-01')
                              AND m.posted_date > COALESCE((SELECT max(posted_date) FROM txn x
                                   WHERE x.account_id = a.id AND x.source = 'FILE_IMPORT'), DATE '1900-01-01'))
                        THEN 'ESTIMATED' ELSE 'CONFIRMED' END,
                    last_activity_date = (SELECT max(posted_date) FROM txn WHERE account_id = a.id)
                FROM (SELECT sum(amount) AS total FROM txn x JOIN account aa ON aa.id = x.account_id
                      WHERE x.account_id = ? AND x.posted_date > COALESCE(aa.opening_date, DATE '1900-01-01')) t
                WHERE a.id = ? AND a.source IN ('MANUAL','FILE_IMPORT') AND a.type <> 'LOAN'
                """, accountId, accountId);
    }

    public void snapshotAll(LocalDate today) {
        jdbc.update("""
                INSERT INTO balance_snapshot (account_id, snapshot_date, balance, credit_limit)
                SELECT id, ?, current_balance, credit_limit FROM account
                WHERE archived_at IS NULL AND current_balance IS NOT NULL
                ON CONFLICT (account_id, snapshot_date)
                DO UPDATE SET balance = EXCLUDED.balance, credit_limit = EXCLUDED.credit_limit
                """, today);
    }
}
