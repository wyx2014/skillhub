package com.tpcoworkhub.auth;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * In-memory store for short-lived, single-use desktop login handoff codes.
 * Codes are consumed atomically on exchange and expire after the configured TTL.
 * Raw handoff codes and access tokens must never be logged.
 */
@Service
public class DesktopHandoffCodeService {
    public static final long DEFAULT_TTL_MS = 30_000L;
    public static final long MIN_TTL_MS = 5_000L;
    public static final long MAX_TTL_MS = 120_000L;
    public static final int DEFAULT_MAX_ENTRIES = 10_000;
    public static final int CODE_BYTE_LENGTH = 32;
    public static final Pattern CODE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{32,128}$");

    private static final int PERIODIC_PURGE_INTERVAL = 64;
    private static final int ALWAYS_PURGE_BELOW_SIZE = 1024;

    private final long ttlMs;
    private final int maxEntries;
    private final Clock clock;
    private final SecureRandom random;
    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final Object issueLock = new Object();
    private long issueCount = 0L;

    @Autowired
    public DesktopHandoffCodeService(
            @Value("${tpcoworkhub.auth.desktop-handoff-ttl-ms:30000}") long ttlMs) {
        this(ttlMs, DEFAULT_MAX_ENTRIES, Clock.systemUTC(), new SecureRandom());
    }

    public DesktopHandoffCodeService(long ttlMs, int maxEntries, Clock clock, SecureRandom random) {
        if (ttlMs < MIN_TTL_MS || ttlMs > MAX_TTL_MS) {
            throw new IllegalArgumentException(
                    "tpcoworkhub.auth.desktop-handoff-ttl-ms must be between "
                            + MIN_TTL_MS + " and " + MAX_TTL_MS + " ms");
        }
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        if (clock == null || random == null) {
            throw new IllegalArgumentException("clock and random are required");
        }
        this.ttlMs = ttlMs;
        this.maxEntries = maxEntries;
        this.clock = clock;
        this.random = random;
    }

    public IssuedCode issue(String accessToken) {
        if (accessToken == null || accessToken.trim().isEmpty()) {
            throw new IllegalArgumentException("accessToken is required");
        }
        long now = clock.millis();
        long expiresAtMs = now + ttlMs;

        synchronized (issueLock) {
            issueCount++;
            if (entries.size() >= maxEntries
                    || entries.size() <= ALWAYS_PURGE_BELOW_SIZE
                    || (issueCount % PERIODIC_PURGE_INTERVAL) == 0L) {
                purgeExpired(now);
            }
            if (entries.size() >= maxEntries) {
                throw new CapacityExceededException("Too many active desktop handoff codes");
            }
            String code = nextCode();
            Entry entry = new Entry(accessToken, expiresAtMs);
            while (entries.putIfAbsent(code, entry) != null) {
                code = nextCode();
            }
            return new IssuedCode(code, ttlMs / 1000L);
        }
    }

    /**
     * Atomically consumes and validates a handoff code.
     * Returns the stored raw accessToken if valid and unexpired, or null otherwise.
     */
    public String exchange(String code) {
        if (!isValidCodeFormat(code)) {
            return null;
        }
        Entry entry = entries.remove(code);
        if (entry == null) {
            return null;
        }
        if (entry.expiresAtMs <= clock.millis()) {
            return null;
        }
        return entry.accessToken;
    }

    public static boolean isValidCodeFormat(String code) {
        return code != null && CODE_PATTERN.matcher(code).matches();
    }

    public long getTtlMs() {
        return ttlMs;
    }

    int activeEntryCount() {
        return entries.size();
    }

    private void purgeExpired(long now) {
        entries.entrySet().removeIf(item -> item.getValue().expiresAtMs <= now);
    }

    private String nextCode() {
        byte[] bytes = new byte[CODE_BYTE_LENGTH];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static final class Entry {
        private final String accessToken;
        private final long expiresAtMs;

        private Entry(String accessToken, long expiresAtMs) {
            this.accessToken = accessToken;
            this.expiresAtMs = expiresAtMs;
        }

        @Override
        public String toString() {
            return "Entry{redacted}";
        }
    }

    public static final class IssuedCode {
        private final String code;
        private final long expiresIn;

        public IssuedCode(String code, long expiresIn) {
            this.code = code;
            this.expiresIn = expiresIn;
        }

        public String getCode() {
            return code;
        }

        public long getExpiresIn() {
            return expiresIn;
        }

        @Override
        public String toString() {
            return "IssuedCode{expiresIn=" + expiresIn + "}";
        }
    }

    public static final class CapacityExceededException extends RuntimeException {
        public CapacityExceededException(String message) {
            super(message);
        }
    }
}
