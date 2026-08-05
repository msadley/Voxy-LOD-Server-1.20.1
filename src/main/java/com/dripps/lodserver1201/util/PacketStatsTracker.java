package com.dripps.lodserver1201.util;

import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

// tracks a running total (never reset, cheap) plus a 30-minute rolling window of event
// (timestamp, count) entries (bounded, pruned on every write) so /status commands can report
// last 1/5/15/30 minute sums without keeping unbounded history. each event carries a count
// (e.g. LOD sections in a batch) rather than always being worth exactly 1.
public class PacketStatsTracker {
    private static final long WINDOW_MILLIS = 30L * 60L * 1000L;

    private record Event(long timestamp, long count) {}

    private final AtomicLong total = new AtomicLong();
    private final ConcurrentLinkedDeque<Event> events = new ConcurrentLinkedDeque<>();

    public void recordEvent(long count) {
        long now = System.currentTimeMillis();
        total.addAndGet(count);
        events.addLast(new Event(now, count));
        pruneOlderThan(now - WINDOW_MILLIS);
    }

    private void pruneOlderThan(long cutoff) {
        Event head;
        while ((head = events.peekFirst()) != null && head.timestamp() < cutoff) {
            events.pollFirst();
        }
    }

    public record Snapshot(long total, long last1m, long last5m, long last15m, long last30m) {}

    public Snapshot snapshot() {
        long now = System.currentTimeMillis();
        pruneOlderThan(now - WINDOW_MILLIS);

        long cutoff1 = now - 60_000L;
        long cutoff5 = now - 5L * 60_000L;
        long cutoff15 = now - 15L * 60_000L;
        long cutoff30 = now - 30L * 60_000L;

        long c1 = 0, c5 = 0, c15 = 0, c30 = 0;
        for (Event event : events) {
            if (event.timestamp() >= cutoff30) c30 += event.count();
            if (event.timestamp() >= cutoff15) c15 += event.count();
            if (event.timestamp() >= cutoff5) c5 += event.count();
            if (event.timestamp() >= cutoff1) c1 += event.count();
        }

        return new Snapshot(total.get(), c1, c5, c15, c30);
    }
}
