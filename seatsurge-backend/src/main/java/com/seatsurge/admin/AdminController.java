package com.seatsurge.admin;

import com.seatsurge.bot.BotScreeningService;
import com.seatsurge.config.AppProps;
import com.seatsurge.config.RuntimeConfig;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.seats.SeatCache;
import com.seatsurge.seats.SeatSeeder;
import com.seatsurge.web.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demo / operator controls. Protected by the X-Admin-Key header (default "admin", set ADMIN_KEY to change).
 * Everything here is stored in Redis, so one call affects both instances.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private static final Set<String> FIELDS = Set.of("botMode", "botEngine", "queueRequired", "admitPerTick",
            "admitMaxActive", "paymentFailureRate", "paymentLatencyMs", "paymentDown");

    private final RuntimeConfig cfg;
    private final AppProps props;
    private final BotScreeningService bots;
    private final RedisGateway redis;
    private final JdbcTemplate jdbc;
    private final SeatSeeder seeder;
    private final SeatCache cache;

    public AdminController(RuntimeConfig cfg, AppProps props, BotScreeningService bots, RedisGateway redis,
                           JdbcTemplate jdbc, SeatSeeder seeder, SeatCache cache) {
        this.cfg = cfg;
        this.props = props;
        this.bots = bots;
        this.redis = redis;
        this.jdbc = jdbc;
        this.seeder = seeder;
        this.cache = cache;
    }

    private void auth(String key) {
        if (key == null || !key.equals(props.adminKey)) throw new ApiException(401, "ADMIN_KEY_REQUIRED", "Missing or wrong X-Admin-Key.");
    }

    @GetMapping("/config")
    public Map<String, Object> get(@RequestHeader(value = "X-Admin-Key", required = false) String key) {
        auth(key);
        Map<String, Object> out = new LinkedHashMap<>(cfg.snapshot());
        out.put("botModelMetrics", bots.metricsView());
        out.put("instance", props.instanceId);
        return out;
    }

    /**
     * Body example: {"botMode":"monitor"} (enforce|monitor|off), {"queueRequired":false},
     * {"paymentDown":true}, {"paymentFailureRate":0.3}, {"botEngine":"rules"}, {"admitPerTick":50}.
     */
    @PostMapping("/config")
    public Map<String, Object> set(@RequestHeader(value = "X-Admin-Key", required = false) String key,
                                   @RequestBody Map<String, Object> body) {
        auth(key);
        for (Map.Entry<String, Object> e : body.entrySet()) {
            if (!FIELDS.contains(e.getKey())) throw new ApiException(400, "UNKNOWN_SETTING", "Unknown setting " + e.getKey());
            cfg.set(e.getKey(), String.valueOf(e.getValue()));
        }
        return get(key);
    }

    /** Wipes the sale (Redis database + tables) and re-seeds: use between test runs. Assumes Redis is dedicated to this app. */
    @PostMapping("/reset")
    public Map<String, Object> reset(@RequestHeader(value = "X-Admin-Key", required = false) String key) {
        auth(key);
        redis.call(() -> {
            redis.template().execute((org.springframework.data.redis.core.RedisCallback<Object>) c -> {
                c.serverCommands().flushDb();
                return null;
            });
            return null;
        });
        jdbc.update("DELETE FROM tickets");
        jdbc.update("DELETE FROM orders");
        jdbc.update("DELETE FROM charges");
        cache.invalidate();
        boolean ok = seeder.ensureSeeded();
        return Map.of("reset", true, "seeded", ok);
    }
}
