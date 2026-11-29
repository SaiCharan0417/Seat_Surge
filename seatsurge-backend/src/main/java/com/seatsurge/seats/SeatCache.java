package com.seatsurge.seats;

import com.seatsurge.config.AppProps;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.web.ApiException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * Seat-map snapshot cache, one per instance. Many requests inside the same ~250 ms window share a single
 * Redis read (single-flight), which is what keeps GET /seats fast at 500 rps. Staleness is bounded by the
 * TTL, and live changes reach browsers through SSE anyway. If Redis is down the last snapshot is still
 * served (marked stale) so people can keep looking at the map while sales are paused.
 */
@Component
public class SeatCache {
    public record Snapshot(long version, String states, long fetchedAtMs, boolean stale) {}

    private final RedisGateway redis;
    private final AppProps props;
    private final AtomicReference<Snapshot> ref = new AtomicReference<>();
    private final Object refreshLock = new Object();
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();

    public SeatCache(RedisGateway redis, AppProps props) {
        this.redis = redis;
        this.props = props;
    }

    public long hits() { return hits.get(); }
    public long misses() { return misses.get(); }

    /** Drop the cached copy so the next read sees our own write immediately. */
    public void invalidate() {
        Snapshot s = ref.get();
        if (s != null) ref.compareAndSet(s, new Snapshot(s.version(), s.states(), 0, s.stale()));
    }

    public Snapshot get() {
        Snapshot s = ref.get();
        long now = System.currentTimeMillis();
        if (s != null && now - s.fetchedAtMs() < props.seatCacheTtlMs) {
            hits.incrementAndGet();
            return s;
        }
        synchronized (refreshLock) {
            s = ref.get();
            now = System.currentTimeMillis();
            if (s != null && now - s.fetchedAtMs() < props.seatCacheTtlMs) {
                hits.incrementAndGet(); // someone else refreshed while we waited
                return s;
            }
            misses.incrementAndGet();
            try {
                String raw = redis.runRaw("snapshot");
                if (raw == null || raw.isEmpty()) throw new ApiException(503, "NOT_READY", "Seat map is loading, try again in a moment.");
                int colon = raw.indexOf(':');
                Snapshot fresh = new Snapshot(Long.parseLong(raw.substring(0, colon)), raw.substring(colon + 1), now, false);
                ref.set(fresh);
                return fresh;
            } catch (ApiException e) {
                if (s != null && e.status() == 503) {
                    Snapshot stale = new Snapshot(s.version(), s.states(), now - props.seatCacheTtlMs + 1000, true);
                    ref.set(stale); // retry Redis in ~1 s, not on every request
                    return stale;
                }
                throw e;
            }
        }
    }
}
