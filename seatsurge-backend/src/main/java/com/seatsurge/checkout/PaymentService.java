package com.seatsurge.checkout;

import com.seatsurge.config.RuntimeConfig;
import com.seatsurge.config.AppProps;
import com.seatsurge.payment.CircuitBreaker;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Simulated payment provider behind a circuit breaker and a timeout.
 *
 * The `charges` table plays the role of the provider's own idempotency record: one row per idempotency key
 * (unique constraint). Calling charge() twice with the same key never charges twice; the second call gets
 * the first charge back. With a real provider you would pass the same key in its Idempotency-Key header.
 */
@Component
public class PaymentService {
    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    public record Charge(String chargeId, boolean reused) {}

    public static class PaymentException extends RuntimeException {
        private final boolean breakerOpen;

        public PaymentException(String message, boolean breakerOpen) {
            super(message, null, false, false);
            this.breakerOpen = breakerOpen;
        }

        public boolean breakerOpen() { return breakerOpen; }
    }

    private final JdbcTemplate jdbc;
    private final AppProps props;
    private final RuntimeConfig cfg;
    private final CircuitBreaker breaker;
    private final ExecutorService pool = Executors.newFixedThreadPool(48, r -> {
        Thread t = new Thread(r, "payment-call");
        t.setDaemon(true);
        return t;
    });

    public PaymentService(JdbcTemplate jdbc, AppProps props, RuntimeConfig cfg, CircuitBreaker breaker) {
        this.jdbc = jdbc;
        this.props = props;
        this.cfg = cfg;
        this.breaker = breaker;
    }

    public Charge charge(String idemKey, String holdId, String uid, int amount) {
        String existing = findCharge(idemKey);
        if (existing != null) return new Charge(existing, true);

        if (!breaker.allowRequest()) {
            throw new PaymentException("Payments are temporarily unavailable. Your seats are kept, please retry shortly.", true);
        }
        Future<Boolean> call = pool.submit(this::providerCall);
        try {
            call.get(props.paymentTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            call.cancel(true);
            breaker.recordFailure();
            throw new PaymentException("The payment provider took too long. You were not charged, please retry.", false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PaymentException("Payment interrupted. You were not charged.", false);
        } catch (java.util.concurrent.ExecutionException e) {
            breaker.recordFailure();
            throw new PaymentException("The payment provider reported an error. You were not charged, please retry.", false);
        }
        breaker.recordSuccess();

        String chargeId = "ch-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        try {
            jdbc.update("INSERT INTO charges (charge_id, idempotency_key, hold_id, user_id, amount, status, created_at) "
                    + "VALUES (?,?,?,?,?,?,?)", chargeId, idemKey, holdId, uid, amount, "OK", System.currentTimeMillis());
            return new Charge(chargeId, false);
        } catch (DuplicateKeyException e) {
            // two requests with the same key raced: the loser reuses the winner's charge
            String winner = findCharge(idemKey);
            return new Charge(winner == null ? chargeId : winner, true);
        }
    }

    public String status(String chargeId) {
        List<String> r = jdbc.queryForList("SELECT status FROM charges WHERE charge_id = ?", String.class, chargeId);
        return r.isEmpty() ? null : r.get(0);
    }

    public String statusByKey(String idemKey) {
        List<String> r = jdbc.queryForList("SELECT status FROM charges WHERE idempotency_key = ?", String.class, idemKey);
        return r.isEmpty() ? null : r.get(0);
    }

    /** Money taken but the seats are gone (should be near-impossible): give it back and record it. */
    public void refund(String chargeId) {
        try {
            jdbc.update("UPDATE charges SET status = 'REFUNDED' WHERE charge_id = ?", chargeId);
            log.warn("Refunded charge {}", chargeId);
        } catch (RuntimeException e) {
            log.error("REFUND FAILED for charge {} - needs manual attention", chargeId, e);
        }
    }

    public String health() {
        return breaker.state() == CircuitBreaker.State.OPEN ? "DOWN" : "UP";
    }

    private String findCharge(String idemKey) {
        List<String> r = jdbc.queryForList("SELECT charge_id FROM charges WHERE idempotency_key = ?", String.class, idemKey);
        return r.isEmpty() ? null : r.get(0);
    }

    private Boolean providerCall() throws Exception {
        long latency = cfg.paymentLatencyMs();
        if (latency > 0) Thread.sleep(latency);
        if (cfg.paymentDown()) throw new IllegalStateException("provider down");
        if (ThreadLocalRandom.current().nextDouble() < cfg.paymentFailureRate()) throw new IllegalStateException("provider error");
        return Boolean.TRUE;
    }
}
