package com.tpcoworkhub.common;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Parses and validates canonical skill metadata from SKILL.md YAML frontmatter.
 * {@link #parseAndValidate(String)} enforces the desktop TP Cowork / deepseek-harness contract at publish time,
 * while {@link #extractName(String)} and {@link #resolveSkillName(String, String)} preserve legacy read fallback.
 */
public final class SkillFrontmatter {
    public static final int MAX_SKILL_NAME_LENGTH = 128;
    public static final int CANONICAL_NAME_MAX_LENGTH = 64;
    public static final Pattern CANONICAL_NAME_PATTERN = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

    private static final Pattern YAML12_BOOL = Pattern.compile("^(?:true|True|TRUE|false|False|FALSE)$");
    private static final Pattern YAML12_NULL = Pattern.compile("^(?:~|null|Null|NULL|)$");
    private static final Pattern YAML12_INT = Pattern.compile("^(?:[-+]?[0-9]+|0o[0-7]+|0x[0-9a-fA-F]+)$");
    private static final Pattern YAML12_FLOAT = Pattern.compile(
            "^(?:[-+]?(?:\\.[0-9]+|[0-9]+(?:\\.[0-9]*)?)(?:[eE][-+]?[0-9]+)?|[-+]?\\.(?:inf|Inf|INF)|\\.(?:nan|NaN|NAN))$");

    private SkillFrontmatter() {
    }

    /**
     * Strictly parses and validates SKILL.md YAML frontmatter to match TP Cowork {@code parseSkill()} and
     * {@code deepseek-harness} {@code parseSkillFrontmatter()} / {@code parseSkillInvocationPolicy()}.
     * Expects any UTF-8 BOM to have been stripped before invocation.
     */
    public static ParsedFrontmatter parseAndValidate(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            throw new IllegalArgumentException("SKILL.md 内容不能为空，且必须以 YAML Frontmatter 开头（首行精确为 ---）");
        }
        if (markdown.charAt(0) == '\uFEFF') {
            throw new IllegalArgumentException("SKILL.md 不能包含 UTF-8 BOM 头，请保存为无 BOM 的 UTF-8 文件");
        }
        int firstLineEnd = markdown.indexOf('\n');
        if (firstLineEnd < 0) {
            throw new IllegalArgumentException("SKILL.md 缺少合法的 YAML Frontmatter：首行必须精确为 ---");
        }
        String firstLine = stripTrailingCr(markdown.substring(0, firstLineEnd));
        if (!"---".equals(firstLine)) {
            if ("---".equals(firstLine.trim())) {
                throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 首行必须精确为 ---，不能包含多余空格");
            }
            throw new IllegalArgumentException("SKILL.md 必须以 YAML Frontmatter 开头（首行精确为 ---）");
        }

        int yamlStart = firstLineEnd + 1;
        int closingStart = -1;
        int bodyStart = -1;
        boolean sawTrailingSpaceDelimiter = false;

        int lineStart = yamlStart;
        while (lineStart <= markdown.length()) {
            int nextNewline = markdown.indexOf('\n', lineStart);
            int lineEnd = nextNewline < 0 ? markdown.length() : nextNewline;
            String line = stripTrailingCr(markdown.substring(lineStart, lineEnd));
            if ("---".equals(line)) {
                closingStart = lineStart;
                bodyStart = nextNewline < 0 ? markdown.length() : nextNewline + 1;
                break;
            }
            if ("...".equals(line) || "...".equals(line.trim())) {
                throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 结束分隔行必须精确为 ---，不支持 ...");
            }
            if ("---".equals(line.trim())) {
                sawTrailingSpaceDelimiter = true;
            }
            if (nextNewline < 0) {
                break;
            }
            lineStart = nextNewline + 1;
        }
        if (closingStart < 0) {
            if (sawTrailingSpaceDelimiter) {
                throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 结束分隔行必须精确为 ---，不能包含多余空格");
            }
            throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 缺少结束分隔行 ---");
        }

        String yamlText = markdown.substring(yamlStart, closingStart);
        String body = markdown.substring(bodyStart);

        Object parsed;
        try {
            parsed = newYaml12Loader().load(yamlText);
        } catch (YAMLException e) {
            throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 语法无效，请检查字段格式（例如含冒号的文本需使用引号包裹）");
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 解析失败，请检查 YAML 格式");
        }

        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 必须是有效的键值对对象");
        }

        Map<?, ?> rawMap = (Map<?, ?>) parsed;
        Map<String, Object> data = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (!(entry.getKey() instanceof String)) {
                throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 键名必须为字符串");
            }
            data.put((String) entry.getKey(), entry.getValue());
        }

        rejectLegacyInvocationKey(data, "disableModelInvocation", "disable-model-invocation");
        rejectLegacyInvocationKey(data, "modelInvocable", "disable-model-invocation");
        rejectLegacyInvocationKey(data, "userInvocable", "user-invocable");
        validateInvocationBoolean(data, "disable-model-invocation");
        validateInvocationBoolean(data, "user-invocable");

        Object nameValue = data.get("name");
        if (!(nameValue instanceof String) || ((String) nameValue).isEmpty()) {
            throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 缺少必填字段 name");
        }
        String name = (String) nameValue;
        if (name.length() > CANONICAL_NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 字段 name 长度不能超过 64 个字符");
        }
        if (!CANONICAL_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 字段 name 格式不合法（仅允许小写字母、数字和连字符，例如 my-skill）");
        }

        Object descValue = data.get("description");
        if (!(descValue instanceof String) || ((String) descValue).trim().isEmpty()) {
            throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 缺少必填字段 description");
        }
        String description = (String) descValue;

        SkillAuthManifest authManifest = null;
        if (data.containsKey("metadata")) {
            Object metadataValue = data.get("metadata");
            if (metadataValue != null && !(metadataValue instanceof Map)) {
                throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 字段 metadata 必须为键值对对象");
            }
            if (metadataValue instanceof Map) {
                Map<?, ?> metaMap = (Map<?, ?>) metadataValue;
                if (metaMap.containsKey("auth")) {
                    authManifest = SkillAuthManifest.parseAndValidate(metaMap.get("auth"));
                }
            }
        }

        return new ParsedFrontmatter(name, description, body, Collections.unmodifiableMap(data), authManifest);
    }

    /**
     * Extracts the top-level frontmatter {@code name} value, trimming whitespace and matching outer quotes.
     * Returns {@code null} when frontmatter or {@code name} is missing or empty.
     * Kept lenient for backward-compatible reads and migration of historical stored rows.
     */
    public static String extractName(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return null;
        }
        String text = markdown.charAt(0) == '\uFEFF' ? markdown.substring(1) : markdown;
        String[] lines = text.split("\\r?\\n", -1);
        if (lines.length < 3 || !isOpeningDelimiter(lines[0])) {
            return null;
        }
        int closingIndex = -1;
        for (int i = 1; i < lines.length; i++) {
            if (isClosingDelimiter(lines[i])) {
                closingIndex = i;
                break;
            }
        }
        if (closingIndex < 0) {
            return null;
        }
        for (int i = 1; i < closingIndex; i++) {
            String line = lines[i];
            if (line.isEmpty() || Character.isWhitespace(line.charAt(0))) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = line.substring(0, colon).trim();
            if (!"name".equalsIgnoreCase(key)) {
                continue;
            }
            String rawValue = line.substring(colon + 1).trim();
            String value;
            if (isBlockScalar(rawValue)) {
                List<String> parts = new ArrayList<>();
                for (int j = i + 1; j < closingIndex; j++) {
                    String next = lines[j];
                    if (!next.trim().isEmpty() && !Character.isWhitespace(next.charAt(0))) {
                        break;
                    }
                    String trimmed = next.trim();
                    if (!trimmed.isEmpty()) {
                        parts.add(trimmed);
                    }
                }
                value = String.join(" ", parts);
            } else {
                value = unquote(rawValue);
            }
            return normalize(value);
        }
        return null;
    }

    /**
     * Resolves canonical {@code skillName} from SKILL.md frontmatter {@code name}, falling back to {@code fallbackSlug}.
     */
    public static String resolveSkillName(String markdown, String fallbackSlug) {
        String extracted = extractName(markdown);
        if (extracted != null) {
            return extracted;
        }
        return normalize(fallbackSlug);
    }

    public static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > MAX_SKILL_NAME_LENGTH
                ? trimmed.substring(0, MAX_SKILL_NAME_LENGTH).trim()
                : trimmed;
    }

    private static void rejectLegacyInvocationKey(Map<String, Object> data, String legacy, String canonical) {
        if (data.containsKey(legacy)) {
            throw new IllegalArgumentException(
                    "SKILL.md 的 YAML Frontmatter 不支持旧字段 " + legacy + "，请改用 " + canonical);
        }
    }

    private static void validateInvocationBoolean(Map<String, Object> data, String key) {
        if (!data.containsKey(key)) {
            return;
        }
        if (!isValidFrontmatterBoolean(data.get(key))) {
            throw new IllegalArgumentException("SKILL.md 的 YAML Frontmatter 字段 " + key + " 必须为布尔值");
        }
    }

    private static boolean isValidFrontmatterBoolean(Object value) {
        if (value instanceof Boolean) {
            return true;
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            long n = ((Number) value).longValue();
            return n == 0L || n == 1L;
        }
        if (value instanceof String) {
            String lower = ((String) value).toLowerCase(Locale.ROOT);
            return "1".equals(lower) || "0".equals(lower)
                    || "true".equals(lower) || "yes".equals(lower) || "on".equals(lower)
                    || "false".equals(lower) || "no".equals(lower) || "off".equals(lower);
        }
        return false;
    }

    private static Yaml newYaml12Loader() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(50);
        return new Yaml(new SafeConstructor(options), new Representer(), new DumperOptions(), options, new Yaml12Resolver());
    }

    private static String stripTrailingCr(String line) {
        if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') {
            return line.substring(0, line.length() - 1);
        }
        return line;
    }

    private static boolean isOpeningDelimiter(String line) {
        if (!line.startsWith("---")) {
            return false;
        }
        return line.substring(3).trim().isEmpty();
    }

    private static boolean isClosingDelimiter(String line) {
        if (line.startsWith("---")) {
            return line.substring(3).trim().isEmpty();
        }
        if (line.startsWith("...")) {
            return line.substring(3).trim().isEmpty();
        }
        return false;
    }

    private static boolean isBlockScalar(String value) {
        if (value.isEmpty()) {
            return false;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        return "|".equals(lower) || "|-".equals(lower) || "|+".equals(lower)
                || ">".equals(lower) || ">-".equals(lower) || ">+".equals(lower);
    }

    private static String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1).trim();
            }
        }
        return value.trim();
    }

    /** YAML 1.2 Core Schema scalar resolver matching JS {@code yaml} (no YAML 1.1 yes/no bool or timestamp coercion). */
    private static final class Yaml12Resolver extends Resolver {
        @Override
        protected void addImplicitResolvers() {
            addImplicitResolver(Tag.BOOL, YAML12_BOOL, "tTfF");
            addImplicitResolver(Tag.INT, YAML12_INT, "-+0123456789");
            addImplicitResolver(Tag.FLOAT, YAML12_FLOAT, "-+0123456789.");
            addImplicitResolver(Tag.NULL, YAML12_NULL, "~nN\0");
            addImplicitResolver(Tag.NULL, EMPTY, null);
        }
    }

    public static final class ParsedFrontmatter {
        private final String name;
        private final String description;
        private final String body;
        private final Map<String, Object> data;
        private final SkillAuthManifest authManifest;

        public ParsedFrontmatter(String name, String description, String body, Map<String, Object> data) {
            this(name, description, body, data, null);
        }

        public ParsedFrontmatter(String name, String description, String body,
                                 Map<String, Object> data, SkillAuthManifest authManifest) {
            this.name = name;
            this.description = description;
            this.body = body;
            this.data = data;
            this.authManifest = authManifest;
        }

        public String getName() {
            return name;
        }

        public String getDescription() {
            return description;
        }

        public String getBody() {
            return body;
        }

        public Map<String, Object> getData() {
            return data;
        }

        public SkillAuthManifest getAuthManifest() {
            return authManifest;
        }
    }
}
