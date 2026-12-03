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
