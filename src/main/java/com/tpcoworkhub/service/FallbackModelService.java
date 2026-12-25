package com.tpcoworkhub.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.entity.Users;
import lombok.Getter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class FallbackModelService {
    private static final Logger log = LoggerFactory.getLogger(FallbackModelService.class);
    public static final String DIRECT_NO_KEY_PLACEHOLDER = "no-key";
    private static final int IV_LENGTH = 12;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TokenService tokens;
    private final ServerDiagnosticEventService diagnosticEvents;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec encryptionKey;

    public FallbackModelService(JdbcTemplate jdbc, ObjectMapper json, TokenService tokens, String secret) {
        this(jdbc, json, tokens, secret, null);
    }

    @Autowired
    public FallbackModelService(JdbcTemplate jdbc, ObjectMapper json, TokenService tokens,
                                @Value("${tpcoworkhub.auth.secret:change-me}") String secret,
                                @Autowired(required = false) ServerDiagnosticEventService diagnosticEvents) {
        this.jdbc = jdbc;
        this.json = json;
        this.tokens = tokens;
        this.diagnosticEvents = diagnosticEvents;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(("skillhub/model-fallback/v1:" + secret).getBytes(StandardCharsets.UTF_8));
            this.encryptionKey = new SecretKeySpec(Arrays.copyOf(digest, 16), "AES");
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("Cannot initialize fallback key encryption", error);
        }
    }

    @Getter
    public static class Settings {
        private final String revision;
        private final boolean enabled;
        private final String providerName;
        private final String baseURL;
        private final List<String> models;
        private final String defaultModel;
        private final boolean keyConfigured;
        private final String api = "openai-completions";
        private final String encryptedKey;

        Settings(String revision, boolean enabled, String providerName, String baseURL, List<String> models,
                 String defaultModel, String encryptedKey) {
            this.revision = revision == null ? "" : revision;
            this.enabled = enabled;
            this.providerName = providerName == null ? "" : providerName;
            this.baseURL = baseURL == null ? "" : baseURL;
            this.models = models == null ? Collections.emptyList() : models;
            this.defaultModel = defaultModel == null ? "" : defaultModel;
            this.encryptedKey = encryptedKey == null ? "" : encryptedKey;
            this.keyConfigured = !this.encryptedKey.isEmpty();
        }

        @com.fasterxml.jackson.annotation.JsonIgnore
        public String getEncryptedKey() { return encryptedKey; }
    }

    public static class DiscoveryInput {
        public String revision;
        public String baseURL;
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        public String apiKey;
    }

    public static class Update extends DiscoveryInput {
        public Boolean enabled;
        public String providerName;
        public List<String> models;
        public String defaultModel;
    }

    public Settings settings() {
        return jdbc.queryForObject("SELECT revision, enabled, provider_name, base_url, models_json, default_model," +
                        " encrypted_key FROM model_fallback WHERE id = 1", (row, number) -> {
            List<String> models;
            String rawModels = row.getString("models_json");
            if (rawModels == null || rawModels.trim().isEmpty()) {
                models = Collections.emptyList();
            } else {
                try {
                    models = json.readValue(rawModels, new TypeReference<List<String>>() {});
                } catch (JsonProcessingException error) {
                    throw new IllegalStateException("Invalid stored fallback models");
                }
            }
            return new Settings(row.getString("revision"), row.getBoolean("enabled"),
                    row.getString("provider_name"), row.getString("base_url"), models,
                    row.getString("default_model"), row.getString("encrypted_key"));
        });
    }

    public String activeRevision() {
        return jdbc.queryForObject("SELECT CASE WHEN enabled THEN revision END FROM model_fallback WHERE id = 1", String.class);
    }

    public Settings save(Update input) {
        Settings current = settings();
        checkRevision(current, input.revision);
        String provider = trim(input.providerName);
        if (provider.isEmpty()) provider = "Backup";
        String base = normalizedBase(input.baseURL);
        String defaultModel = trim(input.defaultModel);
        String key = normalizedKey(input.apiKey);
        if (input.enabled == null || provider.length() > 120
                || input.models == null || input.models.isEmpty() || input.models.size() > 1000) throw invalidSettings();
        Set<String> modelIds = new LinkedHashSet<>();
        for (String model : input.models) {
            String id = trim(model);
            if (!validModelId(id)) throw invalidSettings();
            modelIds.add(id);
        }
        if (!modelIds.contains(defaultModel)) throw invalidSettings();
        String storedKey = !key.isEmpty() ? encrypt(key)
                : (base.equals(current.getBaseURL()) ? current.getEncryptedKey() : "");
        String revision = UUID.randomUUID().toString();
        List<String> models = new ArrayList<>(modelIds);
        if (jdbc.update("UPDATE model_fallback SET revision=?, enabled=?, provider_name=?, base_url=?, models_json=?," +
                        " default_model=?, encrypted_key=? WHERE id=1 AND revision=?",
                revision, input.enabled, provider, base, encode(models), defaultModel, storedKey, current.getRevision()) != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Fallback configuration has changed");
        }
        return new Settings(revision, input.enabled, provider, base, models, defaultModel, storedKey);
    }

    String discoveryKey(DiscoveryInput input, String base) {
        String key = normalizedKey(input.apiKey);
        if (!key.isEmpty()) return key;
        Settings current = settings();
        if (current.isKeyConfigured() && base.equals(current.getBaseURL())) {
            if (input.revision != null && !input.revision.trim().isEmpty()) {
                checkRevision(current, input.revision);
            }
            return upstreamKey(current);
        }
        return "";
    }

    public ClientModelConfiguration configuration(Users user) {
        Settings settings = settings();
        if (!settings.isEnabled()) return null;
        String key = upstreamKey(settings);
        ClientModelConfiguration result = new ClientModelConfiguration();
        result.setUserId(user.getId());
        result.setQuotaStatus("active");
        result.setBaseURL(settings.getBaseURL());
        result.setFallbackRevision(settings.getRevision());
        result.setApiKey(key.isEmpty() ? DIRECT_NO_KEY_PLACEHOLDER : key);
        result.setDefaultModel(settings.getDefaultModel());
        result.setModels(settings.getModels().stream().map(id -> {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", id);
            entry.put("name", id);
            return entry;
        }).collect(Collectors.toList()));
        return result;
    }

    public ClientModelConfiguration configuration(Users user, String ignoredRelayBaseURL) {
        return configuration(user);
    }

    String upstreamKey(Settings settings) {
        if (settings.getEncryptedKey() == null || settings.getEncryptedKey().isEmpty()) return "";
        try {
            ByteBuffer encoded = ByteBuffer.wrap(Base64.getDecoder().decode(settings.getEncryptedKey()));
            byte[] iv = new byte[IV_LENGTH];
            encoded.get(iv);
            byte[] ciphertext = new byte[encoded.remaining()];
            encoded.get(ciphertext);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (RuntimeException | GeneralSecurityException error) {
            String errorType = error.getClass().getSimpleName();
            log.error("Failed to decrypt fallback provider credential: errorType={}", errorType);
            if (diagnosticEvents != null) {
                diagnosticEvents.recordServiceEvent(
                        ServerDiagnosticEventService.LEVEL_ERROR,
                        ServerDiagnosticEventService.CATEGORY_UPSTREAM_ERROR,
                        "fallback_credential_decrypt_failed",
                        Integer.valueOf(HttpStatus.SERVICE_UNAVAILABLE.value()),
                        Integer.valueOf(0),
                        null,
                        "Fallback provider credential decryption failed [" + errorType + "]"
                );
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Fallback provider credential is unavailable");
        }
    }

    private String encrypt(String key) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(128, iv));
            byte[] ciphertext = cipher.doFinal(key.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + ciphertext.length)
                    .put(iv).put(ciphertext).array());
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("Cannot encrypt fallback provider credential");
        }
    }

    private String encode(List<String> models) {
        try {
            return json.writeValueAsString(models);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot store fallback models");
        }
    }

    private static String trim(String value) { return value == null ? "" : value.trim(); }

    static String normalizedBase(String value) {
        String base = trim(value).replaceAll("/+$", "");
        if (!validBase(base)) throw invalidSettings();
        return base;
    }

    private static String normalizedKey(String value) {
        String key = trim(value);
        if (key.length() > 2048 || key.chars().anyMatch(ch -> ch < 33 || ch > 126)) throw invalidSettings();
        return key;
    }

    static boolean validModelId(String id) {
        return id != null && !id.isEmpty() && id.equals(id.trim())
                && id.length() <= 256 && id.chars().noneMatch(Character::isISOControl);
    }

    private static void checkRevision(Settings current, String revision) {
        if (!current.getRevision().equals(revision)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Fallback configuration has changed");
        }
    }

    private static boolean validBase(String value) {
        if (value.isEmpty() || value.length() > 2048) return false;
        try {
            URL url = new URL(value);
            String protocol = url.getProtocol();
            if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) return false;
            String host = url.getHost();
            return host != null && !host.trim().isEmpty()
                    && url.getUserInfo() == null && url.getQuery() == null && url.getRef() == null;
        } catch (MalformedURLException error) {
            return false;
        }
    }

    private static ResponseStatusException invalidSettings() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid fallback configuration");
    }
}
