package com.tpcoworkhub.common;

import java.math.BigInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SemVer 2.0.0 validator and comparator for desktop client releases, supporting
 * pre-release identifiers such as {@code 0.1.0-rc.84} and {@code 0.1.0-rc.100}.
 */
public final class ClientReleaseSemver {

    private static final int MAX_LENGTH = 64;
    private static final BigInteger MAX_INT = BigInteger.valueOf(Integer.MAX_VALUE);
    private static final Pattern SEMVER = Pattern.compile(
            "^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)"
                    + "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?"
                    + "(?:\\+([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?$");
    private static final Pattern DIGITS_ONLY = Pattern.compile("^[0-9]+$");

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

    /**
     * Estimates how many release steps {@code currentVersion} lags behind {@code latestVersion}
     * purely from SemVer coordinates as a fallback when full release history is not yet accumulated.
     * Returns {@code 0} when {@code latestVersion <= currentVersion}, and at least {@code 1} when newer.
     */
    public static int estimateVersionLag(String currentVersion, String latestVersion) {
        Parsed current = parse(currentVersion);
        Parsed latest = parse(latestVersion);
        if (compareParsed(latest, current) <= 0) {
            return 0;
        }

        if (latest.major.compareTo(current.major) > 0) {
            return Math.max(1, clampPositiveInt(latest.major.subtract(current.major)));
        }

        if (latest.minor.compareTo(current.minor) > 0) {
            return Math.max(1, clampPositiveInt(latest.minor.subtract(current.minor)));
        }

        if (latest.patch.compareTo(current.patch) > 0) {
            if (current.prerelease.length == 0 && latest.prerelease.length == 0) {
                return Math.max(1, clampPositiveInt(latest.patch.subtract(current.patch)));
            }
            return 1;
        }

        // Same major.minor.patch: compare matching numeric pre-release suffix (<prefix>.<digits> or <digits>).
        if (current.prerelease.length > 0 && current.prerelease.length == latest.prerelease.length) {
            int lastIdx = current.prerelease.length - 1;
            boolean samePrefix = true;
            for (int i = 0; i < lastIdx; i++) {
                if (!current.prerelease[i].equals(latest.prerelease[i])) {
                    samePrefix = false;
                    break;
                }
            }
            if (samePrefix
                    && DIGITS_ONLY.matcher(current.prerelease[lastIdx]).matches()
                    && DIGITS_ONLY.matcher(latest.prerelease[lastIdx]).matches()) {
                BigInteger diff = new BigInteger(latest.prerelease[lastIdx])
                        .subtract(new BigInteger(current.prerelease[lastIdx]));
                return Math.max(1, clampPositiveInt(diff));
            }
        }
        return 1;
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

    private static int clampPositiveInt(BigInteger value) {
        if (value.signum() <= 0) {
            return 0;
        }
        if (value.compareTo(MAX_INT) > 0) {
            return Integer.MAX_VALUE;
        }
        return value.intValue();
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
