package com.seatsurge.checkout;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** Writes a paid order and its tickets in ONE transaction. Primary keys make double sales impossible even here. */
@Repository
public class OrderRepository {
    public enum Result { SAVED, DUPLICATE, SEAT_CONFLICT }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public OrderRepository(JdbcTemplate jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    public Result save(JsonNode o) {
        final String orderId = o.path("orderId").asText();
        Integer already = jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE order_id = ?", Integer.class, orderId);
        if (already != null && already > 0) return Result.DUPLICATE;

        final long ts = o.path("ts").asLong(System.currentTimeMillis());
        StringBuilder seatList = new StringBuilder();
        for (JsonNode s : o.path("seats")) {
            if (seatList.length() > 0) seatList.append(',');
            seatList.append(s.asInt());
        }
        try {
            return tx.execute(status -> {
                try {
                    jdbc.update("INSERT INTO orders (order_id, user_id, hold_id, idempotency_key, charge_id, amount, seats, created_at) "
                                    + "VALUES (?,?,?,?,?,?,?,?)",
                            orderId, o.path("userId").asText(), o.path("holdId").asText(), o.path("idemKey").asText(),
                            o.path("chargeId").asText(), o.path("amount").asInt(), seatList.toString(), ts);
                } catch (DuplicateKeyException e) {
                    return Result.DUPLICATE; // same hold or same idempotency key: it is the same purchase
                }
                for (JsonNode s : o.path("seats")) {
                    jdbc.update("INSERT INTO tickets (seat_index, order_id, user_id, created_at) VALUES (?,?,?,?)",
                            s.asInt(), orderId, o.path("userId").asText(), ts);
                }
                return Result.SAVED;
            });
        } catch (DuplicateKeyException e) {
            return Result.SEAT_CONFLICT; // a ticket row for this seat already exists under another order
        }
    }

    public int ticketCount() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM tickets", Integer.class);
        return n == null ? 0 : n;
    }

    public int orderCount() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        return n == null ? 0 : n;
    }

    public int chargeCount() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM charges WHERE status = 'OK'", Integer.class);
        return n == null ? 0 : n;
    }
}
