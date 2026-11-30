package com.tpcoworkhub.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses canonical skill metadata from SKILL.md YAML frontmatter.
 * Only inspects top-level frontmatter keys starting at the first line (with optional UTF-8 BOM).
 */
public final class SkillFrontmatter {
    public static final int MAX_SKILL_NAME_LENGTH = 128;

    private SkillFrontmatter() {
    }

    /**
     * Extracts the top-level frontmatter {@code name} value, trimming whitespace and matching outer quotes.
     * Returns {@code null} when frontmatter or {@code name} is missing or empty.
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
}
