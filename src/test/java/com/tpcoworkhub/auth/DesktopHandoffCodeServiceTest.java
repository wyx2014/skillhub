package com.tpcoworkhub.auth;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class DesktopHandoffCodeServiceTest {

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        private MutableClock(long initialMillis) {
            this.millis = new AtomicLong(initialMillis);
        }

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public long millis() {
            return millis.get();
        }
    }

    @Test
    void validatesConfiguredTtlBoundsAndRequiredIssueArguments() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        assertThrows(IllegalArgumentException.class,
                () -> new DesktopHandoffCodeService(4_999L, 100, clock, new SecureRandom()));
        assertThrows(IllegalArgumentException.class,
                () -> new DesktopHandoffCodeService(120_001L, 100, clock, new SecureRandom()));
        assertThrows(IllegalArgumentException.class,
                () -> new DesktopHandoffCodeService(0L, 100, clock, new SecureRandom()));
        assertThrows(IllegalArgumentException.class,
                () -> new DesktopHandoffCodeService(-1000L, 100, clock, new SecureRandom()));

        DesktopHandoffCodeService minTtl = new DesktopHandoffCodeService(5_000L, 100, clock, new SecureRandom());
        assertEquals(5_000L, minTtl.getTtlMs());
        assertEquals(5L, minTtl.issue("user-min", "token-min").getExpiresIn());

        DesktopHandoffCodeService maxTtl = new DesktopHandoffCodeService(120_000L, 100, clock, new SecureRandom());
        assertEquals(120_000L, maxTtl.getTtlMs());
        assertEquals(120L, maxTtl.issue("user-max", "token-max").getExpiresIn());

        assertThrows(IllegalArgumentException.class, () -> minTtl.issue(null, "token"));
        assertThrows(IllegalArgumentException.class, () -> minTtl.issue("   ", "token"));
        assertThrows(IllegalArgumentException.class, () -> minTtl.issue("user-1", null));
        assertThrows(IllegalArgumentException.class, () -> minTtl.issue("user-1", "   "));
    }

    @Test
    void issues43CharBase64UrlCodeConsumesOnceWipesTokenAndRetainsCompletedStatusFor60Seconds() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 100, clock, new SecureRandom());
        String rawToken = "header-part.signature-part-unchanged";

        DesktopHandoffCodeService.IssuedCode issued = service.issue("user-1", rawToken);
        assertEquals(43, issued.getCode().length());
        assertTrue(DesktopHandoffCodeService.isValidCodeFormat(issued.getCode()));
        assertEquals(30L, issued.getExpiresIn());
        assertFalse(issued.toString().contains(issued.getCode()));
        assertEquals(1, service.activeEntryCount());
        assertTrue(service.hasStoredAccessToken(issued.getCode()));
        assertEquals(DesktopHandoffCodeService.HandoffStatus.PENDING,
                service.queryStatus(issued.getCode(), "user-1"));

        // Still valid right before expiry boundary.
        clock.advanceMillis(29_999L);
        assertEquals(DesktopHandoffCodeService.HandoffStatus.PENDING,
                service.queryStatus(issued.getCode(), "user-1"));
        assertEquals(Optional.of(rawToken), service.exchange(issued.getCode()));

        // Immediately after exchange: token is wiped in memory, status becomes COMPLETED, replay fails.
        assertFalse(service.hasStoredAccessToken(issued.getCode()));
        assertEquals(1, service.activeEntryCount());
        assertEquals(DesktopHandoffCodeService.HandoffStatus.COMPLETED,
                service.queryStatus(issued.getCode(), "user-1"));
        assertEquals(Optional.empty(), service.exchange(issued.getCode()));
        assertEquals(DesktopHandoffCodeService.HandoffStatus.COMPLETED,
                service.queryStatus(issued.getCode(), "user-1"));

        // COMPLETED status remains readable right before the 60s retention boundary.
        clock.advanceMillis(59_999L);
        assertEquals(DesktopHandoffCodeService.HandoffStatus.COMPLETED,
                service.queryStatus(issued.getCode(), "user-1"));

        // At 60s retention boundary, status becomes EXPIRED and entry is purged.
        clock.advanceMillis(1L);
        assertEquals(DesktopHandoffCodeService.HandoffStatus.EXPIRED,
                service.queryStatus(issued.getCode(), "user-1"));
        assertEquals(0, service.activeEntryCount());
    }

    @Test
    void rejectsExpiredCodesAtExactTtlBoundaryAndPurgesOnExchangeOrQuery() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 100, clock, new SecureRandom());

        DesktopHandoffCodeService.IssuedCode issuedForExchange = service.issue("user-1", "raw-access-token-1");
        DesktopHandoffCodeService.IssuedCode issuedForQuery = service.issue("user-1", "raw-access-token-2");
        clock.advanceMillis(30_000L);

        assertEquals(Optional.empty(), service.exchange(issuedForExchange.getCode()));
        assertEquals(1, service.activeEntryCount());

        assertEquals(DesktopHandoffCodeService.HandoffStatus.EXPIRED,
                service.queryStatus(issuedForQuery.getCode(), "user-1"));
        assertEquals(0, service.activeEntryCount());
    }

    @Test
    void hidesStatusFromOtherUsersAndRejectsInvalidCodeFormatsWithoutTouchingValidEntries() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 100, clock, new SecureRandom());
        DesktopHandoffCodeService.IssuedCode valid = service.issue("user-a", "raw-access-token");

        // Other user querying PENDING code sees EXPIRED without disturbing user-a's entry.
        assertEquals(DesktopHandoffCodeService.HandoffStatus.EXPIRED,
                service.queryStatus(valid.getCode(), "user-b"));
        assertEquals(DesktopHandoffCodeService.HandoffStatus.EXPIRED,
                service.queryStatus(valid.getCode(), null));
        assertEquals(DesktopHandoffCodeService.HandoffStatus.EXPIRED,
                service.queryStatus(valid.getCode(), "  "));
        assertEquals(DesktopHandoffCodeService.HandoffStatus.PENDING,
                service.queryStatus(valid.getCode(), "user-a"));

        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i < 129; i++) {
            tooLong.append('a');
        }
        String[] malformed = new String[]{
                null, "", "short", "1234567890123456789012345678901",
                " " + valid.getCode(), valid.getCode() + " ",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa=",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa/",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa+",
                tooLong.toString()
        };
        for (String candidate : malformed) {
            assertFalse(DesktopHandoffCodeService.isValidCodeFormat(candidate));
            assertEquals(Optional.empty(), service.exchange(candidate));
            assertEquals(DesktopHandoffCodeService.HandoffStatus.EXPIRED,
                    service.queryStatus(candidate, "user-a"));
        }
        assertEquals(DesktopHandoffCodeService.HandoffStatus.EXPIRED,
                service.queryStatus("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "user-a"));

        // Valid entry is still consumable by exchange, and COMPLETED status stays hidden from other users.
        assertEquals(Optional.of("raw-access-token"), service.exchange(valid.getCode()));
        assertEquals(DesktopHandoffCodeService.HandoffStatus.EXPIRED,
                service.queryStatus(valid.getCode(), "user-b"));
        assertEquals(DesktopHandoffCodeService.HandoffStatus.COMPLETED,
                service.queryStatus(valid.getCode(), "user-a"));
    }

    @Test
    void purgesExpiredPendingAndCompletedEntriesBeforeRejectingOnCapacityLimit() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 3, clock, new SecureRandom());

        DesktopHandoffCodeService.IssuedCode c1 = service.issue("user-1", "tok-1");
        DesktopHandoffCodeService.IssuedCode c2 = service.issue("user-1", "tok-2");
        service.issue("user-1", "tok-3");
        assertEquals(3, service.activeEntryCount());

        // Consume c1 at t=10s -> c1 transitions to COMPLETED (retained until t=70s).
        clock.advanceMillis(10_000L);
        assertEquals(Optional.of("tok-1"), service.exchange(c1.getCode()));
        assertEquals(3, service.activeEntryCount());

        // Still 3 active entries (1 completed + 2 pending) -> capacity exceeded.
        assertThrows(DesktopHandoffCodeService.CapacityExceededException.class,
                () -> service.issue("user-1", "tok-4"));
        assertEquals(3, service.activeEntryCount());

        // At t=30s, c2 and c3 (PENDING) expire while c1 (COMPLETED) is still within 60s retention.
        clock.advanceMillis(20_000L);
        DesktopHandoffCodeService.IssuedCode c4 = service.issue("user-1", "tok-4");
        assertEquals(2, service.activeEntryCount());
        assertEquals(DesktopHandoffCodeService.HandoffStatus.COMPLETED,
                service.queryStatus(c1.getCode(), "user-1"));
        assertEquals(Optional.empty(), service.exchange(c2.getCode()));

        // At t=70s, c1 (COMPLETED past 60s retention) and c4 (PENDING past 30s TTL) are both purged.
        clock.advanceMillis(40_000L);
        DesktopHandoffCodeService.IssuedCode c5 = service.issue("user-1", "tok-5");
        assertEquals(1, service.activeEntryCount());
        assertEquals(DesktopHandoffCodeService.HandoffStatus.EXPIRED,
                service.queryStatus(c1.getCode(), "user-1"));
        assertEquals(Optional.of("tok-5"), service.exchange(c5.getCode()));
    }

    @Test
    void allowsOnlyOneWinnerUnderConcurrentExchanges() throws Exception {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 100, clock, new SecureRandom());
        DesktopHandoffCodeService.IssuedCode issued = service.issue("user-1", "concurrent-access-token");

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Optional<String>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit((Callable<Optional<String>>) () -> {
                    ready.countDown();
                    assertTrue(go.await(5, TimeUnit.SECONDS));
                    return service.exchange(issued.getCode());
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();

            int wins = 0;
            for (Future<Optional<String>> future : futures) {
                Optional<String> token = future.get(5, TimeUnit.SECONDS);
                if (token.isPresent()) {
                    assertEquals("concurrent-access-token", token.get());
                    wins++;
                }
            }
            assertEquals(1, wins);
            assertFalse(service.hasStoredAccessToken(issued.getCode()));
            assertEquals(DesktopHandoffCodeService.HandoffStatus.COMPLETED,
                    service.queryStatus(issued.getCode(), "user-1"));
        } finally {
            pool.shutdownNow();
        }
    }
}
