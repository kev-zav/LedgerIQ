package com.ledgeriq.auth;

import com.ledgeriq.config.AppConfig.Keys;
import com.ledgeriq.security.Crypto;
import com.ledgeriq.security.Totp;
import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Single-owner sign-in. The first visit creates the one account ("setup"); after that only login works.
 * Also manages personal API tokens for the iOS Shortcut.
 */
@RestController
public class AuthController {

    private final JdbcTemplate jdbc;
    private final Keys keys;
    private final Clock clock;
    private final AtomicInteger recentFailures = new AtomicInteger();

    public AuthController(JdbcTemplate jdbc, Keys keys, Clock clock) {
        this.jdbc = jdbc;
        this.keys = keys;
        this.clock = clock;
    }

    public record Credentials(String email, String password, String code) {}

    /** Either a token, or twoFactorRequired=true asking the client to send the 6-digit code too. */
    public record Session(String token, String email, boolean twoFactorRequired) {}

    public record CodeRequest(String code, String password) {}

    public record TwoFactorStatus(boolean enabled, int recoveryCodesLeft) {}

    public record TwoFactorSetup(String secret, String otpauthUri) {}

    public record TokenRequest(String name) {}

    public record ApiTokenView(long id, String name, OffsetDateTime createdAt, OffsetDateTime lastUsedAt) {}

    @GetMapping("/api/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    @GetMapping("/api/auth/status")
    public Map<String, Boolean> status() {
        Integer users = jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class);
        return Map.of("setupRequired", users == null || users == 0);
    }

    @PostMapping("/api/auth/setup")
    @Transactional
    public Session setup(@RequestBody Credentials c) {
        jdbc.execute("LOCK TABLE app_user IN EXCLUSIVE MODE");
        Integer users = jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class);
        if (users != null && users > 0) {
            throw new ApiException(403, "This LedgerIQ already has an owner. Sign in instead.");
        }
        String email = normalize(c.email());
        if (c.password() == null || c.password().length() < 12) {
            throw ApiException.badRequest("Use a password of at least 12 characters.");
        }
        Long id = jdbc.queryForObject("INSERT INTO app_user (email, password_hash) VALUES (?, ?) RETURNING id",
                Long.class, email, Crypto.hashPassword(c.password()));
        return session(id, email);
    }

    @PostMapping("/api/auth/login")
    public Session login(@RequestBody Credentials c) throws InterruptedException {
        String email = normalize(c.email());
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, password_hash, totp_enabled FROM app_user WHERE email = ?", email);
        boolean ok = !rows.isEmpty() && c.password() != null
                && Crypto.verifyPassword(c.password(), (String) rows.get(0).get("password_hash"));
        if (!ok) {
            slowDown();
            throw new ApiException(401, "That email and password don't match.");
        }
        long userId = ((Number) rows.get(0).get("id")).longValue();
        if (Boolean.TRUE.equals(rows.get(0).get("totp_enabled"))) {
            if (c.code() == null || c.code().isBlank()) {
                return new Session(null, email, true);
            }
            if (!checkSecondFactor(userId, c.code())) {
                slowDown();
                throw new ApiException(401, "That code didn't work. Use the current code from your authenticator app or a recovery code.");
            }
        }
        recentFailures.set(0);
        return session(userId, email);
    }

    // ------------------------------------------------------------------ two-factor

    @GetMapping("/api/auth/2fa")
    public TwoFactorStatus twoFactorStatus(HttpServletRequest req) {
        long userId = Db.userId(req);
        Boolean enabled = jdbc.queryForObject("SELECT totp_enabled FROM app_user WHERE id = ?", Boolean.class, userId);
        Integer left = jdbc.queryForObject("SELECT count(*) FROM recovery_code WHERE user_id = ? AND used_at IS NULL",
                Integer.class, userId);
        return new TwoFactorStatus(Boolean.TRUE.equals(enabled), left == null ? 0 : left);
    }

    /** Step 1: a new secret for the authenticator app. Not active until confirmed with a code. */
    @PostMapping("/api/auth/2fa/setup")
    public TwoFactorSetup twoFactorSetup(HttpServletRequest req) {
        long userId = Db.userId(req);
        if (twoFactorStatus(req).enabled()) throw ApiException.badRequest("Two-factor sign-in is already on.");
        String secret = Totp.newSecret();
        String email = jdbc.queryForObject("SELECT email FROM app_user WHERE id = ?", String.class, userId);
        jdbc.update("UPDATE app_user SET totp_secret_enc = ?, totp_last_step = NULL WHERE id = ?",
                Crypto.encrypt(secret, keys.tokenKey()), userId);
        return new TwoFactorSetup(secret, Totp.otpauthUri(secret, email, "LedgerIQ"));
    }

    /** Step 2: prove the app works by entering its code. Returns recovery codes, shown once. */
    @PostMapping("/api/auth/2fa/enable")
    @Transactional
    public Map<String, Object> twoFactorEnable(@RequestBody CodeRequest body, HttpServletRequest req) {
        long userId = Db.userId(req);
        String enc = jdbc.queryForObject("SELECT totp_secret_enc FROM app_user WHERE id = ?", String.class, userId);
        if (enc == null) throw ApiException.badRequest("Start setup first.");
        long step = Totp.verify(Crypto.decrypt(enc, keys.tokenKey()), body.code(), clock.instant().getEpochSecond(), null);
        if (step < 0) throw ApiException.badRequest("That code didn't match. Check the time on your phone and try the newest code.");
        jdbc.update("UPDATE app_user SET totp_enabled = true, totp_last_step = ? WHERE id = ?", step, userId);
        return Map.of("enabled", true, "recoveryCodes", List.of(replaceRecoveryCodes(userId)));
    }

    @PostMapping("/api/auth/2fa/disable")
    @Transactional
    public TwoFactorStatus twoFactorDisable(@RequestBody CodeRequest body, HttpServletRequest req) throws InterruptedException {
        long userId = Db.userId(req);
        String hash = jdbc.queryForObject("SELECT password_hash FROM app_user WHERE id = ?", String.class, userId);
        if (body.password() == null || !Crypto.verifyPassword(body.password(), hash) || !checkSecondFactor(userId, body.code())) {
            slowDown();
            throw new ApiException(401, "Password or code didn't match.");
        }
        jdbc.update("UPDATE app_user SET totp_enabled = false, totp_secret_enc = NULL, totp_last_step = NULL WHERE id = ?", userId);
        jdbc.update("DELETE FROM recovery_code WHERE user_id = ?", userId);
        return twoFactorStatus(req);
    }

    @PostMapping("/api/auth/2fa/recovery-codes")
    @Transactional
    public Map<String, Object> newRecoveryCodes(@RequestBody CodeRequest body, HttpServletRequest req) throws InterruptedException {
        long userId = Db.userId(req);
        if (!checkSecondFactor(userId, body.code())) {
            slowDown();
            throw new ApiException(401, "That code didn't work.");
        }
        return Map.of("recoveryCodes", List.of(replaceRecoveryCodes(userId)));
    }

    /** A current authenticator code (not reused) or an unused recovery code, which is then spent. */
    private boolean checkSecondFactor(long userId, String code) {
        if (code == null || code.isBlank()) return false;
        Map<String, Object> u = jdbc.queryForMap(
                "SELECT totp_secret_enc, totp_enabled, totp_last_step FROM app_user WHERE id = ?", userId);
        if (!Boolean.TRUE.equals(u.get("totp_enabled")) || u.get("totp_secret_enc") == null) return false;
        Long last = u.get("totp_last_step") == null ? null : ((Number) u.get("totp_last_step")).longValue();
        String secret = Crypto.decrypt((String) u.get("totp_secret_enc"), keys.tokenKey());
        long step = Totp.verify(secret, code, clock.instant().getEpochSecond(), last);
        if (step >= 0) {
            jdbc.update("UPDATE app_user SET totp_last_step = ? WHERE id = ?", step, userId);
            return true;
        }
        int used = jdbc.update("UPDATE recovery_code SET used_at = now() WHERE user_id = ? AND code_hash = ? AND used_at IS NULL",
                userId, Crypto.sha256Hex(Totp.normalizeRecoveryCode(code)));
        return used > 0;
    }

    private String[] replaceRecoveryCodes(long userId) {
        jdbc.update("DELETE FROM recovery_code WHERE user_id = ?", userId);
        String[] codes = Totp.newRecoveryCodes();
        for (String c : codes) {
            jdbc.update("INSERT INTO recovery_code (user_id, code_hash) VALUES (?, ?)", userId,
                    Crypto.sha256Hex(Totp.normalizeRecoveryCode(c)));
        }
        return codes;
    }

    private void slowDown() throws InterruptedException {
        Thread.sleep(Math.min(5000, 500L * recentFailures.incrementAndGet()));
    }

    @GetMapping("/api/tokens")
    public List<ApiTokenView> tokens(HttpServletRequest req) {
        return jdbc.query("SELECT id, name, created_at, last_used_at FROM api_token "
                        + "WHERE user_id = ? AND revoked_at IS NULL ORDER BY id",
                (rs, i) -> new ApiTokenView(rs.getLong("id"), rs.getString("name"),
                        Db.ts(rs, "created_at"), Db.ts(rs, "last_used_at")),
                Db.userId(req));
    }

    /** Returns the raw token once. Only its hash is stored. */
    @PostMapping("/api/tokens")
    public Map<String, String> createToken(@RequestBody TokenRequest body, HttpServletRequest req) {
        String token = Crypto.newApiToken();
        String name = body.name() == null || body.name().isBlank() ? "iPhone Shortcut" : body.name().trim();
        jdbc.update("INSERT INTO api_token (user_id, name, token_hash) VALUES (?, ?, ?)",
                Db.userId(req), name, Crypto.sha256Hex(token));
        return Map.of("token", token, "name", name);
    }

    @DeleteMapping("/api/tokens/{id}")
    public void revokeToken(@PathVariable long id, HttpServletRequest req) {
        jdbc.update("UPDATE api_token SET revoked_at = now() WHERE id = ? AND user_id = ?", id, Db.userId(req));
    }

    private Session session(long userId, String email) {
        return new Session(Crypto.createJwt(userId, clock.instant().getEpochSecond(), keys.jwtTtlSeconds(),
                keys.jwtSecret()), email, false);
    }

    private static String normalize(String email) {
        if (email == null || !email.contains("@")) throw ApiException.badRequest("Enter a valid email.");
        return email.trim().toLowerCase();
    }
}
