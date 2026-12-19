package com.ledgeriq.security;

import com.ledgeriq.config.AppConfig.Keys;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Protects /api/*. Accepts either a login JWT or, for the import endpoint only,
 * a personal API token (used by the iOS Shortcut). Sets the "userId" request attribute.
 */
public class AuthFilter implements Filter {

    public static final String USER_ID = "userId";

    private static final List<String> OPEN = List.of(
            "/api/auth/status", "/api/auth/setup", "/api/auth/login", "/api/plaid/webhook", "/api/health");

    private final JdbcTemplate jdbc;
    private final Keys keys;
    private final Clock clock;

    public AuthFilter(JdbcTemplate jdbc, Keys keys, Clock clock) {
        this.jdbc = jdbc;
        this.keys = keys;
        this.clock = clock;
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) req;
        HttpServletResponse response = (HttpServletResponse) res;
        String path = request.getRequestURI();

        if ("OPTIONS".equalsIgnoreCase(request.getMethod()) || OPEN.contains(path)) {
            chain.doFilter(req, res);
            return;
        }

        String header = request.getHeader("Authorization");
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : null;
        Long userId = null;
        if (token != null && token.startsWith(Crypto.API_TOKEN_PREFIX)) {
            if (path.startsWith("/api/import/")) {
                userId = userForApiToken(token);
            }
        } else if (token != null) {
            userId = Crypto.verifyJwt(token, clock.instant().getEpochSecond(), keys.jwtSecret());
        }

        if (userId == null) {
            response.setStatus(401);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"Not signed in\"}");
            return;
        }
        request.setAttribute(USER_ID, userId);
        chain.doFilter(req, res);
    }

    private Long userForApiToken(String token) {
        List<Long> ids = jdbc.queryForList(
                "UPDATE api_token SET last_used_at = now() WHERE token_hash = ? AND revoked_at IS NULL RETURNING user_id",
                Long.class, Crypto.sha256Hex(token));
        return ids.isEmpty() ? null : ids.get(0);
    }
}
