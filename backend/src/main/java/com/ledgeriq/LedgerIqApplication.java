package com.ledgeriq;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class LedgerIqApplication {

    public static void main(String[] args) {
        String url = System.getenv("DATABASE_URL");
        if (url != null && !url.isBlank()) {
            databaseUrlToJdbc(url).forEach(System::setProperty);
        }
        SpringApplication.run(LedgerIqApplication.class, args);
    }

    /**
     * Hosts like Render give one connection string (postgresql://user:pass@host:port/db).
     * Spring wants a JDBC URL plus separate username and password.
     */
    static Map<String, String> databaseUrlToJdbc(String databaseUrl) {
        URI uri = URI.create(databaseUrl.trim());
        String[] userInfo = uri.getRawUserInfo() == null ? new String[0] : uri.getRawUserInfo().split(":", 2);
        int port = uri.getPort() == -1 ? 5432 : uri.getPort();
        String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
        String jdbc = "jdbc:postgresql://" + uri.getHost() + ":" + port + uri.getRawPath() + query;
        return Map.of(
                "spring.datasource.url", jdbc,
                "spring.datasource.username", userInfo.length > 0 ? URLDecoder.decode(userInfo[0], StandardCharsets.UTF_8) : "",
                "spring.datasource.password", userInfo.length > 1 ? URLDecoder.decode(userInfo[1], StandardCharsets.UTF_8) : "");
    }
}
