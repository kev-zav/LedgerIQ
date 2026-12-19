package com.ledgeriq.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import org.junit.jupiter.api.Test;

class TotpTest {

    // RFC 6238 appendix B test secret "12345678901234567890" (SHA1).
    static final String RFC_SECRET = Totp.base32Encode("12345678901234567890".getBytes(StandardCharsets.US_ASCII));

    @Test
    void matchesRfc6238TestVectors() {
        // RFC lists 8-digit codes; 6-digit codes are their last six digits.
        assertEquals("287082", Totp.code(RFC_SECRET, Totp.step(59)));
        assertEquals("081804", Totp.code(RFC_SECRET, Totp.step(1111111109)));
        assertEquals("050471", Totp.code(RFC_SECRET, Totp.step(1111111111)));
        assertEquals("005924", Totp.code(RFC_SECRET, Totp.step(1234567890)));
        assertEquals("279037", Totp.code(RFC_SECRET, Totp.step(2000000000)));
    }

    @Test
    void base32RoundTrip() {
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", RFC_SECRET);
        String s = Totp.newSecret();
        assertEquals(32, s.length());
        assertEquals(s, Totp.base32Encode(Totp.base32Decode(s)));
    }

    @Test
    void verifyAllowsOneStepDriftAndBlocksReplay() {
        long now = 1_800_000_000L;
        String secret = Totp.newSecret();
        String current = Totp.code(secret, Totp.step(now));
        String previous = Totp.code(secret, Totp.step(now) - 1);
        String old = Totp.code(secret, Totp.step(now) - 3);
        assertEquals(Totp.step(now), Totp.verify(secret, current, now, null));
        assertEquals(Totp.step(now) - 1, Totp.verify(secret, previous, now, null));
        assertEquals(-1, Totp.verify(secret, old, now, null));
        assertEquals(-1, Totp.verify(secret, current, now, Totp.step(now)), "replay of a used code");
        assertEquals(-1, Totp.verify(secret, "12345", now, null));
        assertEquals(Totp.step(now), Totp.verify(secret, current.substring(0, 3) + " " + current.substring(3), now, null));
    }

    @Test
    void otpauthUriAndRecoveryCodes() {
        String uri = Totp.otpauthUri("ABC", "kevin@example.com", "LedgerIQ");
        assertTrue(uri.startsWith("otpauth://totp/LedgerIQ:kevin%40example.com?secret=ABC&issuer=LedgerIQ"));
        String[] codes = Totp.newRecoveryCodes();
        assertEquals(10, new HashSet<>(java.util.List.of(codes)).size());
        assertTrue(codes[0].matches("[a-z0-9]{4}-[a-z0-9]{4}-[a-z0-9]{4}"));
        assertEquals("k7qm2xrp9dvt", Totp.normalizeRecoveryCode(" K7QM-2XRP-9DVT "));
    }
}
