package com.seatsurge.metrics;

import com.seatsurge.config.AppProps;
import com.seatsurge.payment.CircuitBreaker;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.seats.SeatCache;
import com.seatsurge.seats.SseHub;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLongArray;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Per-instance counters, published to Redis once a second so any instance can serve the dashboard. */
@Component
public class MetricsService {
    private static final int SLOTS = 16;
    private final AtomicLongArray counts = new AtomicLongArray(SLOTS);
    private final AtomicLongArray stamps = new AtomicLongArray(SLOTS);

    private final LatencyRecorder seatMapLatency;
    private final LatencyRecorder apiLatency;
    private final RedisGateway redis;
    private final AppProps props;
    private final SeatCache seatCache;
    private final SseHub sse;
    private final CircuitBreaker breaker;

    public MetricsService(@Qualifier("seatMapLatency") LatencyRecorder seatMapLatency,
                          @Qualifier("apiLatency") LatencyRecorder apiLatency,
                          RedisGateway redis, AppProps props, SeatCache seatCache, SseHub sse,
                          CircuitBreaker breaker) {
        this.seatMapLatency = seatMapLatency;
        this.apiLatency = apiLatency;
        this.redis = redis;
        this.props = props;
        this.seatCache = seatCache;
        this.sse = sse;
        this.breaker = breaker;
    }

    public void countRequest() {
        long sec = System.currentTimeMillis() / 1000;
        int i = (int) (sec % SLOTS);
        long old = stamps.get(i);
        if (old != sec && stamps.compareAndSet(i, old, sec)) counts.set(i, 0);
        counts.incrementAndGet(i);
    }

    public void recordSeatMap(long nanos) { seatMapLatency.record(nanos); }
    public void recordApi(long nanos) { apiLatency.record(nanos); }

    /** Average requests per second over the last 5 complete seconds. */
    public double rps() {
        long sec = System.currentTimeMillis() / 1000;
        long total = 0;
        for (int back = 1; back <= 5; back++) {
            long s = sec - back;
            int i = (int) (s % SLOTS);
            if (stamps.get(i) == s) total += counts.get(i);
        }
        return total / 5.0;
    }

    public LatencyRecorder.Stats seatMapStats() { return seatMapLatency.snapshot(10_000); }
    public LatencyRecorder.Stats apiStats() { return apiLatency.snapshot(10_000); }

    @Scheduled(fixedDelay = 1000)
    public void heartbeat() {
        try {
            long now = System.currentTimeMillis();
            LatencyRecorder.Stats sm = seatMapStats();
            LatencyRecorder.Stats api = apiStats();
            Map<String, String> h = new HashMap<>();
            h.put("rps", String.format("%.1f", rps()));
            h.put("seatP50", String.format("%.1f", sm.p50Ms()));
            h.put("seatP95", String.format("%.1f", sm.p95Ms()));
            h.put("apiP95", String.format("%.1f", api.p95Ms()));
            h.put("cacheHits", String.valueOf(seatCache.hits()));
            h.put("cacheMisses", String.valueOf(seatCache.misses()));
            h.put("sse", String.valueOf(sse.clients()));
            h.put("payment", breaker.state().name());
            h.put("ts", String.valueOf(now));
            String key = "inst:" + props.instanceId;
            redis.template().opsForHash().putAll(key, h);
            redis.template().expire(key, java.time.Duration.ofMinutes(5));
            redis.template().opsForZSet().add("instances", props.instanceId, now);
        } catch (RuntimeException ignored) {
            // Redis down: the dashboard falls back to local numbers
        }
    }
}
