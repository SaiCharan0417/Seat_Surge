package com.seatsurge.queue;

import com.fasterxml.jackson.databind.JsonNode;
import com.seatsurge.config.AppProps;
import com.seatsurge.config.RuntimeConfig;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.web.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Waiting room. One Redis ZSET + counter gives every instance the same order and the same position numbers. */
@Service
public class QueueService {
    private final RedisGateway redis;
    private final RuntimeConfig cfg;
    private final AppProps props;

    public QueueService(RedisGateway redis, RuntimeConfig cfg, AppProps props) {
        this.redis = redis;
        this.cfg = cfg;
        this.props = props;
    }

    public Map<String, Object> join(String uid, int penalty) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!cfg.queueRequired()) {
            out.put("status", "ADMITTED");
            return out;
        }
        JsonNode r = redis.run("queue_join", uid, penalty);
        String status = r.path("status").asText();
        out.put("status", status);
        if ("WAITING".equals(status)) {
            int pos = r.path("position").asInt();
            out.put("position", pos);
            out.put("initialPosition", r.path("initial").asInt(pos));
            out.put("etaSeconds", eta(pos));
        } else {
            // already admitted (e.g. joined twice): hand the pass over so the client can go straight in
            JsonNode s = redis.run("queue_status", uid);
            if (s.has("token")) out.put("admitToken", s.path("token").asText());
        }
        return out;
    }

    public Map<String, Object> status(String uid) {
        JsonNode r = redis.run("queue_status", uid);
        String status = r.path("status").asText();
        Map<String, Object> out = new LinkedHashMap<>();
        switch (status) {
            case "ADMITTED":
                out.put("status", "ADMITTED");
                out.put("position", 0);
                out.put("admitToken", r.path("token").asText());
                return out;
            case "WAITING": {
                int pos = r.path("position").asInt();
                out.put("status", "WAITING");
                out.put("position", pos);
                out.put("initialPosition", r.path("initial").asInt(pos));
                out.put("etaSeconds", eta(pos));
                return out;
            }
            default:
                if (!cfg.queueRequired()) {
                    out.put("status", "ADMITTED");
                    out.put("position", 0);
                    return out;
                }
                throw new ApiException(404, "NOT_IN_QUEUE", "You are not in the waiting room.");
        }
    }

    public void leave(String uid) {
        redis.runRaw("queue_leave", uid);
    }

    /** People ahead of you / people admitted per second. */
    private int eta(int position) {
        double perSec = cfg.admitPerTick() * 1000.0 / Math.max(props.queueTickMs, props.queueMinIntervalMs);
        return (int) Math.ceil(Math.max(0, position - 1) / Math.max(0.1, perSec));
    }
}
