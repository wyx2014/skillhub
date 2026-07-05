package com.prompthub.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prompthub.entity.Users;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

@Service
public class TokenService {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long DEFAULT_TTL_MS = 7L * 24 * 60 * 60 * 1000;

    @Value("${prompthub.auth.secret:change-me}")
    private String secret;

    @Value("${prompthub.auth.ttl-ms:" + DEFAULT_TTL_MS + "}")
    private long ttlMs;

    public String issue(Users user) {
        long now = System.currentTimeMillis();
        Map<String, Object> payload = new HashMap<>();
        payload.put("sub", user.getId());
        payload.put("username", user.getUsername());
        payload.put("role", user.getRole());
        payload.put("iat", now);
        payload.put("exp", now + ttlMs);
        String body = base64Url(writeJson(payload));
        return body + "." + sign(body);
    }

    public AuthUser verify(String token) {
        if (token == null || token.trim().isEmpty()) {
            return null;
        }
        String[] parts = token.split("\\.", 2);
        if (parts.length != 2 || !constantEquals(sign(parts[0]), parts[1])) {
            return null;
        }
        try {
            Map<?, ?> payload = MAPPER.readValue(Base64.getUrlDecoder().decode(parts[0]), Map.class);
            Object exp = payload.get("exp");
            if (!(exp instanceof Number) || ((Number) exp).longValue() < System.currentTimeMillis()) {
                return null;
            }
            return new AuthUser(
                    String.valueOf(payload.get("sub")),
                    String.valueOf(payload.get("username")),
                    String.valueOf(payload.get("role"))
            );
        } catch (Exception e) {
            return null;
        }
    }

    private String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return base64Url(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("failed to sign token", e);
        }
    }

    private static byte[] writeJson(Map<String, Object> payload) {
        try {
            return MAPPER.writeValueAsBytes(payload);
        } catch (Exception e) {
            throw new IllegalStateException("failed to encode token", e);
        }
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean constantEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }
}
