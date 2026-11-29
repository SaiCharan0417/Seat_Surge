package com.seatsurge.checkout;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.seatsurge.config.AppProps;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.seats.SeatCache;
import com.seatsurge.venue.Venue;
import com.seatsurge.web.ApiException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Checkout, built so that a retry, a double click or a crash can never charge twice or sell twice.
 *
 *   idempotency key  -> Redis record (success is replayed) + unique key in the charge ledger + unique keys in orders
 *   pin the hold     -> the 2-minute timer cannot expire under someone who is paying
 *   charge           -> breaker + timeout; ledger row is unique per key
 *   sell (Lua)       -> seats HELD -> SOLD and the order goes to the outbox in one atomic step
 *   persist          -> outbox drained into the database (also retried by the background drainer)
 *
 * Only SUCCESS is cached under the key. Failures are safe to retry because every step above is idempotent.
 */
@Service
public class CheckoutService {
    private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);
    private static final String IN_PROGRESS = "{\"state\":\"IN_PROGRESS\"}";

    private final RedisGateway redis;
    private final PaymentService payments;
    private final OutboxDrainer outbox;
    private final AppProps props;
    private final SeatCache cache;

    public CheckoutService(RedisGateway redis, PaymentService payments, OutboxDrainer outbox, AppProps props, SeatCache cache) {
        this.redis = redis;
        this.payments = payments;
        this.outbox = outbox;
        this.props = props;
        this.cache = cache;
    }

    public Map<String, Object> checkout(String uid, String holdId, String idemKey) {
        if (idemKey == null || idemKey.isBlank() || idemKey.length() > 100) {
            throw new ApiException(400, "IDEMPOTENCY_KEY_REQUIRED", "A valid Idempotency-Key header is required.");
        }
        if (holdId == null || holdId.isBlank()) throw new ApiException(400, "BAD_REQUEST", "holdId is required.");

        final String scopedKey = uid + ":" + idemKey;
        final String redisKey = "idem:" + scopedKey;

        for (int attempt = 0; attempt < 3; attempt++) {
            Boolean first = redis.call(() ->
                    redis.template().opsForValue().setIfAbsent(redisKey, IN_PROGRESS, Duration.ofSeconds(30)));
            if (Boolean.TRUE.equals(first)) {
                try {
                    Map<String, Object> result = process(uid, holdId, scopedKey);
                    storeFinal(redisKey, result);
                    return result;
                } catch (RuntimeException e) {
                    // not a success: forget the key so a retry runs the (idempotent) steps again
                    try { redis.template().delete(redisKey); } catch (RuntimeException ignored) { /* expires in 30 s */ }
                    throw e;
                }
            }
            Map<String, Object> replay = awaitFinal(redisKey);
            if (replay != null) {
                bump("cnt:dupPrevented");
                return replay;
            }
        }
        throw new ApiException(503, "PAYMENT_PENDING", "Your payment is still being processed, please retry in a moment.");
    }

    private Map<String, Object> process(String uid, String holdId, String scopedKey) {
        // A previous attempt that already charged and was then refunded cannot be resurrected.
        if ("REFUNDED".equals(payments.statusByKey(scopedKey))) {
            throw new ApiException(410, "HOLD_EXPIRED", "That hold is no longer valid.");
        }

        JsonNode pin = redis.run("pin", holdId, uid, props.payExtendMs);
        if (!pin.path("ok").asBoolean()) {
            switch (pin.path("err").asText()) {
                case "FORBIDDEN":
                    throw new ApiException(403, "FORBIDDEN", "That hold belongs to someone else.");
                case "NOT_FOUND": {
                    // Maybe a previous attempt already completed and only the idempotency record was lost.
                    JsonNode sold = soldOrder(holdId);
                    if (sold != null && uid.equals(sold.path("userId").asText())) return success(sold);
                    throw new ApiException(410, "HOLD_EXPIRED", "Your hold expired, the seats were released.");
                }
                default:
                    throw new ApiException(410, "HOLD_EXPIRED", "Your hold expired, the seats were released.");
            }
        }

        List<Integer> seats = new ArrayList<>();
        for (String s : pin.path("seats").asText().split(",")) if (!s.isBlank()) seats.add(Integer.parseInt(s.trim()));
        int amount = Venue.total(seats);

        PaymentService.Charge charge;
        try {
            charge = payments.charge(scopedKey, holdId, uid, amount);
        } catch (PaymentService.PaymentException e) {
            // fail closed: no money taken, seats stay held until the (extended) deadline
            throw new ApiException(e.breakerOpen() ? 503 : 502,
                    e.breakerOpen() ? "PAYMENT_UNAVAILABLE" : "PAYMENT_FAILED", e.getMessage()).with("retryable", true);
        }

        if (charge.reused()) bump("cnt:dupPrevented"); // the provider ledger stopped a second charge

        String orderId = "o-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        JsonNode sell = redis.run("sell", holdId, uid, orderId, scopedKey, charge.chargeId(), amount);
        if (!sell.path("ok").asBoolean()) {
            String err = sell.path("err").asText();
            if ("FORBIDDEN".equals(err)) throw new ApiException(403, "FORBIDDEN", "That hold belongs to someone else.");
            // seats are gone although we charged: give the money back and tell the customer
            JsonNode already = soldOrder(holdId);
            if (already != null && uid.equals(already.path("userId").asText())) return success(already);
            payments.refund(charge.chargeId());
            log.warn("Sell failed after charge ({}), refunded {}", err, charge.chargeId());
            throw new ApiException(410, "HOLD_EXPIRED", "Your hold expired before payment completed. You have been refunded.")
                    .with("refunded", true);
        }

        cache.invalidate();
        JsonNode order = sell.path("order");
        try {
            outbox.persist(sell.path("raw").asText()); // best effort; the drainer retries if this fails
        } catch (RuntimeException e) {
            log.warn("Order {} will be saved by the outbox drainer: {}", orderId, e.toString());
        }
        return success(order);
    }

    private void bump(String counter) {
        try {
            redis.template().opsForValue().increment(counter);
        } catch (RuntimeException ignored) {
            // statistics only
        }
    }

    private JsonNode soldOrder(String holdId) {
        String raw = redis.call(() -> redis.template().opsForValue().get("sold:hold:" + holdId));
        if (raw == null) return null;
        try {
            return redis.mapper().readTree(raw);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private Map<String, Object> success(JsonNode order) {
        List<Integer> seats = new ArrayList<>();
        for (JsonNode s : order.path("seats")) seats.add(s.asInt());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUCCESS");
        out.put("orderId", order.path("orderId").asText());
        out.put("seats", seats);
        out.put("amount", order.path("amount").asInt());
        return out;
    }

    private void storeFinal(String redisKey, Map<String, Object> result) {
        try {
            redis.template().opsForValue().set(redisKey, redis.mapper().writeValueAsString(result), Duration.ofMinutes(30));
        } catch (JsonProcessingException | RuntimeException e) {
            // the sold:hold record still lets a retry find this order
            log.warn("Could not store idempotency result: {}", e.toString());
        }
    }

    /** Wait for the request that owns this key to finish (up to 6 s). Null = the owner failed and released the key. */
    private Map<String, Object> awaitFinal(String redisKey) {
        long deadline = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < deadline) {
            String v = redis.call(() -> redis.template().opsForValue().get(redisKey));
            if (v == null) return null;
            if (!v.contains("IN_PROGRESS")) {
                try {
                    return redis.mapper().readValue(v, new TypeReference<Map<String, Object>>() {});
                } catch (JsonProcessingException e) {
                    return null;
                }
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new ApiException(503, "PAYMENT_PENDING", "Your payment is still being processed, please retry in a moment.");
    }
}
