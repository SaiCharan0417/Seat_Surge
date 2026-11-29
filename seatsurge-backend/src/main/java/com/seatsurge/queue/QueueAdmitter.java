package com.seatsurge.queue;

import com.seatsurge.config.AppProps;
import com.seatsurge.config.RuntimeConfig;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Lets people in strictly in queue order. Every instance runs this timer; the Lua script enforces one
 * global admission pace, so adding instances never makes the queue move faster (and one instance dying
 * never stops it).
 */
@Component
public class QueueAdmitter {
    private static final Logger log = LoggerFactory.getLogger(QueueAdmitter.class);
    private final RedisGateway redis;
    private final RuntimeConfig cfg;
    private final AppProps props;

    public QueueAdmitter(RedisGateway redis, RuntimeConfig cfg, AppProps props) {
        this.redis = redis;
        this.cfg = cfg;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${seatsurge.queue.tick-ms:1000}")
    public void tick() {
        try {
            String n = redis.runRaw("queue_admit", cfg.admitMaxActive(), cfg.admitPerTick(),
                    props.queueMinIntervalMs, props.queueAdmitTtlMs);
            if (n != null && !"0".equals(n)) log.debug("Admitted {} shopper(s)", n);
        } catch (ApiException ignored) {
            // Redis down: the queue just pauses
        } catch (RuntimeException e) {
            log.warn("Admission tick failed: {}", e.toString());
        }
    }
}
