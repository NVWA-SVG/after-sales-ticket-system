package com.xhs.aftersales.infra.lock;

public interface DistributedLockPort {
    boolean tryLock(String key, long waitMs, long leaseMs);
    void unlock(String key);
}
