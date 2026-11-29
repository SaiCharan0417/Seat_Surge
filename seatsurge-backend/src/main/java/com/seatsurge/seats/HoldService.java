package com.seatsurge.seats;

import com.fasterxml.jackson.databind.JsonNode;
import com.seatsurge.config.AppProps;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.venue.Venue;
import com.seatsurge.web.ApiException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class HoldService {
    private final RedisGateway redis;
    private final AppProps props;
    private final SeatCache cache;
    private final SeatSeeder seeder;

    public HoldService(RedisGateway redis, AppProps props, SeatCache cache, SeatSeeder seeder) {
        this.redis = redis;
        this.props = props;
        this.cache = cache;
        this.seeder = seeder;
    }

    /** All-or-nothing hold of 1..6 adjacent seats in one row. The decision is made inside Redis. */
    public Map<String, Object> hold(String uid, List<Integer> seats) {
        String problem = Venue.validateGroup(seats);
        if (problem != null) throw new ApiException(400, "BAD_SEATS", problem);

        String holdId = "h-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Object[] args = new Object[4 + seats.size()];
        args[0] = holdId;
        args[1] = uid;
        args[2] = props.holdTtlMs;
        args[3] = props.holdGraceMs;
        for (int i = 0; i < seats.size(); i++) args[4 + i] = seats.get(i);

        JsonNode r = redis.run("hold", args);
        if (!r.path("ok").asBoolean() && "NOT_SEEDED".equals(r.path("err").asText())) {
            if (seeder.ensureSeeded()) r = redis.run("hold", args);
        }
        cache.invalidate();
        if (r.path("ok").asBoolean()) {
            long exp = r.path("exp").asLong();
            long now = r.path("now").asLong();
            List<Integer> held = new ArrayList<>();
            for (JsonNode n : r.path("seats")) held.add(n.asInt());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("holdId", holdId);
            out.put("seats", held);
            out.put("expiresAt", exp);
            out.put("serverNow", now);
            out.put("ttlMs", exp - now);
            return out;
        }
        String err = r.path("err").asText();
        switch (err) {
            case "SEAT_TAKEN": {
                List<Integer> conflict = new ArrayList<>();
                for (JsonNode n : r.path("conflict")) conflict.add(n.asInt());
                throw new ApiException(409, "SEAT_TAKEN", "Someone just took one of those seats.").with("conflict", conflict);
            }
            case "ACTIVE_PAYMENT":
                throw new ApiException(409, "PAYMENT_IN_PROGRESS", "A payment is in progress for your current seats.");
            case "BAD_COUNT":
                throw new ApiException(400, "BAD_SEATS", "Choose between 1 and " + Venue.MAX_GROUP + " seats.");
            default:
                throw new ApiException(503, "NOT_READY", "Seat map is loading, try again in a moment.");
        }
    }

    public void release(String uid, String holdId) {
        JsonNode r = redis.run("release", holdId, uid);
        cache.invalidate();
        if (r.path("ok").asBoolean()) return;
        switch (r.path("err").asText()) {
            case "NOT_FOUND": return; // already expired or released: releasing twice is fine
            case "FORBIDDEN": throw new ApiException(403, "FORBIDDEN", "That hold belongs to someone else.");
            case "ACTIVE_PAYMENT": throw new ApiException(409, "PAYMENT_IN_PROGRESS", "Payment is in progress, seats cannot be released now.");
            default: throw new ApiException(500, "INTERNAL", "Could not release the hold.");
        }
    }
}
