package com.seatsurge.metrics;

import com.fasterxml.jackson.databind.JsonNode;
import com.seatsurge.bot.BotScreeningService;
import com.seatsurge.checkout.OrderRepository;
import com.seatsurge.checkout.OutboxDrainer;
import com.seatsurge.checkout.PaymentService;
import com.seatsurge.config.AppProps;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.seats.SeatCache;
import com.seatsurge.seats.SseHub;
import com.seatsurge.venue.Venue;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Live numbers for the ops dashboard. Keeps working (with local numbers) while Redis is down. */
@RestController
@RequestMapping("/api")
public class DashboardController {
    private final RedisGateway redis;
    private final MetricsService metrics;
    private final BotScreeningService bots;
    private final PaymentService payments;
    private final OrderRepository orders;
    private final OutboxDrainer outbox;
    private final AppProps props;
    private final SeatCache seatCache;
    private final SseHub sse;

    private volatile long dbStatsAt = 0;
    private volatile int[] dbStats = new int[]{0, 0, 0};

    public DashboardController(RedisGateway redis, MetricsService metrics, BotScreeningService bots,
                               PaymentService payments, OrderRepository orders, OutboxDrainer outbox,
                               AppProps props, SeatCache seatCache, SseHub sse) {
        this.redis = redis;
        this.metrics = metrics;
        this.bots = bots;
        this.payments = payments;
        this.orders = orders;
        this.outbox = outbox;
        this.props = props;
        this.seatCache = seatCache;
        this.sse = sse;
    }

    @GetMapping("/dashboard")
    public ResponseEntity<Map<String, Object>> dashboard() {
        Map<String, Object> d = new LinkedHashMap<>();
        boolean redisUp = redis.ping();
        long now = System.currentTimeMillis();

        double rps = metrics.rps();
        double p50 = metrics.seatMapStats().p50Ms();
        double p95 = metrics.seatMapStats().p95Ms();
        double apiP95 = metrics.apiStats().p95Ms();
        long hits = seatCache.hits(), misses = seatCache.misses();
        long sseClients = sse.clients();
        List<Map<String, Object>> instances = new ArrayList<>();
        long activeHolds = 0, sold = 0, botsBlocked = 0, dup = 0;
        List<Object> decisions = new ArrayList<>();

        if (redisUp) {
            try {
                rps = 0; p50 = 0; p95 = 0; apiP95 = 0; hits = 0; misses = 0; sseClients = 0;
                var tpl = redis.template();
                tpl.opsForZSet().removeRangeByScore("instances", 0, now - 5 * 60_000L);
                Set<ZSetOperations.TypedTuple<String>> members = tpl.opsForZSet().rangeWithScores("instances", 0, -1);
                if (members != null) {
                    for (ZSetOperations.TypedTuple<String> m : members) {
                        String id = m.getValue();
                        Double score = m.getScore();
                        boolean up = score != null && now - score < 4000;
                        Map<Object, Object> h = tpl.opsForHash().entries("inst:" + id);
                        double irps = up ? num(h.get("rps")) : 0;
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("id", id);
                        row.put("up", up);
                        row.put("rps", Math.round(irps * 10) / 10.0);
                        instances.add(row);
                        if (up) {
                            rps += irps;
                            p50 = Math.max(p50, num(h.get("seatP50")));
                            p95 = Math.max(p95, num(h.get("seatP95")));
                            apiP95 = Math.max(apiP95, num(h.get("apiP95")));
                            hits += (long) num(h.get("cacheHits"));
                            misses += (long) num(h.get("cacheMisses"));
                            sseClients += (long) num(h.get("sse"));
                        }
                    }
                }
                Long ah = tpl.opsForZSet().zCard("holds:exp");
                activeHolds = ah == null ? 0 : ah;
                String s = tpl.opsForValue().get("seats:sold");
                sold = s == null ? 0 : Long.parseLong(s);
                String dp = tpl.opsForValue().get("cnt:dupPrevented");
                dup = dp == null ? 0 : Long.parseLong(dp);
                botsBlocked = bots.blockedCount();
                List<String> raw = tpl.opsForList().range("bot:decisions", 0, 14);
                if (raw != null) {
                    for (String r : raw) {
                        try {
                            decisions.add(redis.mapper().readValue(r, Map.class));
                        } catch (Exception ignored) {
                            // skip a malformed log line
                        }
                    }
                }
            } catch (RuntimeException e) {
                redisUp = false;
            }
        }
        if (instances.isEmpty()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", props.instanceId);
            row.put("up", true);
            row.put("rps", Math.round(metrics.rps() * 10) / 10.0);
            instances.add(row);
        }

        d.put("rps", Math.round(rps * 10) / 10.0);
        d.put("p50", Math.round(p50 * 10) / 10.0);
        d.put("p95", Math.round(p95 * 10) / 10.0);
        d.put("apiP95", Math.round(apiP95 * 10) / 10.0);
        d.put("cacheHitRatio", hits + misses == 0 ? 0 : Math.round(1000.0 * hits / (hits + misses)) / 1000.0);
        d.put("activeHolds", activeHolds);
        d.put("seatsSold", sold);
        d.put("seatsTotal", Venue.SEATS);
        d.put("botsBlocked", botsBlocked);
        d.put("instances", instances);
        d.put("redis", redisUp ? "UP" : "DOWN");
        d.put("payment", payments.health());
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("mode", bots.modelActive() ? "model" : "rules");
        model.put("f1", bots.f1());
        d.put("botModel", model);
        d.put("decisions", decisions);
        d.put("sseClients", sseClients);
        d.put("duplicateChargesPrevented", dup);
        d.put("answeredBy", props.instanceId);

        // database-side proof (cached 2 s so dashboard polling stays cheap)
        try {
            if (now - dbStatsAt > 2000) {
                dbStats = new int[]{orders.ticketCount(), orders.orderCount(), orders.chargeCount()};
                dbStatsAt = now;
            }
            d.put("ticketsInDb", dbStats[0]);
            d.put("ordersInDb", dbStats[1]);
            d.put("chargesInDb", dbStats[2]);
        } catch (RuntimeException e) {
            d.put("dbError", true);
        }
        if (redisUp) {
            try {
                d.put("outboxPending", outbox.pending());
                d.put("doubleBookings", outbox.dead()); // seat conflicts caught at the database; must stay 0
            } catch (RuntimeException ignored) {
                // optional
            }
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(d);
    }

    private static double num(Object o) {
        try {
            return o == null ? 0 : Double.parseDouble(o.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
