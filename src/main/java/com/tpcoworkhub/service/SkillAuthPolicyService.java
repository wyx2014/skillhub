package com.tpcoworkhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.dto.SkillAuthPolicyDto;
import com.tpcoworkhub.dto.SkillAuthPolicyDto.AdminPolicyResponse;
import com.tpcoworkhub.dto.SkillAuthPolicyDto.ClientConfigView;
import com.tpcoworkhub.dto.SkillAuthPolicyDto.TargetRule;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Manages the singleton enterprise Skill Auth target allowlist (skill_auth_policy id=1)
 * and builds the client-config skillAuth payload.
 */
@Service
public class SkillAuthPolicyService {
    public static final int POLICY_VERSION = 1;
    public static final List<String> ALL_INJECT_MODES = Collections.unmodifiableList(
            Arrays.asList("header", "query", "jsonBody"));
    public static final List<String> ALL_TOKEN_FORMS = Collections.unmodifiableList(
            Arrays.asList("bearer", "raw"));
    private static final int MAX_TARGETS = 200;
    private static final int MAX_LABEL_LENGTH = 80;
    private static final int MAX_HOST_LENGTH = 253;
    private static final int MAX_PATH_PREFIXES = 50;
    private static final int MAX_PORTS = 32;

    private static final Pattern RULE_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,63}$");
    private static final Pattern DNS_LABEL_PATTERN = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$");
    private static final Pattern DIGITS_ONLY = Pattern.compile("^[0-9]+$");

    private static final Set<String> ALLOWED_SCHEMES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList("https", "http")));
    private static final Set<String> ALLOWED_INJECT = Collections.unmodifiableSet(
            new LinkedHashSet<>(ALL_INJECT_MODES));
    private static final Set<String> ALLOWED_TOKEN_FORMS = Collections.unmodifiableSet(
            new LinkedHashSet<>(ALL_TOKEN_FORMS));

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final String seedTargetsJson;
    private final Set<String> allowedInsecureHosts;

    @Autowired
    public SkillAuthPolicyService(
            JdbcTemplate jdbc,
            ObjectMapper json,
            @Value("${tpcoworkhub.skill-auth.targets-json:}") String seedTargetsJson,
            @Value("${tpcoworkhub.skill-auth.insecure-hosts:isptest.tpasset.com}") String insecureHostsCsv) {
        this.jdbc = jdbc;
        this.json = json == null ? new ObjectMapper() : json;
        this.seedTargetsJson = seedTargetsJson == null ? "" : seedTargetsJson.trim();
        this.allowedInsecureHosts = parseInsecureHosts(insecureHostsCsv);
    }

    public AdminPolicyResponse getAdminPolicy() {
        StoredPolicy stored = loadOrSeedPolicy();
        return new AdminPolicyResponse(POLICY_VERSION, stored.revision, stored.targets, stored.updatedBy, stored.updatedAt);
    }

    public AdminPolicyResponse savePolicy(List<TargetRule> rawTargets, String updatedBy) {
        if (rawTargets == null) {
            throw new IllegalArgumentException("targets 不能为空");
        }
        List<TargetRule> normalized = validateAndNormalizeTargets(rawTargets);
        StoredPolicy current = loadExistingRow();
        long now = System.currentTimeMillis();
        String revision = nextRevision(current == null ? null : current.revision, now);
        String policyJson = encodeTargets(normalized);
        upsertPolicyRow(policyJson, revision, updatedBy, now);
        return new AdminPolicyResponse(POLICY_VERSION, revision, normalized, updatedBy, now);
    }

    /** Builds the client-config skillAuth block (enabled targets normalized to full inject/tokenForms, empty revoked list). */
    public ClientConfigView clientView() {
        StoredPolicy stored = loadOrSeedPolicy();
        List<TargetRule> enabledTargets = new ArrayList<>();
        for (TargetRule rule : stored.targets) {
            if (rule.isEnabled()) {
                enabledTargets.add(normalizeLoadedRule(rule));
            }
        }
        return new ClientConfigView(POLICY_VERSION, stored.revision, enabledTargets, Collections.<String>emptyList());
    }

    public List<TargetRule> validateAndNormalizeTargets(List<TargetRule> rawTargets) {
        if (rawTargets == null) {
            throw new IllegalArgumentException("targets 不能为空");
        }
        if (rawTargets.size() > MAX_TARGETS) {
            throw new IllegalArgumentException("白名单规则数量不能超过 " + MAX_TARGETS);
        }
        Set<String> seenIds = new LinkedHashSet<>();
        List<TargetRule> normalized = new ArrayList<>(rawTargets.size());
        for (TargetRule raw : rawTargets) {
            if (raw == null) {
                throw new IllegalArgumentException("白名单规则不能为空");
            }
            TargetRule rule = validateAndNormalizeRule(raw, seenIds);
            if (!seenIds.add(rule.getId())) {
                throw new IllegalArgumentException("白名单规则 ID 重复：" + rule.getId());
            }
            normalized.add(rule);
        }
        return normalized;
    }

    private TargetRule validateAndNormalizeRule(TargetRule raw, Set<String> seenIds) {
        String rawId = trimToEmpty(raw.getId());
        if (!rawId.isEmpty() && !RULE_ID_PATTERN.matcher(rawId).matches()) {
            throw new IllegalArgumentException("规则 ID 必须为小写字母、数字、下划线或短横线，且以字母或数字开头（最多 64 字符）：" + rawId);
        }

        String label = trimToEmpty(raw.getLabel());
        String idForMsg = rawId.isEmpty() ? label : rawId;
        if (label.isEmpty() || label.length() > MAX_LABEL_LENGTH) {
            throw new IllegalArgumentException("规则名称不能为空且不能超过 " + MAX_LABEL_LENGTH + " 个字符：" + idForMsg);
        }

        List<String> rawSchemes = (raw.getSchemes() == null || raw.getSchemes().isEmpty())
                ? Collections.singletonList("https")
                : raw.getSchemes();
        List<String> schemes = normalizeEnumSubset(rawSchemes, ALLOWED_SCHEMES, "schemes", idForMsg, true);
        String hostPattern = validateHostPattern(raw.getHostPattern(), schemes.contains("http"), idForMsg);
        String id = rawId.isEmpty() ? generateUniqueRuleId(hostPattern, label, seenIds) : rawId;
        List<Integer> ports = validatePorts(raw.getPorts(), id);
        List<String> rawPrefixes = (raw.getPathPrefixes() == null || raw.getPathPrefixes().isEmpty())
                ? Collections.singletonList("/")
                : raw.getPathPrefixes();
        List<String> pathPrefixes = validatePathPrefixes(rawPrefixes, id);
        // Validate any caller-supplied inject/tokenForms values, then always normalize to full defaults for simplicity.
        if (raw.getInject() != null && !raw.getInject().isEmpty()) {
            normalizeEnumSubset(raw.getInject(), ALLOWED_INJECT, "inject", id, false);
        }
        if (raw.getTokenForms() != null && !raw.getTokenForms().isEmpty()) {
            normalizeEnumSubset(raw.getTokenForms(), ALLOWED_TOKEN_FORMS, "tokenForms", id, false);
        }

        TargetRule normalized = new TargetRule();
        normalized.setId(id);
        normalized.setLabel(label);
        normalized.setSchemes(schemes);
        normalized.setHostPattern(hostPattern);
        normalized.setPorts(ports);
        normalized.setPathPrefixes(pathPrefixes);
        normalized.setInject(new ArrayList<>(ALL_INJECT_MODES));
        normalized.setTokenForms(new ArrayList<>(ALL_TOKEN_FORMS));
        normalized.setEnabled(raw.isEnabled());
        return normalized;
    }

    private static TargetRule normalizeLoadedRule(TargetRule stored) {
        TargetRule copy = new TargetRule();
        copy.setId(stored.getId());
        copy.setLabel(stored.getLabel());
        copy.setSchemes(stored.getSchemes() == null || stored.getSchemes().isEmpty()
                ? Collections.singletonList("https")
                : new ArrayList<>(stored.getSchemes()));
        copy.setHostPattern(stored.getHostPattern());
        copy.setPorts(stored.getPorts() == null ? Collections.<Integer>emptyList() : new ArrayList<>(stored.getPorts()));
        copy.setPathPrefixes(stored.getPathPrefixes() == null || stored.getPathPrefixes().isEmpty()
                ? Collections.singletonList("/")
                : new ArrayList<>(stored.getPathPrefixes()));
        copy.setInject(new ArrayList<>(ALL_INJECT_MODES));
        copy.setTokenForms(new ArrayList<>(ALL_TOKEN_FORMS));
        copy.setEnabled(stored.isEnabled());
        return copy;
    }

    private static String generateUniqueRuleId(String hostPattern, String label, Set<String> seenIds) {
        String source = hostPattern != null && !hostPattern.isEmpty() ? hostPattern : label;
        String base = source.toLowerCase(Locale.ROOT)
                .replace("*.", "sub-")
                .replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("^-+|-+$", "");
        if (base.isEmpty() || !Character.isLetterOrDigit(base.charAt(0))) {
            base = "rule" + (base.isEmpty() ? "" : "-" + base);
        }
        if (base.length() > 56) {
            base = base.substring(0, 56).replaceAll("-+$", "");
        }
        String candidate = base;
        int suffix = 2;
        while (seenIds.contains(candidate)) {
            candidate = base + "-" + (suffix++);
        }
        return candidate;
    }

    private String validateHostPattern(String rawHost, boolean allowsHttp, String ruleId) {
        String host = trimToEmpty(rawHost).toLowerCase(Locale.ROOT);
        if (host.isEmpty() || host.length() > MAX_HOST_LENGTH) {
            throw new IllegalArgumentException("规则 " + ruleId + " 的主机匹配规则不能为空或超过 253 个字符");
        }
        if (containsForbiddenHostChars(host)) {
            throw new IllegalArgumentException("规则 " + ruleId + " 的主机匹配规则包含非法字符：" + host);
        }
        if ("*".equals(host)) {
            throw new IllegalArgumentException("规则 " + ruleId + " 不允许使用全局通配符 *");
        }
        boolean wildcard = host.startsWith("*.");
        if (wildcard) {
            String suffix = host.substring(2);
            if (suffix.isEmpty() || suffix.indexOf('*') >= 0 || suffix.startsWith(".") || suffix.endsWith(".")
                    || suffix.contains("..")) {
                throw new IllegalArgumentException("规则 " + ruleId + " 的通配符域名格式无效：" + host);
            }
            if (isIpv4(suffix)) {
                throw new IllegalArgumentException("规则 " + ruleId + " 不允许对 IP 地址使用通配符：" + host);
            }
            String[] labels = suffix.split("\\.", -1);
            if (labels.length < 2) {
                throw new IllegalArgumentException("规则 " + ruleId + " 的通配符域名至少需要两级后缀（例如 *.example.com）：" + host);
            }
            validateDnsLabels(labels, ruleId, host);
            if (allowsHttp) {
                throw new IllegalArgumentException("规则 " + ruleId + " 启用 http 协议时不允许使用通配符域名：" + host);
            }
            return host;
        }
        if (host.indexOf('*') >= 0 || host.startsWith(".") || host.endsWith(".") || host.contains("..")) {
            throw new IllegalArgumentException("规则 " + ruleId + " 的主机匹配规则无效：" + host);
        }
        if (isIpv4(host)) {
            if (allowsHttp && !isAllowedInsecureHttpHost(host)) {
                throw new IllegalArgumentException("规则 " + ruleId + " 启用 http 协议时仅允许回环地址、私网 IP 或已配置的内网测试主机：" + host);
            }
            return host;
        }
        String[] labels = host.split("\\.", -1);
        validateDnsLabels(labels, ruleId, host);
        if (allowsHttp && !isAllowedInsecureHttpHost(host)) {
            throw new IllegalArgumentException("规则 " + ruleId + " 启用 http 协议时仅允许回环地址、私网 IP 或已配置的内网测试主机：" + host);
        }
        return host;
    }

    private static void validateDnsLabels(String[] labels, String ruleId, String originalHost) {
        if (labels.length == 0) {
            throw new IllegalArgumentException("规则 " + ruleId + " 的主机匹配规则无效：" + originalHost);
        }
        for (String label : labels) {
            if (!DNS_LABEL_PATTERN.matcher(label).matches()) {
                throw new IllegalArgumentException("规则 " + ruleId + " 的主机名标签无效：" + originalHost);
            }
        }
        String lastLabel = labels[labels.length - 1];
        if (DIGITS_ONLY.matcher(lastLabel).matches()) {
            throw new IllegalArgumentException("规则 " + ruleId + " 的主机匹配规则无效：" + originalHost);
        }
    }

    private boolean isAllowedInsecureHttpHost(String host) {
        if ("localhost".equals(host) || "127.0.0.1".equals(host)) {
            return true;
        }
        if (isRfc1918PrivateIpv4(host)) {
            return true;
        }
        return allowedInsecureHosts.contains(host);
    }

    static boolean isIpv4(String value) {
        int[] octets = parseIpv4(value);
        return octets != null;
    }

    static boolean isRfc1918PrivateIpv4(String value) {
        int[] octets = parseIpv4(value);
        if (octets == null) {
            return false;
        }
        if (octets[0] == 10) {
            return true;
        }
        if (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31) {
            return true;
        }
        return octets[0] == 192 && octets[1] == 168;
    }

    private static int[] parseIpv4(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3 || !DIGITS_ONLY.matcher(part).matches()) {
                return null;
            }
            if (part.length() > 1 && part.charAt(0) == '0') {
                return null;
            }
            int num = Integer.parseInt(part);
            if (num < 0 || num > 255) {
                return null;
            }
            octets[i] = num;
        }
        return octets;
    }

    private static boolean containsForbiddenHostChars(String host) {
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)
                    || c == '@' || c == ':' || c == '/' || c == '\\' || c == '?' || c == '#') {
                return true;
            }
        }
        return false;
    }

    private static List<Integer> validatePorts(List<Integer> rawPorts, String ruleId) {
        if (rawPorts == null || rawPorts.isEmpty()) {
            return Collections.emptyList();
        }
        if (rawPorts.size() > MAX_PORTS) {
            throw new IllegalArgumentException("规则 " + ruleId + " 的端口数量不能超过 " + MAX_PORTS);
        }
        Set<Integer> unique = new LinkedHashSet<>();
        for (Integer port : rawPorts) {
            if (port == null || port.intValue() < 1 || port.intValue() > 65535) {
                throw new IllegalArgumentException("规则 " + ruleId + " 包含非法端口：" + port);
            }
            if (!unique.add(port)) {
                throw new IllegalArgumentException("规则 " + ruleId + " 包含重复端口：" + port);
            }
        }
        return new ArrayList<>(unique);
    }

    private static List<String> validatePathPrefixes(List<String> rawPrefixes, String ruleId) {
        if (rawPrefixes == null || rawPrefixes.isEmpty()) {
            throw new IllegalArgumentException("规则 " + ruleId + " 至少需要配置一个 pathPrefixes");
        }
        if (rawPrefixes.size() > MAX_PATH_PREFIXES) {
            throw new IllegalArgumentException("规则 " + ruleId + " 的 pathPrefixes 数量不能超过 " + MAX_PATH_PREFIXES);
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String raw : rawPrefixes) {
            String prefix = trimToEmpty(raw);
            if (!prefix.startsWith("/")) {
                throw new IllegalArgumentException("规则 " + ruleId + " 的路径前缀必须以 / 开头：" + prefix);
            }
            String lower = prefix.toLowerCase(Locale.ROOT);
            if (prefix.contains("..") || lower.contains("%2e") || lower.contains("%2f")
                    || prefix.indexOf('\\') >= 0 || prefix.indexOf('?') >= 0 || prefix.indexOf('#') >= 0
                    || containsWhitespaceOrControl(prefix)) {
                throw new IllegalArgumentException("规则 " + ruleId + " 的路径前缀包含非法片段或字符：" + prefix);
            }
            unique.add(prefix);
        }
        return new ArrayList<>(unique);
    }

    private static List<String> normalizeEnumSubset(List<String> rawValues, Set<String> allowed,
                                                    String fieldName, String ruleId, boolean lowercase) {
        if (rawValues == null || rawValues.isEmpty()) {
            throw new IllegalArgumentException("规则 " + ruleId + " 的 " + fieldName + " 不能为空");
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String raw : rawValues) {
            String value = trimToEmpty(raw);
            if (lowercase) {
                value = value.toLowerCase(Locale.ROOT);
            }
            if (!allowed.contains(value)) {
                throw new IllegalArgumentException("规则 " + ruleId + " 的 " + fieldName + " 包含不支持的值：" + raw);
            }
            if (!unique.add(value)) {
                throw new IllegalArgumentException("规则 " + ruleId + " 的 " + fieldName + " 包含重复值：" + value);
            }
        }
        return new ArrayList<>(unique);
    }

    private static boolean containsWhitespaceOrControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return true;
            }
        }
        return false;
    }

    private StoredPolicy loadOrSeedPolicy() {
        StoredPolicy existing = loadExistingRow();
        if (existing != null) {
            return existing;
        }
        List<TargetRule> seeded = parseSeedTargets();
        long now = System.currentTimeMillis();
        String revision = String.valueOf(now);
        String policyJson = encodeTargets(seeded);
        jdbc.update(
                "INSERT IGNORE INTO `skill_auth_policy` (`id`, `policy_json`, `revision`, `updated_by`, `updated_at`) "
                        + "VALUES (1, ?, ?, ?, ?)",
                policyJson, revision, "system", now);
        StoredPolicy afterInsert = loadExistingRow();
        return afterInsert != null ? afterInsert : new StoredPolicy(seeded, revision, "system", now);
    }

    private StoredPolicy loadExistingRow() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT `policy_json`, `revision`, `updated_by`, `updated_at` FROM `skill_auth_policy` WHERE `id` = 1");
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        String policyJson = row.get("policy_json") == null ? "[]" : String.valueOf(row.get("policy_json"));
        String revision = row.get("revision") == null ? "0" : String.valueOf(row.get("revision"));
        String updatedBy = row.get("updated_by") == null ? null : String.valueOf(row.get("updated_by"));
        long updatedAt = row.get("updated_at") instanceof Number ? ((Number) row.get("updated_at")).longValue() : 0L;
        List<TargetRule> targets = decodeTargets(policyJson);
        return new StoredPolicy(targets, revision, updatedBy, updatedAt);
    }

    private void upsertPolicyRow(String policyJson, String revision, String updatedBy, long updatedAt) {
        jdbc.update(
                "INSERT INTO `skill_auth_policy` (`id`, `policy_json`, `revision`, `updated_by`, `updated_at`) "
                        + "VALUES (1, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE `policy_json` = VALUES(`policy_json`), "
                        + "`revision` = VALUES(`revision`), `updated_by` = VALUES(`updated_by`), "
                        + "`updated_at` = VALUES(`updated_at`)",
                policyJson, revision, updatedBy, updatedAt);
    }

    private List<TargetRule> parseSeedTargets() {
        if (seedTargetsJson.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            JsonNode root = json.readTree(seedTargetsJson);
            JsonNode arrayNode = root != null && root.isObject() && root.has("targets") ? root.get("targets") : root;
            if (arrayNode == null || !arrayNode.isArray()) {
                throw new IllegalArgumentException("TPCOWORKHUB_SKILL_AUTH_TARGETS_JSON must be a JSON array or {\"targets\":[...]}");
            }
            List<TargetRule> parsed = json.convertValue(arrayNode, new TypeReference<List<TargetRule>>() {});
            return validateAndNormalizeTargets(parsed);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Invalid TPCOWORKHUB_SKILL_AUTH_TARGETS_JSON configuration", e);
        }
    }

    private List<TargetRule> decodeTargets(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            JsonNode root = json.readTree(rawJson);
            JsonNode arrayNode = root != null && root.isObject() && root.has("targets") ? root.get("targets") : root;
            if (arrayNode == null || !arrayNode.isArray()) {
                return Collections.emptyList();
            }
            List<TargetRule> rules = json.convertValue(arrayNode, new TypeReference<List<TargetRule>>() {});
            if (rules == null || rules.isEmpty()) {
                return Collections.emptyList();
            }
            List<TargetRule> normalized = new ArrayList<>(rules.size());
            for (TargetRule rule : rules) {
                if (rule != null) {
                    normalized.add(normalizeLoadedRule(rule));
                }
            }
            return normalized;
        } catch (Exception e) {
            throw new IllegalStateException("Invalid stored skill_auth_policy JSON", e);
        }
    }

    private String encodeTargets(List<TargetRule> targets) {
        try {
            return json.writeValueAsString(targets);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize skill_auth_policy targets", e);
        }
    }

    private static String nextRevision(String previous, long now) {
        long candidate = now;
        if (previous != null) {
            try {
                long prevNum = Long.parseLong(previous.trim());
                if (prevNum >= candidate) {
                    candidate = prevNum + 1L;
                }
            } catch (NumberFormatException ignored) {
                // Non-numeric legacy revision; numeric epoch ms strictly replaces it.
            }
        }
        return String.valueOf(candidate);
    }

    private static Set<String> parseInsecureHosts(String csv) {
        if (csv == null || csv.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> hosts = new LinkedHashSet<>();
        for (String item : csv.split(",")) {
            String host = item.trim().toLowerCase(Locale.ROOT);
            if (!host.isEmpty()) {
                hosts.add(host);
            }
        }
        return Collections.unmodifiableSet(hosts);
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static final class StoredPolicy {
        private final List<TargetRule> targets;
        private final String revision;
        private final String updatedBy;
        private final long updatedAt;

        private StoredPolicy(List<TargetRule> targets, String revision, String updatedBy, long updatedAt) {
            this.targets = targets;
            this.revision = revision;
            this.updatedBy = updatedBy;
            this.updatedAt = updatedAt;
        }
    }
}
