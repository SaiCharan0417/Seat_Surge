package com.seatsurge.checkout;

import com.fasterxml.jackson.databind.JsonNode;
import com.seatsurge.redis.RedisGateway;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Transactional outbox. The sell script puts every paid order on a Redis list in the same atomic step that
 * marks the seats SOLD. This class moves them to the database. If an instance crashes right after payment,
 * any other instance (or the same one after restart) finishes the job, so a paid order is never lost.
 * Several instances may drain at once: the unique keys make the second write a harmless duplicate.
 */
@Component
public class OutboxDrainer {
    private static final Logger log = LoggerFactory.getLogger(OutboxDrainer.class);
    private static final String LIST = "outbox:orders";

    private final RedisGateway redis;
    private final OrderRepository orders;

    public OutboxDrainer(RedisGateway redis, OrderRepository orders) {
        this.redis = redis;
        this.orders = orders;
    }

    @Scheduled(fixedDelayString = "${seatsurge.outbox.drain-interval-ms:300}")
    public void drain() {
        try {
            List<String> batch = redis.template().opsForList().range(LIST, 0, 49);
            if (batch == null) return;
            for (String raw : batch) persist(raw);
        } catch (RuntimeException e) {
            log.debug("Outbox drain postponed: {}", e.toString());
        }
    }

    /** Write one outbox entry to the database, then remove it from the list. Throws if the DB is unavailable. */
    public void persist(String raw) {
        try {
            JsonNode order = redis.mapper().readTree(raw);
            OrderRepository.Result r = orders.save(order);
            if (r == OrderRepository.Result.SEAT_CONFLICT) {
                // would be a double sale; refuse it, keep the evidence, and alert on the dashboard
                log.error("SEAT CONFLICT while saving order {} - moved to outbox:dead", order.path("orderId").asText());
                redis.template().opsForList().leftPush("outbox:dead", raw);
            }
            redis.template().opsForList().remove(LIST, 1, raw);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            log.error("Unreadable outbox entry moved to outbox:dead: {}", raw);
            redis.template().opsForList().leftPush("outbox:dead", raw);
            redis.template().opsForList().remove(LIST, 1, raw);
        }
    }

    public long pending() {
        Long n = redis.template().opsForList().size(LIST);
        return n == null ? 0 : n;
    }

    public long dead() {
        Long n = redis.template().opsForList().size("outbox:dead");
        return n == null ? 0 : n;
    }
}
