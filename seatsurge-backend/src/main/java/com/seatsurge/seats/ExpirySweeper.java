package com.seatsurge.seats;

import com.fasterxml.jackson.databind.JsonNode;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Frees seats whose hold ran out. Runs every 500 ms on every instance; the Lua script is atomic, so each
 * expired hold is released exactly once no matter how many instances race. If an instance dies, the others
 * simply carry on, so expiry never depends on a single node.
 */
@Component
public class ExpirySweeper {
    private static final Logger log = LoggerFactory.getLogger(ExpirySweeper.class);
    private final RedisGateway redis;
    private final SeatCache cache;

    public ExpirySweeper(RedisGateway redis, SeatCache cache) {
        this.redis = redis;
        this.cache = cache;
    }

    @Scheduled(fixedDelayString = "${seatsurge.sweep-interval-ms:500}")
    public void sweep() {
        try {
            JsonNode r = redis.run("sweep", 200);
            if (r.path("expired").asInt(0) > 0) {
                cache.invalidate();
                log.info("Released {} expired hold(s), {} seat(s)", r.path("expired").asInt(), r.path("seats").asInt());
            }
        } catch (ApiException ignored) {
            // Redis down: nothing to sweep until it is back (holds are in Redis too)
        } catch (RuntimeException e) {
            log.warn("Sweep failed: {}", e.toString());
        }
    }
}
