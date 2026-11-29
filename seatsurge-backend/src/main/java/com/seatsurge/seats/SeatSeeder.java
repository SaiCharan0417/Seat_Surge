package com.seatsurge.seats;

import com.seatsurge.redis.RedisGateway;
import com.seatsurge.venue.Venue;
import com.seatsurge.web.ApiException;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Builds the Redis seat map from the database (sold seats) the first time it is missing. Safe if both
 * instances start together (the script only seeds once). The same check runs every 2 s, so if Redis is
 * wiped or restarted the map is rebuilt from the database and nobody can buy an already sold seat.
 */
@Component
public class SeatSeeder {
    private static final Logger log = LoggerFactory.getLogger(SeatSeeder.class);

    private final RedisGateway redis;
    private final JdbcTemplate jdbc;

    public SeatSeeder(RedisGateway redis, JdbcTemplate jdbc) {
        this.redis = redis;
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        ensureSeeded();
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 2000)
    public void watchdog() {
        ensureSeeded();
    }

    /** @return true if the map exists afterwards */
    public synchronized boolean ensureSeeded() {
        try {
            Boolean exists = redis.call(() -> redis.template().hasKey("seats:map"));
            if (Boolean.TRUE.equals(exists)) return true;
            List<Integer> sold = jdbc.queryForList("SELECT seat_index FROM tickets", Integer.class);
            char[] map = new char[Venue.SEATS];
            Arrays.fill(map, 'A');
            for (int i : sold) if (i >= 0 && i < Venue.SEATS) map[i] = 'S';
            // epoch millis as the first version: after a Redis wipe, versions still move forward
            String r = redis.runRaw("seed", new String(map), System.currentTimeMillis(), sold.size());
            log.info("Seat map {} ({} sold seats loaded from the database)", "1".equals(r) ? "seeded" : "already present", sold.size());
            return true;
        } catch (ApiException e) {
            return false; // Redis down: try again at the next tick
        } catch (RuntimeException e) {
            log.warn("Seeding failed: {}", e.toString());
            return false;
        }
    }
}
