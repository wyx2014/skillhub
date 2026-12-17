package com.tpcoworkhub.auth;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * In-memory store for short-lived, single-use desktop login handoff codes.
 * Codes are consumed atomically on exchange, immediately erasing the stored accessToken
 * while retaining the COMPLETED status briefly for portal polling.
 * Raw handoff codes and access tokens must never be logged.
 */
@Service
public class DesktopHandoffCodeService {
    public static final long DEFAULT_TTL_MS = 30_000L;
    public static final long MIN_TTL_MS = 5_000L;
    public static final long MAX_TTL_MS = 120_000L;
    public static final long COMPLETED_RETENTION_MS = 60_000L;
    public static final int DEFAULT_MAX_ENTRIES = 10_000;
    public static final int CODE_BYTE_LENGTH = 32;
    public static final Pattern CODE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{32,128}$");

    public enum HandoffStatus {
        PENDING("pending"),
        COMPLETED("completed"),
        EXPIRED("expired");

        private final String value;

        HandoffStatus(String value) {
            this.value = value;
        }

        public String getValue() {
            return value;
        }
    }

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

    public IssuedCode issue(String userId, String accessToken) {
        if (userId == null || userId.trim().isEmpty()) {
            throw new IllegalArgumentException("userId is required");
        }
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
            Entry entry = Entry.pending(userId, accessToken, expiresAtMs);
            while (entries.putIfAbsent(code, entry) != null) {
                code = nextCode();
            }
            return new IssuedCode(code, ttlMs / 1000L);
        }
    }

    /**
     * Atomically consumes and validates a handoff code.
     * Transitions a valid unexpired PENDING entry to COMPLETED, immediately erasing the stored
     * accessToken while retaining the COMPLETED status for {@link #COMPLETED_RETENTION_MS}.
     * Expired, unknown, malformed, or already-consumed codes return {@link Optional#empty()}.
     */
    public Optional<String> exchange(String code) {
        if (!isValidCodeFormat(code)) {
            return Optional.empty();
        }
        AtomicReference<String> consumed = new AtomicReference<>();
        long now = clock.millis();
        entries.computeIfPresent(code, (key, entry) -> {
            if (entry.isExpired(now)) {
                entry.clearToken();
                return null;
            }
            if (entry.status != HandoffStatus.PENDING) {
                return entry;
            }
            String token = entry.accessToken;
            entry.clearToken();
            consumed.set(token);
            return Entry.completed(entry.userId, now + COMPLETED_RETENTION_MS);
        });
        return Optional.ofNullable(consumed.get());
    }

    /**
     * Queries the lifecycle status of a handoff code for the issuing user.
     * Returns EXPIRED for malformed, unknown, expired, or non-owned codes to prevent state probing.
     */
    public HandoffStatus queryStatus(String code, String userId) {
        if (!isValidCodeFormat(code) || userId == null || userId.trim().isEmpty()) {
            return HandoffStatus.EXPIRED;
        }
        Entry entry = entries.get(code);
        if (entry == null) {
            return HandoffStatus.EXPIRED;
        }
        long now = clock.millis();
        if (entry.isExpired(now)) {
            if (entries.remove(code, entry)) {
                entry.clearToken();
            }
            return HandoffStatus.EXPIRED;
        }
        if (!entry.userId.equals(userId)) {
            return HandoffStatus.EXPIRED;
        }
        return entry.status;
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

    boolean hasStoredAccessToken(String code) {
        Entry entry = entries.get(code);
        return entry != null && entry.accessToken != null;
    }

    private void purgeExpired(long now) {
        for (Map.Entry<String, Entry> item : entries.entrySet()) {
            Entry entry = item.getValue();
            if (entry.isExpired(now) && entries.remove(item.getKey(), entry)) {
                entry.clearToken();
            }
        }
    }

    private String nextCode() {
        byte[] bytes = new byte[CODE_BYTE_LENGTH];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static final class Entry {
        private final String userId;
        private volatile String accessToken;
        private final HandoffStatus status;
        private final long expiresAtMs;

        private Entry(String userId, String accessToken, HandoffStatus status, long expiresAtMs) {
            this.userId = userId;
            this.accessToken = accessToken;
            this.status = status;
            this.expiresAtMs = expiresAtMs;
        }

        private static Entry pending(String userId, String accessToken, long expiresAtMs) {
            return new Entry(userId, accessToken, HandoffStatus.PENDING, expiresAtMs);
        }

        private static Entry completed(String userId, long expiresAtMs) {
            return new Entry(userId, null, HandoffStatus.COMPLETED, expiresAtMs);
        }

        private boolean isExpired(long now) {
            return expiresAtMs <= now;
        }

        private void clearToken() {
            this.accessToken = null;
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
