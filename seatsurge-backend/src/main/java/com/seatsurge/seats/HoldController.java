package com.seatsurge.seats;

import com.seatsurge.web.ApiException;
import com.seatsurge.web.ApiFilterAttrs;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class HoldController {
    private final HoldService holds;

    public HoldController(HoldService holds) {
        this.holds = holds;
    }

    @PostMapping("/holds")
    public Map<String, Object> hold(HttpServletRequest req, @RequestBody Map<String, Object> body) {
        Object raw = body.get("seats");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new ApiException(400, "BAD_SEATS", "Choose at least one seat.");
        }
        List<Integer> seats = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Number n) || n.doubleValue() != Math.floor(n.doubleValue())) {
                throw new ApiException(400, "BAD_SEATS", "Seats must be whole numbers.");
            }
            seats.add(n.intValue());
        }
        return holds.hold(ApiFilterAttrs.uid(req), seats);
    }

    @DeleteMapping("/holds/{id}")
    public Map<String, Object> release(HttpServletRequest req, @PathVariable("id") String id) {
        holds.release(ApiFilterAttrs.uid(req), id);
        return Map.of();
    }
}
