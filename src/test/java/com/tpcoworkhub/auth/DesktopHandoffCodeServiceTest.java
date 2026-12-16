package com.tpcoworkhub.auth;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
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
    void validatesConfiguredTtlBounds() {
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
        assertEquals(5L, minTtl.issue("token-min").getExpiresIn());

        DesktopHandoffCodeService maxTtl = new DesktopHandoffCodeService(120_000L, 100, clock, new SecureRandom());
        assertEquals(120_000L, maxTtl.getTtlMs());
        assertEquals(120L, maxTtl.issue("token-max").getExpiresIn());
    }

    @Test
    void issues43CharBase64UrlCodeAndConsumesAtomicallyOnce() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 100, clock, new SecureRandom());
        String rawToken = "header-part.signature-part-unchanged";

        DesktopHandoffCodeService.IssuedCode issued = service.issue(rawToken);
        assertEquals(43, issued.getCode().length());
        assertTrue(DesktopHandoffCodeService.isValidCodeFormat(issued.getCode()));
        assertEquals(30L, issued.getExpiresIn());
        assertFalse(issued.toString().contains(issued.getCode()));
        assertEquals(1, service.activeEntryCount());

        // Still valid right before expiry boundary.
        clock.advanceMillis(29_999L);
        assertEquals(rawToken, service.exchange(issued.getCode()));
        assertEquals(0, service.activeEntryCount());

        // Second exchange fails immediately.
        assertNull(service.exchange(issued.getCode()));
    }

    @Test
    void rejectsExpiredCodesAtExactTtlBoundaryAndPurgesOnAccess() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 100, clock, new SecureRandom());

        DesktopHandoffCodeService.IssuedCode issued = service.issue("raw-access-token");
        clock.advanceMillis(30_000L);

        assertNull(service.exchange(issued.getCode()));
        assertEquals(0, service.activeEntryCount());
    }

    @Test
    void rejectsInvalidCodeFormatsWithoutTouchingValidEntries() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 100, clock, new SecureRandom());
        DesktopHandoffCodeService.IssuedCode valid = service.issue("raw-access-token");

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
            assertNull(service.exchange(candidate));
        }
        assertEquals("raw-access-token", service.exchange(valid.getCode()));
    }

    @Test
    void purgesExpiredEntriesBeforeRejectingOnCapacityLimit() {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 3, clock, new SecureRandom());

        DesktopHandoffCodeService.IssuedCode c1 = service.issue("tok-1");
        service.issue("tok-2");
        service.issue("tok-3");
        assertEquals(3, service.activeEntryCount());

        // All 3 active -> capacity exceeded.
        assertThrows(DesktopHandoffCodeService.CapacityExceededException.class, () -> service.issue("tok-4"));
        assertEquals(3, service.activeEntryCount());

        // Advance past expiry -> next issue lazily purges expired entries and succeeds.
        clock.advanceMillis(30_000L);
        DesktopHandoffCodeService.IssuedCode c4 = service.issue("tok-4");
        assertEquals(1, service.activeEntryCount());
        assertNull(service.exchange(c1.getCode()));
        assertEquals("tok-4", service.exchange(c4.getCode()));
    }

    @Test
    void allowsOnlyOneWinnerUnderConcurrentExchanges() throws Exception {
        MutableClock clock = new MutableClock(1_700_000_000_000L);
        DesktopHandoffCodeService service = new DesktopHandoffCodeService(30_000L, 100, clock, new SecureRandom());
        DesktopHandoffCodeService.IssuedCode issued = service.issue("concurrent-access-token");

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit((Callable<String>) () -> {
                    ready.countDown();
                    assertTrue(go.await(5, TimeUnit.SECONDS));
                    return service.exchange(issued.getCode());
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();

            int wins = 0;
            for (Future<String> future : futures) {
                String token = future.get(5, TimeUnit.SECONDS);
                if (token != null) {
                    assertEquals("concurrent-access-token", token);
                    wins++;
                }
            }
            assertEquals(1, wins);
        } finally {
            pool.shutdownNow();
        }
    }
}
