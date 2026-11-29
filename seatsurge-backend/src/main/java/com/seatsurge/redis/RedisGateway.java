package com.seatsurge.redis;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.seatsurge.web.ApiException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

/**
 * The only place that talks to Redis scripts. Any Redis failure becomes a 503 REDIS_DOWN:
 * we fail CLOSED (no sales without the lock service) rather than guess.
 */
@Component
public class RedisGateway {
    private static final Logger log = LoggerFactory.getLogger(RedisGateway.class);
    private static final String[] SCRIPTS = {"seed", "hold", "release", "pin", "sell", "sweep", "snapshot",
            "queue_join", "queue_status", "queue_admit", "queue_leave", "guard"};

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final Map<String, DefaultRedisScript<String>> scripts = new HashMap<>();
    private volatile boolean up = true;
    private volatile long lastFailureMs = 0;

    public RedisGateway(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
        for (String name : SCRIPTS) {
            try {
                String text = StreamUtils.copyToString(new ClassPathResource("lua/" + name + ".lua").getInputStream(),
                        StandardCharsets.UTF_8);
                DefaultRedisScript<String> s = new DefaultRedisScript<>(text, String.class);
                scripts.put(name, s);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot load lua/" + name + ".lua", e);
            }
        }
    }

    public StringRedisTemplate template() { return redis; }
    public ObjectMapper mapper() { return json; }
    public boolean isUp() { return up; }
    public long lastFailureMs() { return lastFailureMs; }

    /** Raw string result of a script. All arguments are sent as strings. */
    public String runRaw(String name, Object... args) {
        DefaultRedisScript<String> s = scripts.get(name);
        String[] a = new String[args.length];
        for (int i = 0; i < args.length; i++) a[i] = String.valueOf(args[i]);
        try {
            String r = redis.execute(s, List.of(), (Object[]) a);
            up = true;
            return r;
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            markDown(e);
            throw ApiException.redisDown();
        }
    }

    /** Script that answers with JSON. */
    public JsonNode run(String name, Object... args) {
        String r = runRaw(name, args);
        try {
            return json.readTree(r);
        } catch (IOException e) {
            throw new IllegalStateException("Script " + name + " returned non-JSON: " + r, e);
        }
    }

    /** Any other Redis call: wraps failures the same way. */
    public <T> T call(java.util.function.Supplier<T> op) {
        try {
            T r = op.get();
            up = true;
            return r;
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            markDown(e);
            throw ApiException.redisDown();
        }
    }

    public boolean ping() {
        try {
            String r = redis.execute((org.springframework.data.redis.core.RedisCallback<String>) c -> c.ping());
            up = "PONG".equalsIgnoreCase(r);
        } catch (RuntimeException e) {
            markDown(e);
        }
        return up;
    }

    private void markDown(RuntimeException e) {
        if (up) log.warn("Redis unavailable: {}", e.toString());
        up = false;
        lastFailureMs = System.currentTimeMillis();
    }
}
