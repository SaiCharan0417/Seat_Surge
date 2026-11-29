package com.seatsurge.seats;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Fan-out of seat changes. Every instance subscribes to the Redis channel "seat-events", so a change made
 * through instance A reaches browsers connected to instance B. Events are published by the Lua scripts
 * themselves, in the same step as the state change, so their order always matches the order of changes.
 */
@Component
public class SseHub implements MessageListener {
    private static final Logger log = LoggerFactory.getLogger(SseHub.class);

    private final Set<SseEmitter> clients = new CopyOnWriteArraySet<>();
    private final RedisMessageListenerContainer container;
    // one thread keeps the broadcast order identical to the publish order
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sse-broadcast");
        t.setDaemon(true);
        return t;
    });

    public SseHub(RedisMessageListenerContainer container) {
        this.container = container;
    }

    @PostConstruct
    void subscribe() {
        container.addMessageListener(this, new ChannelTopic("seat-events"));
    }

    @PreDestroy
    void stop() {
        sender.shutdownNow();
        for (SseEmitter e : clients) {
            try { e.complete(); } catch (RuntimeException ignored) { /* closing */ }
        }
    }

    public int clients() { return clients.size(); }

    public SseEmitter register() {
        SseEmitter e = new SseEmitter(0L); // no server-side timeout; the browser reconnects if the link drops
        clients.add(e);
        e.onCompletion(() -> clients.remove(e));
        e.onTimeout(() -> clients.remove(e));
        e.onError(t -> clients.remove(e));
        try {
            e.send(SseEmitter.event().comment("connected"));
        } catch (IOException | IllegalStateException ex) {
            clients.remove(e);
        }
        return e;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        final String data = new String(message.getBody(), StandardCharsets.UTF_8);
        sender.execute(() -> broadcast(data));
    }

    private void broadcast(String data) {
        for (SseEmitter e : clients) {
            try {
                e.send(SseEmitter.event().name("seat").data(data));
            } catch (IOException | IllegalStateException ex) {
                clients.remove(e);
            }
        }
    }

    /** Keeps idle connections alive through proxies and lets us notice dead clients. */
    @Scheduled(fixedDelay = 15000)
    public void heartbeat() {
        sender.execute(() -> {
            for (SseEmitter e : clients) {
                try {
                    e.send(SseEmitter.event().comment("hb"));
                } catch (IOException | IllegalStateException ex) {
                    clients.remove(e);
                }
            }
        });
    }
}
