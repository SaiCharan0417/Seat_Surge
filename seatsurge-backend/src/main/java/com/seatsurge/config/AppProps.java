package com.seatsurge.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Every tunable in one place; defaults live in application.yml. */
@Component
public class AppProps {
    @Value("${seatsurge.instance-id}") public String instanceId;
    @Value("${seatsurge.session-secret}") public String sessionSecret;
    @Value("${seatsurge.admin-key}") public String adminKey;
    @Value("${seatsurge.hold-ttl-ms}") public long holdTtlMs;
    @Value("${seatsurge.pay-extend-ms}") public long payExtendMs;
    @Value("${seatsurge.hold-grace-ms}") public long holdGraceMs;
    @Value("${seatsurge.seat-cache-ttl-ms}") public long seatCacheTtlMs;

    @Value("${seatsurge.queue.required}") public boolean queueRequired;
    @Value("${seatsurge.queue.max-active}") public int queueMaxActive;
    @Value("${seatsurge.queue.per-tick}") public int queuePerTick;
    @Value("${seatsurge.queue.min-interval-ms}") public long queueMinIntervalMs;
    @Value("${seatsurge.queue.admit-ttl-ms}") public long queueAdmitTtlMs;
    @Value("${seatsurge.queue.tick-ms}") public long queueTickMs;

    @Value("${seatsurge.bot.mode}") public String botMode;

    @Value("${seatsurge.payment.failure-rate}") public double paymentFailureRate;
    @Value("${seatsurge.payment.latency-ms}") public long paymentLatencyMs;
    @Value("${seatsurge.payment.breaker-threshold}") public int breakerThreshold;
    @Value("${seatsurge.payment.breaker-open-ms}") public long breakerOpenMs;
    @Value("${seatsurge.payment.timeout-ms}") public long paymentTimeoutMs;

    @Value("${seatsurge.limits.read.user-cap}") public double readUserCap;
    @Value("${seatsurge.limits.read.user-refill}") public double readUserRefill;
    @Value("${seatsurge.limits.read.ip-cap}") public double readIpCap;
    @Value("${seatsurge.limits.read.ip-refill}") public double readIpRefill;
    @Value("${seatsurge.limits.write.user-cap}") public double writeUserCap;
    @Value("${seatsurge.limits.write.user-refill}") public double writeUserRefill;
    @Value("${seatsurge.limits.write.ip-cap}") public double writeIpCap;
    @Value("${seatsurge.limits.write.ip-refill}") public double writeIpRefill;
    @Value("${seatsurge.limits.poll.user-cap}") public double pollUserCap;
    @Value("${seatsurge.limits.poll.user-refill}") public double pollUserRefill;
    @Value("${seatsurge.limits.poll.ip-cap}") public double pollIpCap;
    @Value("${seatsurge.limits.poll.ip-refill}") public double pollIpRefill;
    @Value("${seatsurge.limits.session.user-cap}") public double sessionUserCap;
    @Value("${seatsurge.limits.session.user-refill}") public double sessionUserRefill;
    @Value("${seatsurge.limits.session.ip-cap}") public double sessionIpCap;
    @Value("${seatsurge.limits.session.ip-refill}") public double sessionIpRefill;
}
