package com.ledgeriq.plaid;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgeriq.config.AppConfig.Keys;
import com.ledgeriq.security.Crypto;
import com.ledgeriq.transactions.TransactionService;
import com.ledgeriq.web.ApiException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Plaid Link, token exchange and transaction sync (/transactions/sync with a stored cursor).
 * Plaid amounts are positive for money leaving the account; LedgerIQ stores the opposite sign.
 */
@Service
public class PlaidService {

    private static final Logger log = LoggerFactory.getLogger(PlaidService.class);

    private final PlaidClient plaid;
    private final JdbcTemplate jdbc;
    private final Keys keys;
    private final TransactionService txns;
    private final String webhookUrl;
    private final String redirectUri;

    public PlaidService(PlaidClient plaid, JdbcTemplate jdbc, Keys keys, TransactionService txns,
                        @Value("${plaid.webhook-url}") String webhookUrl,
                        @Value("${plaid.redirect-uri}") String redirectUri) {
        this.plaid = plaid;
        this.jdbc = jdbc;
        this.keys = keys;
        this.txns = txns;
        this.webhookUrl = webhookUrl;
        this.redirectUri = redirectUri;
    }

    public record SyncResult(int added, int modified, int removed) {}

    /** Link token for connecting a new bank, or (with institutionId) for re-authenticating an existing one. */
    public String createLinkToken(long userId, Long institutionId) {
        Map<String, Object> body = new HashMap<>();
        body.put("client_name", "LedgerIQ");
        body.put("language", "en");
        body.put("country_codes", List.of("US"));
        body.put("user", Map.of("client_user_id", "ledgeriq-user-" + userId));
        if (!webhookUrl.isBlank()) body.put("webhook", webhookUrl);
        if (!redirectUri.isBlank()) body.put("redirect_uri", redirectUri);
        if (institutionId != null) {
            // Update mode: fixes a broken login without using up another Item.
            body.put("access_token", accessToken(userId, institutionId));
        } else {
            body.put("products", List.of("transactions"));
            body.put("transactions", Map.of("days_requested", 730));
        }
        return plaid.post("/link/token/create", body).path("link_token").asText();
    }

    /** Called after Plaid Link succeeds. Stores the encrypted access token, then pulls accounts and history. */
    public long exchange(long userId, String publicToken, String institutionName) {
        JsonNode res = plaid.post("/item/public_token/exchange", Map.of("public_token", publicToken));
        String accessToken = res.path("access_token").asText();
        String itemId = res.path("item_id").asText();
        Long id = jdbc.queryForObject("""
                INSERT INTO institution (user_id, name, source, plaid_item_id, access_token_enc)
                VALUES (?, ?, 'PLAID', ?, ?)
                ON CONFLICT (plaid_item_id) DO UPDATE SET access_token_enc = EXCLUDED.access_token_enc, status = 'OK'
                RETURNING id
                """, Long.class, userId, institutionName == null || institutionName.isBlank() ? "Bank" : institutionName,
                itemId, Crypto.encrypt(accessToken, keys.tokenKey()));
        refreshAccounts(userId, id);
        try {
            sync(id);
        } catch (RuntimeException e) {
            // New Items often aren't ready for a few seconds; the webhook or the next scheduled sync will catch up.
            log.warn("Initial sync for institution {} deferred: {}", id, e.getMessage());
        }
        return id;
    }

    /** After a successful update-mode Link, the login works again. */
    public void markRepaired(long userId, long institutionId) {
        jdbc.update("UPDATE institution SET status = 'OK', status_detail = NULL WHERE id = ? AND user_id = ?",
                institutionId, userId);
        sync(institutionId);
    }

    public SyncResult sync(long institutionId) {
        Map<String, Object> inst = jdbc.queryForMap("SELECT * FROM institution WHERE id = ?", institutionId);
        long userId = ((Number) inst.get("user_id")).longValue();
        Long logId = jdbc.queryForObject("INSERT INTO sync_log (institution_id) VALUES (?) RETURNING id", Long.class, institutionId);
        String cursor = (String) inst.get("sync_cursor");
        String accessToken = Crypto.decrypt((String) inst.get("access_token_enc"), keys.tokenKey());
        int added = 0, modified = 0, removed = 0;
        List<Long> newIds = new ArrayList<>();
        try {
            boolean more = true;
            while (more) {
                Map<String, Object> body = new HashMap<>();
                body.put("access_token", accessToken);
                body.put("count", 500);
                if (cursor != null) body.put("cursor", cursor);
                JsonNode res = plaid.post("/transactions/sync", body);
                Map<String, Long> accountIds = accountIdMap(userId);
                for (JsonNode t : res.path("added")) {
                    Long id = upsertTxn(userId, accountIds, t);
                    if (id != null) {
                        newIds.add(id);
                        added++;
                    }
                }
                for (JsonNode t : res.path("modified")) {
                    if (upsertTxn(userId, accountIds, t) != null) modified++;
                }
                for (JsonNode t : res.path("removed")) {
                    removed += jdbc.update("DELETE FROM txn WHERE external_id = ? AND source = 'PLAID' AND user_id = ?",
                            t.path("transaction_id").asText(), userId);
                }
                cursor = res.path("next_cursor").asText();
                more = res.path("has_more").asBoolean(false);
            }
            jdbc.update("UPDATE institution SET sync_cursor = ?, last_synced_at = now(), status = 'OK', status_detail = NULL WHERE id = ?",
                    cursor, institutionId);
            refreshAccounts(userId, institutionId);
            txns.processNew(userId, newIds);
            jdbc.update("UPDATE sync_log SET finished_at = now(), added = ?, modified = ?, removed = ? WHERE id = ?",
                    added, modified, removed, logId);
            return new SyncResult(added, modified, removed);
        } catch (PlaidClient.PlaidException e) {
            String status = "ITEM_LOGIN_REQUIRED".equals(e.code()) || "PENDING_EXPIRATION".equals(e.code())
                    ? "LOGIN_REQUIRED" : "ERROR";
            jdbc.update("UPDATE institution SET status = ?, status_detail = ? WHERE id = ?", status, e.getMessage(), institutionId);
            jdbc.update("UPDATE sync_log SET finished_at = now(), error = ? WHERE id = ?", e.code() + ": " + e.getMessage(), logId);
            if ("LOGIN_REQUIRED".equals(status)) {
                jdbc.update("""
                        INSERT INTO alert (user_id, type, severity, message, dedupe_key) VALUES (?, 'CONNECTION', 'CRITICAL', ?, ?)
                        ON CONFLICT (user_id, dedupe_key) DO UPDATE SET resolved_at = NULL, read_at = NULL, created_at = now()
                        """, userId, inst.get("name") + " needs you to sign in again.", "login:" + institutionId);
            }
            throw e;
        }
    }

    public void syncAll() {
        for (Long id : jdbc.queryForList("SELECT id FROM institution WHERE source = 'PLAID' AND access_token_enc IS NOT NULL", Long.class)) {
            try {
                sync(id);
            } catch (RuntimeException e) {
                log.warn("Sync failed for institution {}: {}", id, e.getMessage());
            }
        }
    }

    /** Plaid tells us new data is ready; we only use it as a hint to sync (no data is trusted from the webhook). */
    public void handleWebhook(JsonNode body) {
        String type = body.path("webhook_type").asText();
        String code = body.path("webhook_code").asText();
        String itemId = body.path("item_id").asText();
        List<Long> ids = jdbc.queryForList("SELECT id FROM institution WHERE plaid_item_id = ?", Long.class, itemId);
        if (ids.isEmpty()) return;
        if ("TRANSACTIONS".equals(type) && ("SYNC_UPDATES_AVAILABLE".equals(code) || "DEFAULT_UPDATE".equals(code))) {
            try {
                sync(ids.get(0));
            } catch (RuntimeException e) {
                log.warn("Webhook sync failed: {}", e.getMessage());
            }
        } else if ("ITEM".equals(type) && ("ERROR".equals(code) || "PENDING_EXPIRATION".equals(code)
                || "PENDING_DISCONNECT".equals(code))) {
            jdbc.update("UPDATE institution SET status = 'LOGIN_REQUIRED', status_detail = ? WHERE id = ?",
                    code, ids.get(0));
        }
    }

    // ------------------------------------------------------------------ internals

    private void refreshAccounts(long userId, long institutionId) {
        Map<String, Object> inst = jdbc.queryForMap("SELECT access_token_enc FROM institution WHERE id = ?", institutionId);
        String accessToken = Crypto.decrypt((String) inst.get("access_token_enc"), keys.tokenKey());
        JsonNode res = plaid.post("/accounts/get", Map.of("access_token", accessToken));
        for (JsonNode a : res.path("accounts")) {
            String type = switch (a.path("type").asText()) {
                case "depository" -> "DEPOSITORY";
                case "credit" -> "CREDIT";
                case "loan" -> "LOAN";
                case "investment", "brokerage" -> "INVESTMENT";
                default -> "OTHER";
            };
            JsonNode b = a.path("balances");
            jdbc.update("""
                    INSERT INTO account (user_id, institution_id, plaid_account_id, name, mask, type, subtype, source,
                        current_balance, available_balance, credit_limit, balance_as_of, freshness)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'PLAID', ?, ?, ?, now(), 'LIVE')
                    ON CONFLICT (plaid_account_id) DO UPDATE SET name = EXCLUDED.name, mask = EXCLUDED.mask,
                        current_balance = EXCLUDED.current_balance, available_balance = EXCLUDED.available_balance,
                        credit_limit = EXCLUDED.credit_limit, balance_as_of = now(), freshness = 'LIVE'
                    """, userId, institutionId, a.path("account_id").asText(),
                    a.path("official_name").isTextual() ? a.path("official_name").asText() : a.path("name").asText(),
                    a.path("mask").isTextual() ? a.path("mask").asText() : null, type,
                    a.path("subtype").isTextual() ? a.path("subtype").asText() : null,
                    decimal(b.path("current")), decimal(b.path("available")), decimal(b.path("limit")));
        }
        jdbc.update("""
                UPDATE account a SET last_activity_date = (SELECT max(posted_date) FROM txn WHERE account_id = a.id)
                WHERE institution_id = ?
                """, institutionId);
    }

    private Map<String, Long> accountIdMap(long userId) {
        Map<String, Long> m = new HashMap<>();
        jdbc.query("SELECT id, plaid_account_id FROM account WHERE user_id = ? AND plaid_account_id IS NOT NULL",
                rs -> { m.put(rs.getString("plaid_account_id"), rs.getLong("id")); }, userId);
        return m;
    }

    /** Inserts or updates one Plaid transaction. Returns the id for newly inserted rows, the id for updates, or null. */
    private Long upsertTxn(long userId, Map<String, Long> accountIds, JsonNode t) {
        Long accountId = accountIds.get(t.path("account_id").asText());
        if (accountId == null) return null;
        BigDecimal amount = new BigDecimal(t.path("amount").asText("0")).negate();
        LocalDate date = LocalDate.parse(t.path("date").asText());
        LocalDate authorized = t.path("authorized_date").isTextual() ? LocalDate.parse(t.path("authorized_date").asText()) : null;
        String merchant = t.path("merchant_name").isTextual() ? t.path("merchant_name").asText() : null;
        String name = t.path("name").asText("");
        String category = t.path("personal_finance_category").path("primary").isTextual()
                ? t.path("personal_finance_category").path("primary").asText().toLowerCase(Locale.ROOT).replace('_', ' ')
                : null;
        boolean pending = t.path("pending").asBoolean(false);
        Long id = jdbc.queryForObject("""
                INSERT INTO txn (user_id, account_id, external_id, source, posted_date, authorized_date, amount,
                    merchant_name, raw_description, plaid_category, pending)
                VALUES (?, ?, ?, 'PLAID', ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (account_id, external_id) DO UPDATE SET posted_date = EXCLUDED.posted_date,
                    authorized_date = EXCLUDED.authorized_date, amount = EXCLUDED.amount,
                    merchant_name = EXCLUDED.merchant_name, raw_description = EXCLUDED.raw_description,
                    plaid_category = EXCLUDED.plaid_category, pending = EXCLUDED.pending, updated_at = now()
                RETURNING id
                """, Long.class, userId, accountId, t.path("transaction_id").asText(), date, authorized, amount,
                merchant, name, category, pending);

        // A posted transaction replaces its pending version: keep the envelope choice that was made for it.
        String pendingId = t.path("pending_transaction_id").isTextual() ? t.path("pending_transaction_id").asText() : null;
        if (pendingId != null) {
            List<Long> old = jdbc.queryForList("SELECT id FROM txn WHERE external_id = ? AND account_id = ?",
                    Long.class, pendingId, accountId);
            if (!old.isEmpty()) {
                jdbc.update("UPDATE envelope_entry SET txn_id = ? WHERE txn_id = ?", id, old.get(0));
                jdbc.update("UPDATE loan_entry SET txn_id = ? WHERE txn_id = ?", id, old.get(0));
                jdbc.update("""
                        UPDATE txn n SET notes = COALESCE(n.notes, o.notes), transfer_group_id = COALESCE(n.transfer_group_id, o.transfer_group_id)
                        FROM txn o WHERE n.id = ? AND o.id = ?
                        """, id, old.get(0));
            }
        }
        return id;
    }

    private String accessToken(long userId, long institutionId) {
        List<String> enc = jdbc.queryForList(
                "SELECT access_token_enc FROM institution WHERE id = ? AND user_id = ? AND source = 'PLAID'",
                String.class, institutionId, userId);
        if (enc.isEmpty() || enc.get(0) == null) throw ApiException.notFound("Linked bank");
        return Crypto.decrypt(enc.get(0), keys.tokenKey());
    }

    private static BigDecimal decimal(JsonNode n) {
        return n.isNumber() ? n.decimalValue() : null;
    }
}
