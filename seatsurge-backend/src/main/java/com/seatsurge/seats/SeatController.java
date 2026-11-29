package com.seatsurge.seats;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.seatsurge.venue.Venue;

@RestController
@RequestMapping("/api")
public class SeatController {
    private final SeatCache cache;

    public SeatController(SeatCache cache) {
        this.cache = cache;
    }

    @GetMapping("/seats")
    public ResponseEntity<Map<String, Object>> seats() {
        SeatCache.Snapshot s = cache.get();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", s.version());
        m.put("rows", Venue.ROWS);
        m.put("cols", Venue.COLS);
        m.put("states", s.states());
        if (s.stale()) m.put("stale", true);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(m);
    }
}
