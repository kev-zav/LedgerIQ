package com.ledgeriq;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DatabaseUrlTest {

    @Test
    void renderConnectionStringBecomesJdbc() {
        var p = LedgerIqApplication.databaseUrlToJdbc(
                "postgresql://ledgeriq:p%40ss:word@dpg-abc123-a.oregon-postgres.render.com:5432/ledgeriq?sslmode=require");
        assertEquals("jdbc:postgresql://dpg-abc123-a.oregon-postgres.render.com:5432/ledgeriq?sslmode=require",
                p.get("spring.datasource.url"));
        assertEquals("ledgeriq", p.get("spring.datasource.username"));
        assertEquals("p@ss:word", p.get("spring.datasource.password"));
    }

    @Test
    void internalUrlWithoutPortDefaultsTo5432() {
        var p = LedgerIqApplication.databaseUrlToJdbc("postgres://u:pw@dpg-abc123-a/ledgeriq");
        assertEquals("jdbc:postgresql://dpg-abc123-a:5432/ledgeriq", p.get("spring.datasource.url"));
    }
}
