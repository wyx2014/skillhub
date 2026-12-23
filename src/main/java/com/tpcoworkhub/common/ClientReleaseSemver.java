package com.tpcoworkhub.common;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SemVer 2.0.0 validator and comparator for desktop client releases, supporting
 * pre-release identifiers such as {@code 0.1.0-rc.84} and {@code 0.1.0-rc.100}.
 */
public final class ClientReleaseSemver {

    private static final int MAX_LENGTH = 64;
    private static final Pattern SEMVER = Pattern.compile(
            "^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)"
                    + "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?"
                    + "(?:\\+([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?$");
    private static final Pattern DIGITS_ONLY = Pattern.compile("^[0-9]+$");
    private static final Pattern PRERELEASE_TOKEN_SPLIT = Pattern.compile("[.-]");
    private static final Set<String> DISALLOWED_PRERELEASE_TOKENS = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList(
                    "unsigned", "signed", "portable", "setup", "installer",
                    "win", "win32", "win64", "windows",
                    "linux", "kylin", "mac", "macos", "darwin", "osx",
                    "x64", "amd64", "arm64", "aarch64", "ia32", "x86")));

    private ClientReleaseSemver() {
    }

    public static boolean isValid(String version) {
        if (version == null || version.isEmpty() || version.length() > MAX_LENGTH) {
            return false;
        }
        Matcher m = SEMVER.matcher(version);
        if (!m.matches()) {
            return false;
        }
        String prerelease = m.group(4);
        if (prerelease != null) {
            String[] parts = prerelease.split("\\.", -1);
            for (String part : parts) {
                if (part.isEmpty()) {
                    return false;
                }
                if (DIGITS_ONLY.matcher(part).matches() && part.length() > 1 && part.charAt(0) == '0') {
                    return false;
                }
            }
        }
        return true;
    }

    public static void validate(String version) {
        if (!isValid(version)) {
            throw new IllegalArgumentException("版本号格式必须符合 SemVer 规范，例如 0.1.0-rc.85 或 1.0.0");
        }
    }

    /**
     * Validates a release version for new uploads while rejecting platform/arch/packaging suffixes
     * in prerelease identifiers. Existing stored releases continue using {@link #isValid} / {@link #compare}
     * so historical records remain readable and withdrawable.
     */
    public static void validateForUpload(String version) {
        validate(version);
        if (hasDisallowedPrereleaseToken(version)) {
            throw new IllegalArgumentException("版本号不能包含平台、架构或 unsigned 等打包后缀（如 0.1.0-rc.90）");
        }
    }

    public static boolean hasDisallowedPrereleaseToken(String version) {
        if (version == null) {
            return false;
        }
        Matcher m = SEMVER.matcher(version);
        if (!m.matches()) {
            return false;
        }
        String prerelease = m.group(4);
        if (prerelease == null) {
            return false;
        }
        for (String token : PRERELEASE_TOKEN_SPLIT.split(prerelease)) {
            if (DISALLOWED_PRERELEASE_TOKENS.contains(token.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** Trims and removes an optional leading 'v'/'V' from client-reported currentVersion before validating. */
    public static String normalizeClientVersion(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("currentVersion 不能为空");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > 1 && (trimmed.charAt(0) == 'v' || trimmed.charAt(0) == 'V')) {
            trimmed = trimmed.substring(1);
        }
        validate(trimmed);
        return trimmed;
    }

    /**
     * Strips optional SemVer build metadata ({@code +...}) so versions with identical precedence share one key.
     */
    public static String canonicalPrecedence(String version) {
        validate(version);
        int plus = version.indexOf('+');
        return plus >= 0 ? version.substring(0, plus) : version;
    }

    /**
     * Compares two valid SemVer strings according to SemVer 2.0.0 §11.
     * Build metadata (+...) is ignored for precedence.
     */
    public static int compare(String left, String right) {
        return compareParsed(parse(left), parse(right));
    }

    private static int compareParsed(Parsed a, Parsed b) {
        int cmp = a.major.compareTo(b.major);
        if (cmp != 0) {
            return cmp;
        }
        cmp = a.minor.compareTo(b.minor);
        if (cmp != 0) {
            return cmp;
        }
        cmp = a.patch.compareTo(b.patch);
        if (cmp != 0) {
            return cmp;
        }

        if (a.prerelease.length == 0 && b.prerelease.length == 0) {
            return 0;
        }
        if (a.prerelease.length == 0) {
            return 1;
        }
        if (b.prerelease.length == 0) {
            return -1;
        }

        int minLen = Math.min(a.prerelease.length, b.prerelease.length);
        for (int i = 0; i < minLen; i++) {
            String leftId = a.prerelease[i];
            String rightId = b.prerelease[i];
            if (leftId.equals(rightId)) {
                continue;
            }
            boolean leftNum = DIGITS_ONLY.matcher(leftId).matches();
            boolean rightNum = DIGITS_ONLY.matcher(rightId).matches();
            if (leftNum && rightNum) {
                cmp = new BigInteger(leftId).compareTo(new BigInteger(rightId));
                if (cmp != 0) {
                    return cmp;
                }
            } else if (leftNum) {
                return -1;
            } else if (rightNum) {
                return 1;
            } else {
                cmp = leftId.compareTo(rightId);
                if (cmp != 0) {
                    return cmp;
                }
            }
        }
        return Integer.compare(a.prerelease.length, b.prerelease.length);
    }

    private static Parsed parse(String version) {
        validate(version);
        Matcher m = SEMVER.matcher(version);
        if (!m.matches()) {
            throw new IllegalArgumentException("无效版本号: " + version);
        }
        BigInteger major = new BigInteger(m.group(1));
        BigInteger minor = new BigInteger(m.group(2));
        BigInteger patch = new BigInteger(m.group(3));
        String pre = m.group(4);
        String[] prerelease = pre == null ? new String[0] : pre.split("\\.", -1);
        return new Parsed(major, minor, patch, prerelease);
    }

    private static final class Parsed {
        final BigInteger major;
        final BigInteger minor;
        final BigInteger patch;
        final String[] prerelease;

        Parsed(BigInteger major, BigInteger minor, BigInteger patch, String[] prerelease) {
            this.major = major;
            this.minor = minor;
            this.patch = patch;
            this.prerelease = prerelease;
        }
    }
}
