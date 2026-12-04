package com.prjudge.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.core.userdetails.User;
import static org.junit.jupiter.api.Assertions.*;

class JwtTokenProviderTest {
    private static final String DEV_KEY = "pr-judge-secret-key-change-in-production-must-be-at-least-256-bits-long";

    @Test void productionRejectsMissingAndDefaultKeys() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        assertThrows(IllegalArgumentException.class, () -> new JwtTokenProvider("", 60000, env));
        assertThrows(IllegalArgumentException.class, () -> new JwtTokenProvider(DEV_KEY, 60000, env));
        assertThrows(io.jsonwebtoken.security.WeakKeyException.class,
                () -> new JwtTokenProvider("short", 60000, env));
    }

    @Test void validKeySupportsTokenRoundTrip() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        String key = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID();
        JwtTokenProvider provider = new JwtTokenProvider(key, 60000, env);
        String token = provider.generateToken(User.withUsername("reviewer").password("unused").roles("USER").build());
        assertTrue(provider.validateToken(token));
        assertEquals("reviewer", provider.getUsernameFromToken(token));
    }
}
