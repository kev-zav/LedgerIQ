package com.ledgeriq.accounts;

import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AccountController {

    private static final Set<String> TYPES = Set.of("DEPOSITORY", "CREDIT", "LOAN", "INVESTMENT", "OTHER");

    private final JdbcTemplate jdbc;
    private final AccountService accounts;
    private final Clock clock;

    public AccountController(JdbcTemplate jdbc, AccountService accounts, Clock clock) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.clock = clock;
    }

    public record NewManualAccount(String name, String type, String subtype, BigDecimal openingBalance,
                                   LocalDate openingDate, BigDecimal creditLimit, String mirrorPattern,
                                   Boolean fileImport) {}

    public record AccountPatch(String displayName, Boolean hidden, String mirrorPattern, BigDecimal creditLimit,
                               BigDecimal openingBalance, LocalDate openingDate) {}

    public record CardDetailBody(BigDecimal apr, BigDecimal promoApr, LocalDate promoEndDate,
                                 BigDecimal statementBalance, LocalDate statementDate, LocalDate dueDate,
                                 BigDecimal minimumPayment, Boolean autopayEnabled) {}

    public record Snapshot(LocalDate date, BigDecimal balance) {}

    @GetMapping("/api/accounts")
    public List<AccountService.Account> list(HttpServletRequest req) {
        return accounts.list(Db.userId(req));
    }

    /**
     * An account LedgerIQ can't reach through Plaid, e.g. Apple Savings or Apple Card.
     * With fileImport=true it accepts Wallet CSV exports; mirrorPattern copies matching transfers
     * from your other accounts (e.g. "apple savings") so the balance stays current between imports.
     */
    @PostMapping("/api/accounts/manual")
    @Transactional
    public AccountService.Account createManual(@RequestBody NewManualAccount body, HttpServletRequest req) {
        long userId = Db.userId(req);
        if (body.name() == null || body.name().isBlank()) throw ApiException.badRequest("Give the account a name.");
        String type = body.type() == null ? "DEPOSITORY" : body.type().toUpperCase();
        if (!TYPES.contains(type)) throw ApiException.badRequest("Unknown account type " + body.type());
        String source = Boolean.TRUE.equals(body.fileImport()) ? "FILE_IMPORT" : "MANUAL";
        long inst = accounts.manualInstitution(userId, source.equals("FILE_IMPORT") ? "File import" : "Manual", source);
        LocalDate openingDate = body.openingDate() == null ? LocalDate.now(clock) : body.openingDate();
        Long id = jdbc.queryForObject("""
                INSERT INTO account (user_id, institution_id, name, type, subtype, source, opening_balance,
                    opening_date, credit_limit, mirror_pattern, current_balance, balance_as_of, freshness)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), 'CONFIRMED') RETURNING id
                """, Long.class, userId, inst, body.name().trim(), type, body.subtype(), source,
                Db.orZero(body.openingBalance()), openingDate, body.creditLimit(), blankToNull(body.mirrorPattern()),
                Db.orZero(body.openingBalance()));
        return accounts.get(userId, id);
    }

    @PatchMapping("/api/accounts/{id}")
    @Transactional
    public AccountService.Account patch(@PathVariable long id, @RequestBody AccountPatch body, HttpServletRequest req) {
        long userId = Db.userId(req);
        AccountService.Account a = accounts.get(userId, id);
        boolean manual = !"PLAID".equals(a.source());
        if (body.displayName() != null) {
            jdbc.update("UPDATE account SET display_name = ? WHERE id = ?", blankToNull(body.displayName()), id);
        }
        if (body.hidden() != null) {
            jdbc.update("UPDATE account SET is_hidden = ? WHERE id = ?", body.hidden(), id);
        }
        if (body.mirrorPattern() != null) {
            jdbc.update("UPDATE account SET mirror_pattern = ? WHERE id = ?", blankToNull(body.mirrorPattern()), id);
        }
        if (manual && body.creditLimit() != null) {
            jdbc.update("UPDATE account SET credit_limit = ? WHERE id = ?", body.creditLimit(), id);
        }
        if (manual && body.openingBalance() != null) {
            jdbc.update("UPDATE account SET opening_balance = ? WHERE id = ?", body.openingBalance(), id);
        }
        if (manual && body.openingDate() != null) {
            jdbc.update("UPDATE account SET opening_date = ? WHERE id = ?", body.openingDate(), id);
        }
        if (manual) accounts.recomputeManualBalance(id);
        return accounts.get(userId, id);
    }

    /** APR, due date and minimum payment. Plaid's Trial plan may not provide these, so they can be entered once. */
    @PutMapping("/api/accounts/{id}/card")
    public AccountService.Account cardDetail(@PathVariable long id, @RequestBody CardDetailBody b, HttpServletRequest req) {
        long userId = Db.userId(req);
        AccountService.Account a = accounts.get(userId, id);
        if (!"CREDIT".equals(a.type())) throw ApiException.badRequest("Only credit cards have card details.");
        jdbc.update("""
                INSERT INTO credit_card_detail (account_id, apr, promo_apr, promo_end_date, statement_balance,
                    statement_date, due_date, minimum_payment, autopay_enabled, source)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'MANUAL')
                ON CONFLICT (account_id) DO UPDATE SET apr = EXCLUDED.apr, promo_apr = EXCLUDED.promo_apr,
                    promo_end_date = EXCLUDED.promo_end_date, statement_balance = EXCLUDED.statement_balance,
                    statement_date = EXCLUDED.statement_date, due_date = EXCLUDED.due_date,
                    minimum_payment = EXCLUDED.minimum_payment, autopay_enabled = EXCLUDED.autopay_enabled
                """, id, b.apr(), b.promoApr(), b.promoEndDate(), b.statementBalance(), b.statementDate(),
                b.dueDate(), b.minimumPayment(), b.autopayEnabled());
        return accounts.get(userId, id);
    }

    @GetMapping("/api/accounts/{id}/snapshots")
    public List<Snapshot> snapshots(@PathVariable long id, @RequestParam(defaultValue = "180") int days,
                                    HttpServletRequest req) {
        accounts.get(Db.userId(req), id);
        return jdbc.query("SELECT snapshot_date, balance FROM balance_snapshot WHERE account_id = ? "
                        + "AND snapshot_date >= ? ORDER BY snapshot_date",
                (rs, i) -> new Snapshot(Db.date(rs, "snapshot_date"), Db.money(rs, "balance")),
                id, LocalDate.now(clock).minusDays(days));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
