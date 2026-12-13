package com.prjudge.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

@Component
public class WebhookSignatureVerifier {
    private final String secret;

    public WebhookSignatureVerifier(@Value("${GITHUB_WEBHOOK_SECRET:}") String secret) {
        this.secret = secret;
    }

    public static final class VerifiedBody {
        private final byte[] body;

        private VerifiedBody(byte[] body) {
            this.body = body.clone();
        }

        public byte[] bytes() {
            return body.clone();
        }

        public boolean matchesRepository(String owner, String name, Integer number) {
            if (owner == null || name == null || number == null || number <= 0) return false;
            try {
                var payload = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
                var pr = payload.path("pull_request");
                return (owner + "/" + name).equals(payload.path("repository").path("full_name").asText())
                        && pr.path("number").isIntegralNumber()
                        && pr.path("number").canConvertToInt()
                        && pr.path("number").intValue() == number
                        && java.util.List.of("opened", "synchronize", "reopened").contains(payload.path("action").asText());
            } catch (java.io.IOException | RuntimeException e) {
                return false;
            }
        }
    }

    public java.util.Optional<VerifiedBody> verifyBody(byte[] body, String signature) {
        if (body == null) return java.util.Optional.empty();
        byte[] snapshot = body.clone();
        return verify(snapshot, signature)
                ? java.util.Optional.of(new VerifiedBody(snapshot)) : java.util.Optional.empty();
    }

    public boolean verify(byte[] body, String signature) {
        if (secret.isBlank() || body == null || signature == null
                || !signature.matches("sha256=[0-9a-f]{64}")) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return MessageDigest.isEqual(mac.doFinal(body),
                    HexFormat.of().parseHex(signature.substring(7)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Webhook signature verification unavailable", e);
        }
    }
}
