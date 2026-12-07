package com.tpcoworkhub.common;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.Setter;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Normalized SKILL.md frontmatter {@code metadata.auth} declaration.
 * Serializes deterministically so {@code auth_manifest_json} and its SHA-256 attestation digest stay stable.
 */
@Getter
@Setter
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonPropertyOrder({"mode", "targets", "inject", "reason"})
public class SkillAuthManifest {
    public static final String MODE_HUB_TOKEN = "hub-token";
    public static final int MAX_TARGETS = 20;
    public static final int MAX_REASON_LENGTH = 200;

    private static final Set<String> ALLOWED_INJECT = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList("header", "query", "jsonBody")));
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private String mode;
    private List<String> targets = Collections.emptyList();
    private List<String> inject = Collections.singletonList("header");

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String reason;

    public SkillAuthManifest() {
    }

    public SkillAuthManifest(String mode, List<String> targets, List<String> inject, String reason) {
        this.mode = mode;
        this.targets = targets == null ? Collections.<String>emptyList() : targets;
        this.inject = inject == null ? Collections.singletonList("header") : inject;
        this.reason = reason;
    }

    /**
     * Parses and strictly validates {@code metadata.auth}. Returns {@code null} when absent or null.
     */
    public static SkillAuthManifest parseAndValidate(Object rawAuth) {
        if (rawAuth == null) {
            return null;
        }
        if (!(rawAuth instanceof Map)) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth 必须为键值对对象");
        }
        Map<?, ?> map = (Map<?, ?>) rawAuth;

        Object rawMode = map.get("mode");
        if (!(rawMode instanceof String) || !MODE_HUB_TOKEN.equals(((String) rawMode).trim())) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.mode 必须为 hub-token");
        }

        Object rawTargets = map.get("targets");
        if (!(rawTargets instanceof List)) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 必须为非空 URL 前缀数组");
        }
        List<?> targetList = (List<?>) rawTargets;
        if (targetList.isEmpty()) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 不能为空");
        }
        if (targetList.size() > MAX_TARGETS) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 不能超过 " + MAX_TARGETS + " 个地址");
        }
        Set<String> normalizedTargets = new LinkedHashSet<>();
        for (Object item : targetList) {
            if (!(item instanceof String)) {
                throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 只能包含字符串 URL 前缀");
            }
            normalizedTargets.add(validateAndNormalizeTargetUrl((String) item));
        }

        List<String> normalizedInject;
        Object rawInject = map.get("inject");
        if (rawInject == null) {
            normalizedInject = Collections.singletonList("header");
        } else {
            if (!(rawInject instanceof List)) {
                throw new IllegalArgumentException("SKILL.md 的 metadata.auth.inject 必须为非空数组");
            }
            List<?> injectList = (List<?>) rawInject;
            if (injectList.isEmpty()) {
                throw new IllegalArgumentException("SKILL.md 的 metadata.auth.inject 不能为空");
            }
            Set<String> uniqueInject = new LinkedHashSet<>();
            for (Object item : injectList) {
                if (!(item instanceof String)) {
                    throw new IllegalArgumentException("SKILL.md 的 metadata.auth.inject 仅支持 header、query、jsonBody");
                }
                String mode = ((String) item).trim();
                if (!ALLOWED_INJECT.contains(mode)) {
                    throw new IllegalArgumentException("SKILL.md 的 metadata.auth.inject 包含不支持的方式：" + mode);
                }
                if (!uniqueInject.add(mode)) {
                    throw new IllegalArgumentException("SKILL.md 的 metadata.auth.inject 包含重复项：" + mode);
                }
            }
            normalizedInject = new ArrayList<>(uniqueInject);
        }

        String normalizedReason = null;
        Object rawReason = map.get("reason");
        if (rawReason != null) {
            if (!(rawReason instanceof String)) {
                throw new IllegalArgumentException("SKILL.md 的 metadata.auth.reason 必须为字符串");
            }
            String trimmed = ((String) rawReason).trim();
            if (trimmed.length() > MAX_REASON_LENGTH) {
                throw new IllegalArgumentException("SKILL.md 的 metadata.auth.reason 不能超过 " + MAX_REASON_LENGTH + " 个字符");
            }
            if (!trimmed.isEmpty()) {
                normalizedReason = trimmed;
            }
        }

        return new SkillAuthManifest(
                MODE_HUB_TOKEN,
                new ArrayList<>(normalizedTargets),
                normalizedInject,
                normalizedReason
        );
    }

    public static String validateAndNormalizeTargetUrl(String rawUrl) {
        if (rawUrl == null) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 包含空地址");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 包含空地址");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 包含非法空白或控制字符：" + trimmed);
            }
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (trimmed.indexOf('\\') >= 0 || trimmed.indexOf('?') >= 0 || trimmed.indexOf('#') >= 0
                || trimmed.contains("..") || lower.contains("%2e") || lower.contains("%2f")) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 包含非法路径、查询参数或片段：" + trimmed);
        }

        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 包含无效的 URL 前缀：" + trimmed);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 仅支持 http:// 或 https:// URL 前缀：" + trimmed);
        }
        String rawAuthority = uri.getRawAuthority();
        if (rawAuthority == null || rawAuthority.isEmpty() || rawAuthority.indexOf('@') >= 0 || uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 不允许包含用户信息或缺少主机名：" + trimmed);
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 不允许包含查询参数或锚点：" + trimmed);
        }
        String host = uri.getHost();
        if (host == null || host.trim().isEmpty()) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 缺少合法的主机名：" + trimmed);
        }
        int port = uri.getPort();
        if (rawAuthority.indexOf(':') >= 0 && (port < 1 || port > 65535)) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets 端口号不合法：" + trimmed);
        }
        String rawPath = uri.getRawPath();
        String path = (rawPath == null || rawPath.isEmpty()) ? "/" : rawPath;
        if (!path.startsWith("/")) {
            throw new IllegalArgumentException("SKILL.md 的 metadata.auth.targets URL 路径不合法：" + trimmed);
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        out.append(scheme).append("://").append(normalizedHost);
        if (port > 0) {
            out.append(':').append(port);
        }
        out.append(path);
        return out.toString();
    }

    public static String toCanonicalJson(SkillAuthManifest manifest) {
        if (manifest == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(manifest);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize SkillAuthManifest", e);
        }
    }

    public static SkillAuthManifest fromJsonOrNull(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readValue(json, SkillAuthManifest.class);
        } catch (Exception e) {
            return null;
        }
    }
}
