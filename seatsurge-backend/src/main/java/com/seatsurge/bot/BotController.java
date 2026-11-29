package com.seatsurge.bot;

import com.seatsurge.redis.RedisGateway;
import com.seatsurge.web.ApiException;
import com.seatsurge.web.ApiFilterAttrs;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class BotController {
    private final ChallengeService challenge;
    private final RedisGateway redis;

    public BotController(ChallengeService challenge, RedisGateway redis) {
        this.challenge = challenge;
        this.redis = redis;
    }

    @PostMapping("/challenge/verify")
    public Map<String, Object> verify(HttpServletRequest req, @RequestBody Map<String, Object> body) {
        String uid = ApiFilterAttrs.uid(req);
        Object a = body.get("answer");
        if (!challenge.verify(uid, a == null ? null : String.valueOf(a))) {
            throw new ApiException(400, "WRONG_ANSWER", "That is not the right answer, try again.");
        }
        return Map.of("ok", true);
    }

    /** Behaviour signals from the browser (counts and timings only, no content). */
    @PostMapping("/telemetry")
    public Map<String, Object> telemetry(HttpServletRequest req, @RequestBody Map<String, Object> body) {
        String uid = ApiFilterAttrs.uid(req);
        double input = num(body.get("pointerMoves")) + num(body.get("clicks")) + num(body.get("keyPresses"));
        Map<String, String> h = new HashMap<>();
        h.put("input", String.valueOf(Math.min(input, 100000)));
        // a gap of 0 means "no actions this window": leave it out so it is treated as unknown, not as superhuman speed
        double mean = clamp(num(body.get("meanGapMs")), 0, 600000);
        double min = clamp(num(body.get("minGapMs")), 0, 600000);
        if (mean > 0) h.put("mean", String.valueOf(mean));
        if (min > 0) h.put("min", String.valueOf(min));
        redis.call(() -> {
            redis.template().opsForHash().putAll("tele:" + uid, h);
            redis.template().expire("tele:" + uid, Duration.ofSeconds(120));
            return null;
        });
        return Map.of("ok", true);
    }

    private static double num(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        try {
            return o == null ? 0 : Double.parseDouble(o.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
