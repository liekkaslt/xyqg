package org.javaup.toolkit;

public interface NodeLeaseStore {
    record Grant(long notBeforeMillis,long notAfterMillis) { }
    Grant acquire(String owner,long ttlMillis);
    long renew(String owner,long ttlMillis);
    void release(String owner,long timestampFloor);
}
