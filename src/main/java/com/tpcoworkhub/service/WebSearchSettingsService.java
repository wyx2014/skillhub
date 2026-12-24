package com.tpcoworkhub.service;

import com.tpcoworkhub.dto.WebSearchDto.AdminSettingsUpdate;
import com.tpcoworkhub.dto.WebSearchDto.AdminSettingsView;
import com.tpcoworkhub.dto.WebSearchDto.ClientConfigResponse;
import com.tpcoworkhub.dto.WebSearchDto.ClientProviderConfig;
import com.tpcoworkhub.dto.WebSearchDto.ProviderUpdateInput;
import com.tpcoworkhub.dto.WebSearchDto.ProviderView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Manages the singleton web_search_settings row (id=1) with AES-128-GCM encrypted provider keys.
 * Reads hit the database directly so admin updates take effect immediately without restart.
 */
@Service
public class WebSearchSettingsService {
    private static final Logger log = LoggerFactory.getLogger(WebSearchSettingsService.class);

    public static final String PROVIDER_BOCHA = "bocha";
    public static final String PROVIDER_QIANFAN = "qianfan";
    public static final String DEFAULT_BOCHA_BASE_URL = "https://api.bocha.cn/v1/web-search";
    public static final String DEFAULT_QIANFAN_BASE_URL = "https://qianfan.baidubce.com/v2/ai_search/web_search";

    private static final int IV_LENGTH = 12;
    private static final int MAX_URL_LENGTH = 2048;
    private static final int MAX_KEY_LENGTH = 2048;

    private final JdbcTemplate jdbc;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec encryptionKey;

    public WebSearchSettingsService(JdbcTemplate jdbc,
                                    @Value("${tpcoworkhub.auth.secret:change-me}") String secret) {
        this.jdbc = jdbc;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(("skillhub/web-search/v1:" + (secret == null ? "" : secret)).getBytes(StandardCharsets.UTF_8));
            this.encryptionKey = new SecretKeySpec(Arrays.copyOf(digest, 16), "AES");
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("Cannot initialize web search key encryption", error);
        }
    }

    public static class StoredSettings {
        private final boolean enabled;
        private final String primaryProvider;
        private final String bochaBaseUrl;
        private final String bochaApiKeyEncrypted;
        private final String qianfanBaseUrl;
        private final String qianfanApiKeyEncrypted;
        private final int revision;
        private final String updatedAt;
        private final String updatedBy;

        public StoredSettings(boolean enabled, String primaryProvider,
                              String bochaBaseUrl, String bochaApiKeyEncrypted,
                              String qianfanBaseUrl, String qianfanApiKeyEncrypted,
                              int revision, String updatedAt, String updatedBy) {
            this.enabled = enabled;
            this.primaryProvider = normalizeProviderOrDefault(primaryProvider);
            this.bochaBaseUrl = bochaBaseUrl == null || bochaBaseUrl.trim().isEmpty()
                    ? DEFAULT_BOCHA_BASE_URL : bochaBaseUrl.trim();
            this.bochaApiKeyEncrypted = trimToEmpty(bochaApiKeyEncrypted);
            this.qianfanBaseUrl = qianfanBaseUrl == null || qianfanBaseUrl.trim().isEmpty()
                    ? DEFAULT_QIANFAN_BASE_URL : qianfanBaseUrl.trim();
            this.qianfanApiKeyEncrypted = trimToEmpty(qianfanApiKeyEncrypted);
            this.revision = revision;
            this.updatedAt = updatedAt;
            this.updatedBy = updatedBy;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public String getPrimaryProvider() {
            return primaryProvider;
        }

        public String getBochaBaseUrl() {
            return bochaBaseUrl;
        }

        public String getBochaApiKeyEncrypted() {
            return bochaApiKeyEncrypted;
        }

        public boolean hasBochaApiKey() {
            return !bochaApiKeyEncrypted.isEmpty();
        }

        public String getQianfanBaseUrl() {
            return qianfanBaseUrl;
        }

        public String getQianfanApiKeyEncrypted() {
            return qianfanApiKeyEncrypted;
        }

        public boolean hasQianfanApiKey() {
            return !qianfanApiKeyEncrypted.isEmpty();
        }

        public int getRevision() {
            return revision;
        }

        public String getUpdatedAt() {
            return updatedAt;
        }

        public String getUpdatedBy() {
            return updatedBy;
        }

        public String baseUrlFor(String provider) {
            return PROVIDER_QIANFAN.equals(provider) ? qianfanBaseUrl : bochaBaseUrl;
        }

        public String encryptedKeyFor(String provider) {
            return PROVIDER_QIANFAN.equals(provider) ? qianfanApiKeyEncrypted : bochaApiKeyEncrypted;
        }

        public AdminSettingsView toAdminView() {
            return new AdminSettingsView(
                    enabled,
                    primaryProvider,
                    new ProviderView(bochaBaseUrl, hasBochaApiKey()),
                    new ProviderView(qianfanBaseUrl, hasQianfanApiKey())
            );
        }
    }

    public StoredSettings loadSettings() {
        List<StoredSettings> rows = jdbc.query(
                "SELECT `enabled`, `primary_provider`, `bocha_base_url`, `bocha_api_key_encrypted`, " +
                        "`qianfan_base_url`, `qianfan_api_key_encrypted`, `revision`, `updated_at`, `updated_by` " +
                        "FROM `web_search_settings` WHERE `id` = 1",
                (rs, rowNum) -> new StoredSettings(
                        rs.getInt("enabled") != 0,
                        rs.getString("primary_provider"),
                        rs.getString("bocha_base_url"),
                        rs.getString("bocha_api_key_encrypted"),
                        rs.getString("qianfan_base_url"),
                        rs.getString("qianfan_api_key_encrypted"),
                        rs.getInt("revision"),
                        rs.getString("updated_at"),
                        rs.getString("updated_by")
                )
        );
        if (rows == null || rows.isEmpty()) {
            jdbc.update("INSERT IGNORE INTO `web_search_settings` " +
                    "(`id`, `enabled`, `primary_provider`, `bocha_base_url`, `bocha_api_key_encrypted`, " +
                    "`qianfan_base_url`, `qianfan_api_key_encrypted`, `revision`, `updated_at`, `updated_by`) " +
                    "VALUES (1, 0, 'bocha', ?, NULL, ?, NULL, 0, NULL, NULL)",
                    DEFAULT_BOCHA_BASE_URL, DEFAULT_QIANFAN_BASE_URL);
            return new StoredSettings(false, PROVIDER_BOCHA,
                    DEFAULT_BOCHA_BASE_URL, "", DEFAULT_QIANFAN_BASE_URL, "", 0, null, null);
        }
        return rows.get(0);
    }

    public AdminSettingsView getAdminSettings() {
        return loadSettings().toAdminView();
    }

    /**
     * Builds the client config payload delivered to authenticated desktop clients for in-memory use.
     * Never decrypts or returns provider keys while disabled; skips providers whose stored key fails decryption.
     */
    public ClientConfigResponse getClientConfig() {
        StoredSettings settings = loadSettings();
        String primary = settings.getPrimaryProvider();
        if (!settings.isEnabled()) {
            return new ClientConfigResponse(false, primary, Collections.<ClientProviderConfig>emptyList());
        }
        String backup = PROVIDER_BOCHA.equals(primary) ? PROVIDER_QIANFAN : PROVIDER_BOCHA;
        List<ClientProviderConfig> providers = new ArrayList<>(2);
        for (String providerId : Arrays.asList(primary, backup)) {
            String encrypted = settings.encryptedKeyFor(providerId);
            if (encrypted == null || encrypted.trim().isEmpty()) {
                continue;
            }
            String baseUrl;
            try {
                baseUrl = validateBaseUrl(settings.baseUrlFor(providerId), providerId);
            } catch (ResponseStatusException error) {
                log.warn("Skipping web search provider {} due to invalid base URL", providerId);
                continue;
            }
            String apiKey;
            try {
                apiKey = trimToEmpty(decryptKey(encrypted));
            } catch (IllegalStateException error) {
                log.warn("Skipping web search provider {} because stored API key could not be decrypted", providerId);
                continue;
            }
            if (apiKey.isEmpty()) {
                continue;
            }
            providers.add(new ClientProviderConfig(providerId, baseUrl, apiKey));
        }
        return new ClientConfigResponse(true, primary, providers);
    }

    public AdminSettingsView saveSettings(AdminSettingsUpdate input, String updatedBy) {
        if (input == null || input.enabled == null) {
            throw badRequest("请填写完整的网页搜索配置。");
        }
        String primaryProvider = validateProvider(input.primaryProvider);
        StoredSettings current = loadSettings();

        String bochaBaseUrl = resolveBaseUrl(input.bocha, current.getBochaBaseUrl(), "博查");
        String qianfanBaseUrl = resolveBaseUrl(input.qianfan, current.getQianfanBaseUrl(), "千帆");

        String bochaEncrypted = resolveEncryptedKey(input.bocha, current.getBochaApiKeyEncrypted(), "博查");
        String qianfanEncrypted = resolveEncryptedKey(input.qianfan, current.getQianfanApiKeyEncrypted(), "千帆");

        String now = Instant.now().toString();
        String actor = trimToEmpty(updatedBy);
        int nextRevision = current.getRevision() + 1;

        int updated = jdbc.update(
                "UPDATE `web_search_settings` SET `enabled` = ?, `primary_provider` = ?, " +
                        "`bocha_base_url` = ?, `bocha_api_key_encrypted` = ?, " +
                        "`qianfan_base_url` = ?, `qianfan_api_key_encrypted` = ?, " +
                        "`revision` = `revision` + 1, `updated_at` = ?, `updated_by` = ? WHERE `id` = 1",
                input.enabled ? 1 : 0,
                primaryProvider,
                bochaBaseUrl,
                emptyToNull(bochaEncrypted),
                qianfanBaseUrl,
                emptyToNull(qianfanEncrypted),
                now,
                actor.isEmpty() ? null : actor
        );
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO `web_search_settings` " +
                            "(`id`, `enabled`, `primary_provider`, `bocha_base_url`, `bocha_api_key_encrypted`, " +
                            "`qianfan_base_url`, `qianfan_api_key_encrypted`, `revision`, `updated_at`, `updated_by`) " +
                            "VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    input.enabled ? 1 : 0,
                    primaryProvider,
                    bochaBaseUrl,
                    emptyToNull(bochaEncrypted),
                    qianfanBaseUrl,
                    emptyToNull(qianfanEncrypted),
                    nextRevision,
                    now,
                    actor.isEmpty() ? null : actor
            );
        }
        return new StoredSettings(
                input.enabled,
                primaryProvider,
                bochaBaseUrl,
                bochaEncrypted,
                qianfanBaseUrl,
                qianfanEncrypted,
                nextRevision,
                now,
                actor
        ).toAdminView();
    }

    public String decryptKey(String encrypted) {
        if (encrypted == null || encrypted.trim().isEmpty()) {
            return "";
        }
        try {
            ByteBuffer encoded = ByteBuffer.wrap(Base64.getDecoder().decode(encrypted.trim()));
            if (encoded.remaining() <= IV_LENGTH) {
                throw new IllegalStateException("Corrupted web search credential payload");
            }
            byte[] iv = new byte[IV_LENGTH];
            encoded.get(iv);
            byte[] ciphertext = new byte[encoded.remaining()];
            encoded.get(ciphertext);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (RuntimeException | GeneralSecurityException error) {
            throw new IllegalStateException("Web search credential is unavailable");
        }
    }

    String encryptKey(String key) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(128, iv));
            byte[] ciphertext = cipher.doFinal(key.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(
                    ByteBuffer.allocate(iv.length + ciphertext.length).put(iv).put(ciphertext).array());
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("Cannot encrypt web search credential");
        }
    }

    static String validateProvider(String raw) {
        String value = trimToEmpty(raw).toLowerCase(Locale.ROOT);
        if (PROVIDER_BOCHA.equals(value) || PROVIDER_QIANFAN.equals(value)) {
            return value;
        }
        throw badRequest("主用搜索通道仅支持 bocha 或 qianfan。");
    }

    /** Validates HTTP(S) base URLs while allowing RFC1918 intranet reverse proxy addresses. */
    static String validateBaseUrl(String raw, String label) {
        String value = trimToEmpty(raw).replaceAll("/+$", "");
        if (value.isEmpty() || value.length() > MAX_URL_LENGTH) {
            throw badRequest("请填写有效的" + label + "接口地址。");
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch)) {
                throw badRequest(label + "接口地址不能包含空格或控制字符。");
            }
        }
        try {
            URI uri = new URI(value);
            URL url = new URL(value);
            String scheme = url.getProtocol();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                throw badRequest(label + "接口地址仅支持 http:// 或 https://。");
            }
            String host = url.getHost();
            if (host == null || host.trim().isEmpty() || "0.0.0.0".equals(host.trim())) {
                throw badRequest(label + "接口地址缺少合法主机名。");
            }
            if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw badRequest(label + "接口地址不能包含账号密码、查询参数或锚点。");
            }
            return value;
        } catch (URISyntaxException | MalformedURLException error) {
            throw badRequest(label + "接口地址格式无效。");
        }
    }

    static String validateOptionalApiKey(String raw, String label) {
        String key = trimToEmpty(raw);
        if (key.isEmpty()) {
            return "";
        }
        if (key.length() > MAX_KEY_LENGTH) {
            throw badRequest(label + " API Key 长度超出限制。");
        }
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            if (ch < 33 || ch > 126) {
                throw badRequest(label + " API Key 包含不支持的字符。");
            }
        }
        return key;
    }

    private String resolveBaseUrl(ProviderUpdateInput input, String existing, String label) {
        if (input == null || input.baseUrl == null) {
            return validateBaseUrl(existing, label);
        }
        return validateBaseUrl(input.baseUrl, label);
    }

    private String resolveEncryptedKey(ProviderUpdateInput input, String existingEncrypted, String label) {
        if (input == null) {
            return existingEncrypted;
        }
        boolean clear = Boolean.TRUE.equals(input.clearApiKey);
        String newKey = validateOptionalApiKey(input.apiKey, label);
        if (clear && !newKey.isEmpty()) {
            throw badRequest("不能同时提交新的 " + label + " API Key 和清除操作。");
        }
        if (clear) {
            return "";
        }
        if (!newKey.isEmpty()) {
            return encryptKey(newKey);
        }
        return existingEncrypted;
    }

    private static String normalizeProviderOrDefault(String value) {
        String normalized = trimToEmpty(value).toLowerCase(Locale.ROOT);
        return PROVIDER_QIANFAN.equals(normalized) ? PROVIDER_QIANFAN : PROVIDER_BOCHA;
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
