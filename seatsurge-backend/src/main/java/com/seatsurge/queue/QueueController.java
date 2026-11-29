package com.seatsurge.queue;

import com.seatsurge.web.ApiFilterAttrs;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/queue")
public class QueueController {
    private final QueueService queue;

    public QueueController(QueueService queue) {
        this.queue = queue;
    }

    @PostMapping("/join")
    public Map<String, Object> join(HttpServletRequest req) {
        Object p = req.getAttribute(ApiFilterAttrs.PENALTY);
        return queue.join(ApiFilterAttrs.uid(req), p instanceof Integer i ? i : 0);
    }

    @GetMapping("/status")
    public Map<String, Object> status(HttpServletRequest req) {
        return queue.status(ApiFilterAttrs.uid(req));
    }

    @PostMapping("/leave")
    public Map<String, Object> leave(HttpServletRequest req) {
        queue.leave(ApiFilterAttrs.uid(req));
        return Map.of();
    }
}
