package com.seatsurge.bot;

import com.seatsurge.config.RuntimeConfig;
import com.seatsurge.redis.RedisGateway;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Turns what we know about a session into an ALLOW / DEPRIORITISE / CHALLENGE / BLOCK decision. */
@Component
public class BotScreeningService {
    private static final Logger log = LoggerFactory.getLogger(BotScreeningService.class);

    private final RedisGateway redis;
    private final RuntimeConfig cfg;
    private volatile BotModel model;
    private volatile BotModel.Metrics metrics;

    public BotScreeningService(RedisGateway redis, RuntimeConfig cfg) {
        this.redis = redis;
        this.cfg = cfg;
    }

    @PostConstruct
    void train() {
        try {
            BotModel.Trained t = BotModel.trainDefault();
            model = t.model();
            metrics = t.metrics();
            log.info("Bot model trained: F1={} precision={} recall={}", t.metrics().f1(),
                    t.metrics().precision(), t.metrics().recall());
        } catch (RuntimeException e) {
            log.error("Bot model training failed, using rules fallback", e);
        }
    }

    public boolean modelActive() { return model != null && !"rules".equalsIgnoreCase(cfg.botEngine()); }

    public double f1() { return metrics == null ? 0 : Math.round(metrics.f1() * 1000) / 1000.0; }

    public Map<String, Object> metricsView() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (metrics != null) {
            m.put("precision", Math.round(metrics.precision() * 1000) / 1000.0);
            m.put("recall", Math.round(metrics.recall() * 1000) / 1000.0);
            m.put("f1", f1());
            m.put("trainSize", metrics.trainSize());
            m.put("testSize", metrics.testSize());
        }
        m.put("note", "Measured on synthetic traffic: shows the pipeline works, not real-world accuracy.");
        return m;
    }

    /** Score one session. Never throws: if anything is missing we fall back to rules or ALLOW. */
    public Decision evaluate(String uid, int writesPerMin, int ipUsers) {
        BotFeatures f = features(uid, writesPerMin, ipUsers);
        Decision d;
        try {
            d = modelActive() ? model.decide(f) : RuleScreening.decide(f);
        } catch (RuntimeException e) {
            log.warn("Model failed, rules fallback: {}", e.toString());
            d = RuleScreening.decide(f);
        }
        return d;
    }

    private BotFeatures features(String uid, int writesPerMin, int ipUsers) {
        double mean = BotFeatures.IMPUTED_MEAN_GAP, min = BotFeatures.IMPUTED_MIN_GAP, input = BotFeatures.IMPUTED_INPUT;
        boolean has = false;
        double age = 0;
        try {
            Map<Object, Object> t = redis.template().opsForHash().entries("tele:" + uid);
            if (!t.isEmpty()) {
                has = true;
                mean = Double.parseDouble(String.valueOf(t.getOrDefault("mean", mean)));
                min = Double.parseDouble(String.valueOf(t.getOrDefault("min", min)));
                input = Double.parseDouble(String.valueOf(t.getOrDefault("input", input)));
            }
            String created = redis.template().opsForValue().get("sess:" + uid);
            if (created != null) age = Math.max(0, (System.currentTimeMillis() - Long.parseLong(created)) / 1000.0);
        } catch (RuntimeException e) {
            // missing signals just mean "unknown"
        }
        return new BotFeatures(writesPerMin, mean, min, input, age, Math.max(1, ipUsers), has);
    }

    /** Keep a short, shared log for the dashboard and count blocks. ALLOW is sampled once per 30 s per session. */
    public void record(String uid, Decision d, boolean enforced) {
        try {
            if (d.action() == Action.ALLOW) {
                Boolean first = redis.template().opsForValue().setIfAbsent("bot:seen:" + uid, "1", Duration.ofSeconds(30));
                if (!Boolean.TRUE.equals(first)) return;
            }
            redis.template().opsForValue().increment("bot:cnt:" + d.action().name());
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("ts", System.currentTimeMillis());
            e.put("session", uid);
            e.put("action", d.action().label() + (enforced || d.action() == Action.ALLOW ? "" : " (monitor)"));
            e.put("score", Math.round(d.score() * 100) / 100.0);
            e.put("reason", d.reason());
            e.put("source", d.source());
            redis.template().opsForList().leftPush("bot:decisions", redis.mapper().writeValueAsString(e));
            redis.template().opsForList().trim("bot:decisions", 0, 59);
        } catch (Exception ignored) {
            // logging must never break a sale
        }
    }

    public long blockedCount() {
        long n = 0;
        try {
            for (String a : List.of("BLOCK", "CHALLENGE")) {
                String v = redis.template().opsForValue().get("bot:cnt:" + a);
                if (v != null) n += Long.parseLong(v);
            }
        } catch (RuntimeException ignored) {
            // dashboard only
        }
        return n;
    }
}
