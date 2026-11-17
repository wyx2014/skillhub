package com.tpcoworkhub.security;

import java.util.Locale;

public enum Severity {
    CRITICAL(40),
    HIGH(20),
    MEDIUM(8),
    LOW(2);

    /** Points deducted from the 100-point score per finding. */
    private final int weight;

    Severity(int weight) {
        this.weight = weight;
    }

    public int weight() {
        return weight;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Parses a configured threshold; "none"/blank/unknown yields null, meaning "never". */
    public static Severity parseOrNull(String value) {
        if (value == null) return null;
        for (Severity severity : values()) {
            if (severity.id().equalsIgnoreCase(value.trim())) return severity;
        }
        return null;
    }

    /** True if this is at least as severe as {@code other}. */
    public boolean atLeast(Severity other) {
        return ordinal() <= other.ordinal();
    }
}
