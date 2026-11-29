package com.seatsurge.config;

import com.seatsurge.metrics.LatencyRecorder;
import com.seatsurge.payment.CircuitBreaker;
import com.seatsurge.security.SessionTokens;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
public class AppConfig {

    @Bean
    public SessionTokens sessionTokens(AppProps p) {
        return new SessionTokens(p.sessionSecret);
    }

    /** Latency of the seat-map endpoint (the spec's p95 < 200 ms target). */
    @Bean
    public LatencyRecorder seatMapLatency() {
        return new LatencyRecorder();
    }

    /** Latency of every other API call. */
    @Bean
    public LatencyRecorder apiLatency() {
        return new LatencyRecorder();
    }

    @Bean
    public CircuitBreaker paymentBreaker(AppProps p) {
        return new CircuitBreaker(p.breakerThreshold, p.breakerOpenMs);
    }

    @Bean
    public RedisMessageListenerContainer redisListenerContainer(RedisConnectionFactory cf) {
        RedisMessageListenerContainer c = new RedisMessageListenerContainer();
        c.setConnectionFactory(cf);
        return c;
    }
}
