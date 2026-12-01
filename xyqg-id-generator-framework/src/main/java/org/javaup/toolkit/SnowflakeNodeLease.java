package org.javaup.toolkit;

import org.javaup.config.IdGeneratorProperties;
import org.javaup.id.OrderIdTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** A fixed node has one owner. Redis is contacted on acquisition/renewal, never for each ID. */
public final class SnowflakeNodeLease implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(SnowflakeNodeLease.class);
    private final NodeLeaseStore store;
    private final int workerId;
    private final int dataCenterId;
    private final long leaseMillis;
    private final long safetyMillis;
    private final LongSupplier nanoClock;
    private final String owner = UUID.randomUUID().toString();
    private final long notBeforeMillis;
    private final ScheduledExecutorService scheduler;
    private volatile long deadlineNanos;
    private volatile long notAfterMillis;
    private volatile boolean lost;
    private boolean closed;
    private long lastIssuedMillis;
    private long lastIssuedId;

    public SnowflakeNodeLease(NodeLeaseStore store, IdGeneratorProperties properties) {
        this(store, properties, System::nanoTime, true);
    }

    SnowflakeNodeLease(NodeLeaseStore store, IdGeneratorProperties properties, LongSupplier nanoClock, boolean autoRenew) {
        properties.validate();
        this.store = store;
        workerId = properties.getWorkerId();
        dataCenterId = properties.getDataCenterId();
        leaseMillis = properties.getLeaseMillis();
        safetyMillis = properties.getSafetyMillis();
        this.nanoClock = nanoClock;
        long started = nanoClock.getAsLong();
        NodeLeaseStore.Grant grant = store.acquire(owner, leaseMillis);
        if (grant == null) {
            throw new IllegalStateException("Snowflake 节点已被占用: data-center-id=" + dataCenterId() + ", worker-id=" + workerId());
        }
        notBeforeMillis = grant.notBeforeMillis();
        notAfterMillis = grant.notAfterMillis();
        lastIssuedMillis = notBeforeMillis - 1;
        deadlineNanos = deadline(started);
        if (notBeforeMillis <= 0 || notAfterMillis < notBeforeMillis || expired()) {
            store.release(owner, lastIssuedMillis);
            throw new IllegalStateException("Snowflake 节点租约未能在安全时间内建立");
        }
        scheduler = autoRenew ? Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "snowflake-node-renew");
            thread.setDaemon(true);
            return thread;
        }) : null;
        if (scheduler != null) {
            scheduler.scheduleWithFixedDelay(this::renew, properties.getRenewMillis(), properties.getRenewMillis(), TimeUnit.MILLISECONDS);
        }
        log.info("SNOWFLAKE_NODE_READY dataCenterId={} workerId={}", dataCenterId(), workerId());
    }

    public int workerId() { return workerId; }
    public int dataCenterId() { return dataCenterId; }

    synchronized long generate(LongSupplier action) {
        assertActive();
        long id = action.getAsLong();
        assertActive(); // Includes a long JVM pause while constructing the ID.
        long timestamp = OrderIdTime.issuedAtMillis(id);
        if (id <= lastIssuedId || timestamp < notBeforeMillis || timestamp > notAfterMillis) {
            throw new IdGenerationUnavailableException("发号时间超出节点安全窗口，请等待时钟恢复后重试");
        }
        lastIssuedMillis = Math.max(lastIssuedMillis, timestamp);
        lastIssuedId = id;
        return id;
    }

    synchronized void assertActive() {
        if (closed || lost || expired()) {
            lost = true;
            throw new IdGenerationUnavailableException("发号节点租约已失效，请重启实例重新申请节点");
        }
    }

    private boolean expired() { return nanoClock.getAsLong() - deadlineNanos >= 0; }
    private long deadline(long start) {
        return start + TimeUnit.MILLISECONDS.toNanos(leaseMillis - safetyMillis);
    }

    void renew() {
        // Network I/O stays outside the generation monitor: requests do not wait on Redis renewal.
        synchronized (this) {
            if (closed || lost) return;
            if (expired()) { lost = true; return; }
        }
        long started = nanoClock.getAsLong();
        try {
            long until = store.renew(owner, leaseMillis);
            synchronized (this) {
                if (closed || lost) return;
                long nextDeadline = deadline(started);
                // A missed original deadline cannot be revived by a delayed response.
                if (until <= 0 || expired() || nanoClock.getAsLong() - nextDeadline >= 0) {
                    lost = true;
                    log.error("SNOWFLAKE_NODE_LEASE_LOST dataCenterId={} workerId={}", dataCenterId(), workerId());
                    return;
                }
                notAfterMillis = until;
                deadlineNanos = nextDeadline;
            }
        } catch (Exception e) {
            synchronized (this) { lost = true; }
            log.error("SNOWFLAKE_NODE_RENEW_FAILED; issuing stopped dataCenterId={} workerId={}", dataCenterId(), workerId(), e);
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (scheduler != null) scheduler.shutdownNow();
        try { store.release(owner, lastIssuedMillis); }
        catch (Exception e) { log.warn("SNOWFLAKE_NODE_RELEASE_FAILED; lease will expire", e); }
    }
}
