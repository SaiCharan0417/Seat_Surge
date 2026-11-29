package com.seatsurge.metrics;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lock-free ring buffer of recent request latencies. Recording is a couple of array writes, so it
 * costs nothing on the request path. snapshot() sorts a copy, which only the 1-second metrics
 * publisher does.
 */
public final class LatencyRecorder {
    public record Stats(int count, double p50Ms, double p95Ms) {}

    private static final int SIZE = 1 << 15; // 32,768 samples, ~65 s at 500 rps
    private final int[] micros = new int[SIZE];
    private final long[] at = new long[SIZE];
    private final AtomicLong next = new AtomicLong();

    public void record(long nanos, long nowMillis) {
        int i = (int) (next.getAndIncrement() & (SIZE - 1));
        long us = nanos / 1000;
        micros[i] = us > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) us;
        at[i] = nowMillis;
    }

    public void record(long nanos) {
        record(nanos, System.currentTimeMillis());
    }

    /** Percentiles over samples recorded in the last windowMs. */
    public Stats snapshot(long windowMs, long nowMillis) {
        long from = nowMillis - windowMs;
        int n = (int) Math.min(next.get(), SIZE);
        int[] copy = new int[n];
        int c = 0;
        for (int i = 0; i < n; i++) {
            if (at[i] >= from) copy[c++] = micros[i];
        }
        if (c == 0) return new Stats(0, 0, 0);
        Arrays.sort(copy, 0, c);
        return new Stats(c, copy[(int) ((c - 1) * 0.50)] / 1000.0, copy[(int) ((c - 1) * 0.95)] / 1000.0);
    }

    public Stats snapshot(long windowMs) {
        return snapshot(windowMs, System.currentTimeMillis());
    }
}
