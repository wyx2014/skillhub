package com.tpcoworkhub.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.entity.Users;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class TokenService {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long DEFAULT_TTL_MS = 7L * 24 * 60 * 60 * 1000;

    @Value("${tpcoworkhub.auth.secret:change-me}")
    private String secret;

    @Value("${tpcoworkhub.auth.ttl-ms:" + DEFAULT_TTL_MS + "}")
    private long ttlMs;

    @Value("${tpcoworkhub.auth.refresh-ttl-ms:2592000000}")
    private long refreshTtlMs;

    @Value("${tpcoworkhub.auth.client-id:skillhub}")
    private String clientId;

    @Value("${tpcoworkhub.auth.issuer:skillhub}")
    private String issuer;

    @Value("${tpcoworkhub.auth.license:${tpcoworkhub.auth.issuer:skillhub}}")
    private String license;

    public String issue(Users user) {
        return issue(user, System.currentTimeMillis(), ttlMs, "access", UUID.randomUUID().toString());
    }

    public LoginResponse issueSession(Users user) {
        long now = System.currentTimeMillis();
        String jti = UUID.randomUUID().toString();
        LoginResponse response = new LoginResponse();
        response.setSub(user.getUsername());
        response.setClientId(clientId);
        response.setIss(issuer);
        response.setAccessToken(issue(user, now, ttlMs, "access", jti));
        response.setRefreshToken(issue(user, now, refreshTtlMs, "refresh", UUID.randomUUID().toString()));
        response.setAud(Collections.singletonList(clientId));
        response.setLicense(license);
        response.setNbf(now / 1000);
        response.setUserInfo(new LoginResponse.UserInfo(user));
        response.setExp((now + ttlMs) / 1000);
        response.setExpiresIn(response.getExp() - now / 1000);
        response.setIat(now / 1000);
        response.setJti(jti);
        return response;
    }

    private String issue(Users user, long now, long lifetimeMs, String type, String jti) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("sub", user.getId());
        payload.put("username", user.getUsername());
        payload.put("role", user.getRole());
        payload.put("iat", now);
        payload.put("exp", now + lifetimeMs);
        payload.put("type", type);
        payload.put("jti", jti);
        String body = base64Url(writeJson(payload));
        return body + "." + sign(body);
    }

    public AuthUser verify(String token) {
        return verify(token, "access");
    }

    public AuthUser verifyRefresh(String token) {
        return verify(token, "refresh");
    }

    /** A short-lived, revision-bound credential accepted only by the fallback model relay. */
    public String issueFallbackModelKey(String userId, String revision) {
        String payload = revision + ":" + (System.currentTimeMillis() + 15 * 60_000L) + ":" + userId;
        String body = base64Url(payload.getBytes(StandardCharsets.UTF_8));
        return "sk-" + body + sign("model-fallback:" + body);
    }

    public String verifyFallbackModelKey(String key, String revision) {
        if (key == null || !key.matches("sk-[A-Za-z0-9_-]{44,256}")) return null;
        int end = key.length() - 43; // SHA-256 in unpadded base64url.
        String body = key.substring(3, end);
        if (!constantEquals(sign("model-fallback:" + body), key.substring(end))) return null;
        try {
            String[] payload = new String(Base64.getUrlDecoder().decode(body), StandardCharsets.UTF_8).split(":", 3);
            if (payload.length != 3 || !revision.equals(payload[0])
                    || Long.parseLong(payload[1]) <= System.currentTimeMillis() || payload[2].isEmpty()) return null;
            return payload[2];
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    /**
     * Issues a version-bound HMAC-SHA256 attestation binding an approved skill version's
     * identity, bundle fingerprint, and auth manifest SHA-256 digest.
     */
    public String issueSkillAuthAttestation(String skillId, String skillName, String versionId,
                                            String fingerprint, String authManifestJson, long approvedAt) {
        if (isBlank(skillId) || isBlank(skillName) || isBlank(versionId)
                || isBlank(fingerprint) || isBlank(authManifestJson)) {
            throw new IllegalArgumentException("skill auth attestation fields are required");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "skill-auth-attestation");
        payload.put("v", 1);
        payload.put("skillId", skillId);
        payload.put("skillName", skillName);
        payload.put("versionId", versionId);
        payload.put("fingerprint", fingerprint);
        payload.put("authManifestSha256", sha256Hex(authManifestJson));
        payload.put("approvedAt", approvedAt);
        String body = base64Url(writeJson(payload));
        return body + "." + sign(body);
    }

    public SkillAuthAttestation verifySkillAuthAttestation(String attestation) {
        if (isBlank(attestation)) {
            return null;
        }
        String[] parts = attestation.split("\\.", 2);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()
                || !constantEquals(sign(parts[0]), parts[1])) {
            return null;
        }
        try {
            Map<?, ?> payload = MAPPER.readValue(Base64.getUrlDecoder().decode(parts[0]), Map.class);
            if (!"skill-auth-attestation".equals(payload.get("type"))) {
                return null;
            }
            Object version = payload.get("v");
            if (!(version instanceof Number) || ((Number) version).intValue() != 1) {
                return null;
            }
            String skillId = asNonEmptyString(payload.get("skillId"));
            String skillName = asNonEmptyString(payload.get("skillName"));
            String versionId = asNonEmptyString(payload.get("versionId"));
            String fingerprint = asNonEmptyString(payload.get("fingerprint"));
            String authManifestSha256 = asNonEmptyString(payload.get("authManifestSha256"));
            Object approvedAtObj = payload.get("approvedAt");
            if (skillId == null || skillName == null || versionId == null || fingerprint == null
                    || authManifestSha256 == null || !(approvedAtObj instanceof Number)) {
                return null;
            }
            return new SkillAuthAttestation(
                    skillId, skillName, versionId, fingerprint, authManifestSha256,
                    ((Number) approvedAtObj).longValue()
            );
        } catch (Exception e) {
            return null;
        }
    }

    public boolean verifySkillAuthAttestation(String attestation, String expectedSkillId, String expectedSkillName,
                                              String expectedVersionId, String expectedFingerprint,
                                              String expectedAuthManifestJson) {
        if (isBlank(expectedAuthManifestJson)) {
            return false;
        }
        SkillAuthAttestation parsed = verifySkillAuthAttestation(attestation);
        if (parsed == null) {
            return false;
        }
        return parsed.getSkillId().equals(expectedSkillId)
                && parsed.getSkillName().equals(expectedSkillName)
                && parsed.getVersionId().equals(expectedVersionId)
                && parsed.getFingerprint().equals(expectedFingerprint)
                && parsed.getAuthManifestSha256().equals(sha256Hex(expectedAuthManifestJson));
    }

    public static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hashed.length * 2);
            for (byte b : hashed) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 failed", e);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String asNonEmptyString(Object value) {
        if (!(value instanceof String)) {
            return null;
        }
        String text = (String) value;
        return text.trim().isEmpty() ? null : text;
    }

    public static final class SkillAuthAttestation {
        private final String skillId;
        private final String skillName;
        private final String versionId;
        private final String fingerprint;
        private final String authManifestSha256;
        private final long approvedAt;

        public SkillAuthAttestation(String skillId, String skillName, String versionId,
                                    String fingerprint, String authManifestSha256, long approvedAt) {
            this.skillId = skillId;
            this.skillName = skillName;
            this.versionId = versionId;
            this.fingerprint = fingerprint;
            this.authManifestSha256 = authManifestSha256;
            this.approvedAt = approvedAt;
        }

        public String getSkillId() { return skillId; }
        public String getSkillName() { return skillName; }
        public String getVersionId() { return versionId; }
        public String getFingerprint() { return fingerprint; }
        public String getAuthManifestSha256() { return authManifestSha256; }
        public long getApprovedAt() { return approvedAt; }
    }

    private AuthUser verify(String token, String expectedType) {
        if (token == null || token.trim().isEmpty()) {
            return null;
        }
        String[] parts = token.split("\\.", 2);
        if (parts.length != 2 || !constantEquals(sign(parts[0]), parts[1])) {
            return null;
        }
        try {
            Map<?, ?> payload = MAPPER.readValue(Base64.getUrlDecoder().decode(parts[0]), Map.class);
            Object type = payload.get("type");
            // Tokens issued before the response migration are access tokens.
            if (!(expectedType.equals(type) || (type == null && "access".equals(expectedType)))) {
                return null;
            }
            Object exp = payload.get("exp");
            if (!(exp instanceof Number) || ((Number) exp).longValue() <= System.currentTimeMillis()) {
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
