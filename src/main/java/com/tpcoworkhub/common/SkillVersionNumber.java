package com.tpcoworkhub.common;

import java.math.BigInteger;
import java.util.regex.Pattern;

/** Stable semantic versions, compared numerically rather than lexicographically. */
public final class SkillVersionNumber {
    private static final Pattern FORMAT = Pattern.compile("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)");

    private SkillVersionNumber() {}

    public static boolean isValid(String version) {
        return version != null && version.length() <= 64 && FORMAT.matcher(version).matches();
    }

    public static void validate(String version) {
        if (!isValid(version)) {
            throw new IllegalArgumentException("版本号格式必须为 主版本.次版本.修订号，例如 1.0.0，不能包含前导零");
        }
    }

    public static int compare(String left, String right) {
        validate(left);
        validate(right);
        String[] a = left.split("\\.");
        String[] b = right.split("\\.");
        for (int i = 0; i < 3; i++) {
            int result = new BigInteger(a[i]).compareTo(new BigInteger(b[i]));
            if (result != 0) return result;
        }
        return 0;
    }
}
