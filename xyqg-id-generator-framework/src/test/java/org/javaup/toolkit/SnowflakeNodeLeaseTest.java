package org.javaup.toolkit;

import org.javaup.config.IdGeneratorProperties;
import org.javaup.id.OrderIdTime;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class SnowflakeNodeLeaseTest {
    private static final long NOW = Instant.parse("2026-11-25T00:00:00Z").toEpochMilli();
    private final AtomicLong wall = new AtomicLong(NOW);
    private final AtomicLong nanos = new AtomicLong();
    private final IdGeneratorProperties properties = new IdGeneratorProperties();
    private final FakeStore store = new FakeStore();

    final class FakeStore implements NodeLeaseStore {
        String owner;
        long fence;
        int acquisitions;
        int renewals;
        boolean failRenew;
        Runnable onAcquire = () -> { };
        Runnable onRenew = () -> { };
        @Override public synchronized Grant acquire(String token, long ttl) {
            acquisitions++;
            if (owner != null) return null;
            owner = token;
            long first = fence + 1;
            fence = Math.max(wall.get() + ttl, first);
            onAcquire.run();
            return new Grant(first, fence);
        }
        @Override public synchronized long renew(String token, long ttl) {
            renewals++;
            onRenew.run();
            if (failRenew) throw new IllegalStateException("Redis offline");
            if (!Objects.equals(owner, token)) return 0;
            return fence = Math.max(fence, wall.get() + ttl);
        }
        @Override public synchronized void release(String token, long floor) {
            if (!Objects.equals(owner, token)) return;
            fence = floor;
            owner = null;
        }
    }
    SnowflakeNodeLease lease() { return new SnowflakeNodeLease(store, properties, nanos::get, false); }
    SnowflakeIdGenerator generator(SnowflakeNodeLease lease) { return new SnowflakeIdGenerator(lease, wall::get); }
    void elapsed(long millis) { nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis)); }

    @Test void occupiedNodeIsRejectedEvenAfterSixtyFourStartAttempts() {
        try (var lease = lease()) {
            for (int i = 0; i < 64; i++) assertThrows(IllegalStateException.class, this::lease);
            long id = generator(lease).nextId();
            assertEquals(1, (id >>> 12) & 31);
            assertEquals(0, (id >>> 17) & 31);
            assertEquals(NOW, OrderIdTime.issuedAtMillis(id));
        }
    }
    @Test void concurrentLocalIdsAreUniqueAndDoNotReadRedisPerId() throws Exception {
        try (var lease = lease()) {
            var ids = ConcurrentHashMap.<Long>newKeySet();
            var generator = new SnowflakeIdGenerator(lease, wall::getAndIncrement);
            var pool = Executors.newFixedThreadPool(8);
            try {
                var tasks = new java.util.ArrayList<Future<?>>();
                for (int t = 0; t < 8; t++) tasks.add(pool.submit(() -> {
                    for (int i = 0; i < 1000; i++) assertTrue(ids.add(generator.nextId()));
                }));
                for (var task : tasks) task.get(5, TimeUnit.SECONDS);
            } finally { pool.shutdownNow(); }
            assertEquals(8000, ids.size());assertEquals(1, store.acquisitions);assertEquals(0, store.renewals);
        }
    }
    @Test void monotonicDeadlineStopsIssuingEvenWithoutRenewalThread() {
        try (var lease = lease()) {
            var generator = generator(lease);generator.nextId();elapsed(25000);
            assertThrows(IdGenerationUnavailableException.class, generator::nextId);
            lease.renew();assertThrows(IdGenerationUnavailableException.class, generator::nextId);
        }
    }
    @Test void aSecondGeneratorCannotReturnAnAlreadyIssuedIdOnTheSameLease() {
        try(var lease=lease()) {
            Set<Long> returned=new HashSet<>();int rejected=0;
            // Each fresh generator starts at sequence 1 or 2 in this fixed millisecond.
            for(int i=0;i<20;i++) {
                try { assertTrue(returned.add(generator(lease).nextId())); }
                catch(IdGenerationUnavailableException expected) { rejected++; }
            }
            assertTrue(returned.size()>=1 && returned.size()<=2);assertTrue(rejected>=18);
        }
    }
    @Test void successfulRenewalExtendsDeadline() {
        try (var lease = lease()) {
            elapsed(20000);wall.addAndGet(20000);lease.renew();elapsed(10000);wall.addAndGet(10000);
            assertEquals(NOW + 30000, OrderIdTime.issuedAtMillis(generator(lease).nextId()));
            assertEquals(1, store.renewals);
        }
    }
    @Test void failedRenewalPermanentlyStopsThisOwner() {
        try (var lease = lease()) {
            store.failRenew = true;lease.renew();store.failRenew = false;lease.renew();
            assertEquals(1, store.renewals);
            assertThrows(IdGenerationUnavailableException.class, () -> generator(lease).nextId());
        }
    }
    @Test void tokenLossAndLateRenewalCannotReviveAnExpiredOwner() {
        try (var lease = lease()) {
            store.owner = "another-owner";lease.renew();
            assertThrows(IdGenerationUnavailableException.class, () -> generator(lease).nextId());
        }
        store.owner = null;
        try (var lease = lease()) {
            store.onRenew = () -> elapsed(26000);
            lease.renew();assertThrows(IdGenerationUnavailableException.class, () -> generator(lease).nextId());
        }
    }
    @Test void slowAcquireFailsAndReleasesItsToken() {
        store.onAcquire = () -> elapsed(26000);
        assertThrows(IllegalStateException.class, this::lease);assertNull(store.owner);
    }
    @Test void pauseDuringConstructionIsCheckedBeforeReturningAnId() {
        try (var lease = lease()) {
            assertThrows(IdGenerationUnavailableException.class, () -> lease.generate(() -> {
                elapsed(26000);return OrderIdTime.lowerBound(Instant.ofEpochMilli(NOW)) + 4097;
            }));
        }
    }
    @Test void cleanHandoverRequiresTheNextTimestampAndCloseIsIdempotent() {
        var first = lease();long id = generator(first).nextId();first.close();first.close();
        try (var second = lease()) {
            var generator = generator(second);
            assertThrows(IdGenerationUnavailableException.class, generator::nextId);
            wall.incrementAndGet();assertTrue(generator.nextId() > id);
        }
        assertThrows(IdGenerationUnavailableException.class, () -> generator(first).nextId());
    }
    @Test void crashHandoverKeepsPreviousTimestampFenceAndStaleOwnerCannotReleaseNewOwner() {
        var first = lease();generator(first).nextId();long previousUpper = store.fence;store.owner = null;
        try (var second = lease()) {
            String currentOwner = store.owner;
            first.close();assertEquals(currentOwner, store.owner);
            var generator = generator(second);
            assertThrows(IdGenerationUnavailableException.class, generator::nextId);
            wall.set(previousUpper + 1);assertEquals(previousUpper + 1, OrderIdTime.issuedAtMillis(generator.nextId()));
        }
    }
    @Test void frozenClockSequenceOverflowIsBoundedByLeaseDeadline() {
        try (var lease = lease()) {
            var reads = new AtomicLong();
            var generator = new SnowflakeIdGenerator(lease, () -> {
                long count = reads.incrementAndGet();
                if (count > 4102) fail("Sequence wait continued after the simulated lease deadline");
                if (count == 4101) elapsed(25000);
                return wall.get();
            });
            Set<Long> ids = new HashSet<>();
            // The lease deadline is asserted using fake time and a read bound.
            // The real-time limit only guards a broken infinite loop on a busy test host.
            var failure = assertTimeoutPreemptively(Duration.ofSeconds(10), () ->
                assertThrows(IdGenerationUnavailableException.class, () -> {
                    for (int i = 0; i < 5000; i++) assertTrue(ids.add(generator.nextId()));
                }));
            assertTrue(failure.getMessage().contains("租约已失效"));
            assertTrue(reads.get() > 4100 && reads.get() <= 4102);
            assertTrue(ids.size() >= 4094 && ids.size() <= 4095);
        }
    }
    @Test void clockRollbackStopsGenerationWithoutChangingIdLayout() {
        try (var lease = lease()) {
            var generator = generator(lease);long id = generator.nextId();wall.addAndGet(-10);
            assertThrows(IdGenerationUnavailableException.class, generator::nextId);
            wall.set(NOW + 1);assertTrue(generator.nextId() > id);
        }
    }
    @Test void illegalNodeAndTimingConfigurationsFailBeforeRedis() {
        properties.setWorkerId(32);assertThrows(IllegalArgumentException.class, this::lease);
        properties.setWorkerId(1);properties.setSafetyMillis(28000);assertThrows(IllegalArgumentException.class, this::lease);
        assertEquals(0, store.acquisitions);
    }
    @Test void extremeTimingValuesCannotOverflowConfigurationValidation() {
        properties.setSafetyMillis(Long.MAX_VALUE);assertThrows(IllegalArgumentException.class,this::lease);
        properties.setSafetyMillis(5000);properties.setRenewMillis(Long.MAX_VALUE);assertThrows(IllegalArgumentException.class,this::lease);
        properties.setRenewMillis(Long.MIN_VALUE);assertThrows(IllegalArgumentException.class,this::lease);
        assertEquals(0,store.acquisitions);
    }
}
