package com.dripps.lodserver1201.util;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

// accumulates a count and yields it (resetting) only once per interval, so a very frequent
// event (e.g. one log line per network packet) can be throttled down to a periodic "N
// happened in the last X seconds" summary instead of spamming one line per event. the interval
// is passed in per-call rather than fixed at construction, so it can be read live from config
// (and change immediately on /lodserver(-c) reloadconfig) without any extra sync plumbing.
public final class RateLimitedCounter {
    private final AtomicLong count = new AtomicLong();
    private volatile long windowStartNanos = System.nanoTime();

    // adds delta to the running total; if intervalMillis have elapsed since the last flush,
    // returns the accumulated total (and resets the window), otherwise returns -1 to mean
    // "nothing to log yet"
    public long addAndMaybeFlush(long delta, long intervalMillis) {
        long now = System.nanoTime();
        count.addAndGet(delta);
        long intervalNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(1L, intervalMillis));
        if (now - windowStartNanos >= intervalNanos) {
            windowStartNanos = now;
            return count.getAndSet(0);
        }
        return -1L;
    }
}
