package com.ledgeriq.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CryptoTest {

    static final byte[] KEY = Crypto.randomBytes(32);

    @Test
    void passwordRoundTrip() {
        String h = Crypto.hashPassword("correct horse battery");
        assertTrue(Crypto.verifyPassword("correct horse battery", h));
        assertFalse(Crypto.verifyPassword("wrong", h));
        assertNotEquals(h, Crypto.hashPassword("correct horse battery"), "salted");
    }

    @Test
    void jwtValidExpiredAndTampered() {
        long now = 1_800_000_000L;
        String t = Crypto.createJwt(42, now, 3600, KEY);
        assertEquals(Long.valueOf(42L), Crypto.verifyJwt(t, now + 10, KEY));
        assertNull(Crypto.verifyJwt(t, now + 3601, KEY), "expired");
        assertNull(Crypto.verifyJwt(t, now, Crypto.randomBytes(32)), "other key");
        String[] p = t.split("\\.");
        String forged = p[0] + "." + p[1].substring(0, p[1].length() - 2) + "xx." + p[2];
        assertNull(Crypto.verifyJwt(forged, now, KEY), "tampered");
        assertNull(Crypto.verifyJwt("garbage", now, KEY));
    }

    @Test
    void aesGcmRoundTrip() {
        String secret = "access-sandbox-1234";
        String enc = Crypto.encrypt(secret, KEY);
        assertFalse(enc.contains(secret));
        assertEquals(secret, Crypto.decrypt(enc, KEY));
        assertThrows(IllegalStateException.class, () -> Crypto.decrypt(enc, Crypto.randomBytes(32)));
    }

    @Test
    void apiTokensAreHashed() {
        String t = Crypto.newApiToken();
        assertTrue(t.startsWith("liq_"));
        assertEquals(64, Crypto.sha256Hex(t).length());
    }

    @Test
    void keyMustBe32Bytes() {
        assertThrows(IllegalStateException.class, () -> Crypto.decodeKey("c2hvcnQ=", "X"));
        assertEquals(32, Crypto.decodeKey(java.util.Base64.getEncoder().encodeToString(KEY), "X").length);
    }
}
