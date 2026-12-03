package com.prjudge.security;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class WebhookSignatureVerifierTest {
    private static final String SIGNATURE = "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17";
    private final WebhookSignatureVerifier verifier = new WebhookSignatureVerifier("It's a Secret to Everybody");
    private final byte[] body = "Hello, World!".getBytes(StandardCharsets.UTF_8);

    @Test void acceptsGitHubReferenceVector() {
        assertTrue(verifier.verify(body, SIGNATURE));
    }

    @Test void rejectsTamperingAndMissingCredentials() {
        assertFalse(verifier.verify("Hello, world!".getBytes(StandardCharsets.UTF_8), SIGNATURE));
        assertFalse(verifier.verify(body, null));
        assertFalse(verifier.verify(body, "sha256=invalid"));
        assertFalse(new WebhookSignatureVerifier("").verify(body, SIGNATURE));
        assertFalse(new WebhookSignatureVerifier("wrong").verify(body, SIGNATURE));
    }
}
