package com.ledgeriq.plaid;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.ResponseEntity;

@RestController
public class PlaidController {

    private final PlaidService plaid;
    private final PlaidClient client;
    private final JdbcTemplate jdbc;

    public PlaidController(PlaidService plaid, PlaidClient client, JdbcTemplate jdbc) {
        this.plaid = plaid;
        this.client = client;
        this.jdbc = jdbc;
    }

    public record LinkTokenRequest(Long institutionId) {}

    public record ExchangeRequest(String publicToken, String institutionName) {}

    public record Institution(long id, String name, String source, String status, String statusDetail,
                              OffsetDateTime lastSyncedAt, int accountCount) {}

    @GetMapping("/api/plaid/status")
    public Map<String, Object> status(HttpServletRequest req) {
        Integer items = jdbc.queryForObject(
                "SELECT count(*) FROM institution WHERE user_id = ? AND source = 'PLAID'", Integer.class, Db.userId(req));
        return Map.of("configured", client.configured(), "itemsUsed", items == null ? 0 : items);
    }

    @PostMapping("/api/plaid/link-token")
    public Map<String, String> linkToken(@RequestBody(required = false) LinkTokenRequest body, HttpServletRequest req) {
        return Map.of("linkToken", plaid.createLinkToken(Db.userId(req), body == null ? null : body.institutionId()));
    }

    @PostMapping("/api/plaid/exchange")
    public Map<String, Long> exchange(@RequestBody ExchangeRequest body, HttpServletRequest req) {
        if (body.publicToken() == null) throw ApiException.badRequest("Missing public token.");
        return Map.of("institutionId", plaid.exchange(Db.userId(req), body.publicToken(), body.institutionName()));
    }

    @PostMapping("/api/plaid/institutions/{id}/repaired")
    public Map<String, Boolean> repaired(@PathVariable long id, HttpServletRequest req) {
        plaid.markRepaired(Db.userId(req), id);
        return Map.of("ok", true);
    }

    @PostMapping("/api/plaid/institutions/{id}/sync")
    public PlaidService.SyncResult sync(@PathVariable long id, HttpServletRequest req) {
        Integer owned = jdbc.queryForObject("SELECT count(*) FROM institution WHERE id = ? AND user_id = ? AND source = 'PLAID'",
                Integer.class, id, Db.userId(req));
        if (owned == null || owned == 0) throw ApiException.notFound("Linked bank");
        return plaid.sync(id);
    }

    @GetMapping("/api/institutions")
    public List<Institution> institutions(HttpServletRequest req) {
        return jdbc.query("""
                SELECT i.*, (SELECT count(*) FROM account a WHERE a.institution_id = i.id AND a.archived_at IS NULL) AS n
                FROM institution i WHERE i.user_id = ? ORDER BY i.source, i.name
                """, (rs, i) -> new Institution(rs.getLong("id"), rs.getString("name"), rs.getString("source"),
                rs.getString("status"), rs.getString("status_detail"), Db.ts(rs, "last_synced_at"), rs.getInt("n")),
                Db.userId(req));
    }

    /** Plaid calls this when new data is ready. It only triggers a sync, so it needs no sign-in. */
    @PostMapping("/api/plaid/webhook")
    public Map<String, Boolean> webhook(@RequestBody JsonNode body) {
        plaid.handleWebhook(body);
        return Map.of("ok", true);
    }

    @ExceptionHandler(PlaidClient.PlaidException.class)
    public ResponseEntity<Map<String, String>> plaidError(PlaidClient.PlaidException e) {
        return ResponseEntity.status(502).body(Map.of("error", e.getMessage(), "code", e.code()));
    }
}
