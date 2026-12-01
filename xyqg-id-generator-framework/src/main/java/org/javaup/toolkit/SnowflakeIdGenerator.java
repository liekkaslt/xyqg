package org.javaup.toolkit;

import org.javaup.id.OrderIdTime;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;

/** Existing epoch and 41/5/5/12 layout are preserved. Every production generator requires a node lease. */
public class SnowflakeIdGenerator {
    private final SnowflakeNodeLease lease;
    private final LongSupplier clock;
    private long sequence;
    private long lastTimestamp=-1;
    public SnowflakeIdGenerator(SnowflakeNodeLease lease) { this(lease,System::currentTimeMillis); }
    SnowflakeIdGenerator(SnowflakeNodeLease lease,LongSupplier clock) { this.lease=lease;this.clock=clock; }
    public synchronized long nextId() { return lease.generate(this::next); }
    private long next() {
        long timestamp=clock.getAsLong();
        if(timestamp<lastTimestamp) {
            long offset=lastTimestamp-timestamp;
            if(offset>5)throw new IdGenerationUnavailableException("系统时钟回拨，已暂停发号");
            try { Thread.sleep(offset*2); }
            catch(InterruptedException e) { Thread.currentThread().interrupt();throw new IdGenerationUnavailableException("发号已中断"); }
            timestamp=clock.getAsLong();
            if(timestamp<lastTimestamp)throw new IdGenerationUnavailableException("系统时钟回拨尚未恢复");
        }
        if(timestamp==lastTimestamp) {
            long nextSequence=(sequence+1)&4095;
            if(nextSequence==0) {
                do {
                    lease.assertActive();
                    timestamp=clock.getAsLong();
                    if(timestamp<lastTimestamp)throw new IdGenerationUnavailableException("序列等待期间系统时钟回拨");
                    if(Thread.currentThread().isInterrupted())throw new IdGenerationUnavailableException("发号已中断");
                    Thread.onSpinWait();
                }
                while(timestamp<=lastTimestamp);
            }
            sequence=nextSequence;
        } else sequence=ThreadLocalRandom.current().nextLong(1,3);
        if(timestamp<OrderIdTime.EPOCH_MILLIS || timestamp-OrderIdTime.EPOCH_MILLIS>(Long.MAX_VALUE>>>OrderIdTime.TIME_SHIFT))
            throw new IdGenerationUnavailableException("系统时间超过 Snowflake 可表达范围");
        lastTimestamp=timestamp;
        return ((timestamp-OrderIdTime.EPOCH_MILLIS)<<OrderIdTime.TIME_SHIFT)
                | ((long)lease.dataCenterId()<<17) | ((long)lease.workerId()<<12) | sequence;
    }
}
