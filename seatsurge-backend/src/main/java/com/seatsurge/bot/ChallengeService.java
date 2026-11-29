package com.seatsurge.bot;

import com.seatsurge.redis.RedisGateway;
import com.seatsurge.web.ApiException;
import java.security.SecureRandom;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** Tiny arithmetic challenge for risky sessions. State lives in Redis so any instance can verify. */
@Component
public class ChallengeService {
    private final RedisGateway redis;
    private final SecureRandom rnd = new SecureRandom();

    public ChallengeService(RedisGateway redis) {
        this.redis = redis;
    }

    public boolean passed(String uid) {
        return redis.call(() -> Boolean.TRUE.equals(redis.template().hasKey("chal:ok:" + uid)));
    }

    /** Creates (or reuses) a question for this session and returns its text, e.g. "7 + 5". */
    public String question(String uid) {
        return redis.call(() -> {
            String qk = "chal:t:" + uid;
            String existing = redis.template().opsForValue().get(qk);
            if (existing != null) return existing;
            int a = 2 + rnd.nextInt(14), b = 2 + rnd.nextInt(14);
            String text = a + " + " + b;
            redis.template().opsForValue().set(qk, text, Duration.ofMinutes(5));
            redis.template().opsForValue().set("chal:a:" + uid, String.valueOf(a + b), Duration.ofMinutes(5));
            return text;
        });
    }

    public boolean verify(String uid, String answer) {
        return redis.call(() -> {
            Long tries = redis.template().opsForValue().increment("chal:try:" + uid);
            if (tries != null && tries == 1) redis.template().expire("chal:try:" + uid, Duration.ofMinutes(1));
            if (tries != null && tries > 6) throw new ApiException(429, "RATE_LIMITED", "Too many attempts, wait a minute.")
                    .with("retryAfter", 60);
            String expected = redis.template().opsForValue().get("chal:a:" + uid);
            if (expected == null || answer == null || !expected.equals(answer.trim())) return false;
            redis.template().delete(java.util.List.of("chal:a:" + uid, "chal:t:" + uid));
            redis.template().opsForValue().set("chal:ok:" + uid, "1", Duration.ofMinutes(15));
            return true;
        });
    }
}
