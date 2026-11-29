package com.seatsurge.web;

import com.seatsurge.redis.RedisGateway;
import com.seatsurge.security.SessionTokens;
import java.time.Duration;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Stateless sessions: the id is an HMAC-signed token, so any instance can verify it without a lookup. */
@RestController
@RequestMapping("/api")
public class SessionController {
    private final SessionTokens tokens;
    private final RedisGateway redis;

    public SessionController(SessionTokens tokens, RedisGateway redis) {
        this.tokens = tokens;
        this.redis = redis;
    }

    @PostMapping("/session")
    public Map<String, Object> create() {
        String id = tokens.create();
        // session age is a bot feature; losing this key only means "age unknown", never a failure
        try {
            redis.template().opsForValue().set("sess:" + id, String.valueOf(System.currentTimeMillis()),
                    Duration.ofHours(6));
        } catch (RuntimeException ignored) {
            // not fatal
        }
        return Map.of("userId", id);
    }
}
