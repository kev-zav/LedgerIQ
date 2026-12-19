package com.ledgeriq.config;

import com.ledgeriq.security.AuthFilter;
import com.ledgeriq.security.Crypto;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

@Configuration
public class AppConfig {

    @Value("${ledgeriq.cors-origins}")
    private String corsOrigins;

    /** "Today" means today in the user's time zone, not the server's. */
    @Bean
    public Clock clock(@Value("${ledgeriq.timezone}") String zone) {
        return Clock.system(ZoneId.of(zone));
    }

    @Bean
    public HttpClient httpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    @Bean
    public Keys keys(@Value("${ledgeriq.jwt-secret}") String jwtSecret,
                     @Value("${ledgeriq.token-encryption-key}") String tokenKey,
                     @Value("${ledgeriq.jwt-ttl-hours}") long ttlHours) {
        return new Keys(Crypto.decodeKey(jwtSecret, "JWT_SECRET"),
                Crypto.decodeKey(tokenKey, "TOKEN_ENCRYPTION_KEY"), ttlHours * 3600);
    }

    @Bean
    public FilterRegistrationBean<AuthFilter> authFilter(JdbcTemplate jdbc, Keys keys, Clock clock) {
        FilterRegistrationBean<AuthFilter> reg = new FilterRegistrationBean<>(new AuthFilter(jdbc, keys, clock));
        reg.addUrlPatterns("/api/*");
        reg.setOrder(1);
        return reg;
    }

    /** Runs before the auth filter so that even 401 responses carry CORS headers. */
    @Bean
    public FilterRegistrationBean<CorsFilter> corsFilter() {
        CorsConfiguration cfg = new CorsConfiguration();
        for (String origin : corsOrigins.split("\\s*,\\s*")) {
            if (!origin.isBlank()) cfg.addAllowedOrigin(origin.trim());
        }
        cfg.addAllowedHeader("*");
        for (String m : new String[] {"GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"}) cfg.addAllowedMethod(m);
        cfg.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cfg);
        FilterRegistrationBean<CorsFilter> reg = new FilterRegistrationBean<>(new CorsFilter(source));
        reg.setOrder(0);
        return reg;
    }

    /** Secrets decoded once at startup; the app refuses to start if they are missing. */
    public record Keys(byte[] jwtSecret, byte[] tokenKey, long jwtTtlSeconds) {}
}
