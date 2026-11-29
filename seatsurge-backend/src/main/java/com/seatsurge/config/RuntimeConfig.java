package com.seatsurge.config;

import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Settings that can be changed live from /api/admin/config without a restart. They are kept in
 * one Redis hash so every instance sees the same values (re-read at most once a second).
 * If Redis is unreachable the last known values (or the defaults from application.yml) stay in force.
 */
@Component
public class RuntimeConfig {
    private static final String KEY = "cfg";
    private final StringRedisTemplate redis;
    private final AppProps props;
    private volatile Map<Object, Object> cache = Map.of();
    private volatile long loadedAt = 0;

    public RuntimeConfig(StringRedisTemplate redis, AppProps props) {
        this.redis = redis;
        this.props = props;
    }

    private String get(String field, String def) {
        long now = System.currentTimeMillis();
        if (now - loadedAt > 1000) {
            loadedAt = now;
            try {
                cache = redis.opsForHash().entries(KEY);
            } catch (RuntimeException ignored) {
                // keep last known values
            }
        }
        Object v = cache.get(field);
        return v == null ? def : v.toString();
    }

    public void set(String field, String value) {
        redis.opsForHash().put(KEY, field, value);
        cache = Map.of();
        loadedAt = 0;
    }

    /** enforce | monitor | off */
    public String botMode() { return get("botMode", props.botMode); }
    /** model | rules */
    public String botEngine() { return get("botEngine", "model"); }
    public boolean queueRequired() { return Boolean.parseBoolean(get("queueRequired", String.valueOf(props.queueRequired))); }
    public int admitPerTick() { return Integer.parseInt(get("admitPerTick", String.valueOf(props.queuePerTick))); }
    public int admitMaxActive() { return Integer.parseInt(get("admitMaxActive", String.valueOf(props.queueMaxActive))); }
    public double paymentFailureRate() { return Double.parseDouble(get("paymentFailureRate", String.valueOf(props.paymentFailureRate))); }
    public long paymentLatencyMs() { return Long.parseLong(get("paymentLatencyMs", String.valueOf(props.paymentLatencyMs))); }
    /** true = the payment provider is down (every call fails), used to demo the circuit breaker. */
    public boolean paymentDown() { return Boolean.parseBoolean(get("paymentDown", "false")); }

    public Map<String, Object> snapshot() {
        return Map.of("botMode", botMode(), "botEngine", botEngine(), "queueRequired", queueRequired(),
                "admitPerTick", admitPerTick(), "admitMaxActive", admitMaxActive(),
                "paymentFailureRate", paymentFailureRate(), "paymentLatencyMs", paymentLatencyMs(),
                "paymentDown", paymentDown());
    }
}
