package com.seatsurge.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seatsurge.bot.Action;
import com.seatsurge.bot.BotScreeningService;
import com.seatsurge.bot.ChallengeService;
import com.seatsurge.bot.Decision;
import com.seatsurge.config.AppProps;
import com.seatsurge.config.RuntimeConfig;
import com.seatsurge.metrics.MetricsService;
import com.seatsurge.redis.RedisGateway;
import com.seatsurge.security.SessionTokens;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Front door of every /api call, in this order:
 *   1. who is it            (signed session token, no lookup)
 *   2. rate limit           (Redis token buckets, per user AND per IP, shared by all instances)
 *   3. bot screening        (join / hold / checkout only)
 *   4. admission check      (hold / checkout need the waiting-room pass)
 * Anything that needs Redis and cannot reach it is refused with 503 (fail closed). The one exception is
 * the seat map, which is served from the local cache, so shoppers still see the venue during an outage.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiGuardFilter extends OncePerRequestFilter {
    public static final String ATTR_UID = "uid";
    public static final String ATTR_IP = "ip";
    public static final String ATTR_PENALTY = "queuePenalty";

    private static final int PENALTY_POSITIONS = 250;

    private final SessionTokens tokens;
    private final RedisGateway redis;
    private final AppProps props;
    private final RuntimeConfig cfg;
    private final BotScreeningService bots;
    private final ChallengeService challenge;
    private final MetricsService metrics;
    private final ObjectMapper json;

    public ApiGuardFilter(SessionTokens tokens, RedisGateway redis, AppProps props, RuntimeConfig cfg,
                          BotScreeningService bots, ChallengeService challenge, MetricsService metrics,
                          ObjectMapper json) {
        this.tokens = tokens;
        this.redis = redis;
        this.props = props;
        this.cfg = cfg;
        this.bots = bots;
        this.challenge = challenge;
        this.metrics = metrics;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String p = req.getRequestURI();
        // SSE is long-lived (not a request/response sample); admin and actuator are operator tools
        return !p.startsWith("/api/") || p.equals("/api/stream") || p.startsWith("/api/admin");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        long t0 = System.nanoTime();
        String path = req.getRequestURI();
        boolean seatMap = path.equals("/api/seats");
        metrics.countRequest();
        try {
            if (!authorise(req, res, path)) return;
            chain.doFilter(req, res);
        } finally {
            long dt = System.nanoTime() - t0;
            if (seatMap) metrics.recordSeatMap(dt);
            else metrics.recordApi(dt);
        }
    }

    /** Returns false when it already wrote an error response. */
    private boolean authorise(HttpServletRequest req, HttpServletResponse res, String path) throws IOException {
        String method = req.getMethod();
        String ip = ClientIp.of(req);
        req.setAttribute(ATTR_IP, ip);

        String uid = tokens.verify(req.getHeader("X-User-Id"));
        boolean publicPath = path.equals("/api/session") || path.equals("/api/seats") || path.equals("/api/dashboard");
        if (uid == null && !publicPath) {
            return fail(res, new ApiException(401, "SESSION_INVALID", "Session expired, please start again."));
        }
        req.setAttribute(ATTR_UID, uid);

        // 2. rate limit + signals for the bot screener
        String cls = classify(method, path);
        Guard g;
        try {
            g = guard(uid, ip, cls);
        } catch (ApiException e) {
            if (e.status() == 503 && path.equals("/api/seats")) return true; // stale local cache will answer
            if (e.status() == 503 && path.equals("/api/dashboard")) return true; // dashboard reports Redis DOWN itself
            return fail(res, e);
        }
        if (!g.ok) {
            res.setHeader("Retry-After", String.valueOf(g.retryAfter));
            return fail(res, new ApiException(429, "RATE_LIMITED", "Too many requests, slow down a little.")
                    .with("retryAfter", g.retryAfter));
        }

        boolean join = method.equals("POST") && path.equals("/api/queue/join");
        boolean hold = path.equals("/api/holds") || path.startsWith("/api/holds/");
        boolean checkout = method.equals("POST") && path.equals("/api/checkout");

        // 3. bot screening
        if (uid != null && (join || (hold && method.equals("POST")) || checkout)) {
            String mode = cfg.botMode();
            if (!"off".equalsIgnoreCase(mode)) {
                Decision d = bots.evaluate(uid, g.writesPerMin, g.ipUsers);
                boolean enforce = "enforce".equalsIgnoreCase(mode);
                bots.record(uid, d, enforce);
                if (enforce) {
                    if (d.action() == Action.BLOCK) {
                        return fail(res, new ApiException(403, "BLOCKED",
                                "We could not verify this session. If you are a real fan, please refresh and try again."));
                    }
                    if (d.action() == Action.CHALLENGE && !challenge.passed(uid)) {
                        return fail(res, new ApiException(403, "CHALLENGE_REQUIRED", "Quick check before you continue.")
                                .with("question", challenge.question(uid)));
                    }
                    if (d.action() == Action.DEPRIORITISE || d.action() == Action.CHALLENGE) {
                        req.setAttribute(ATTR_PENALTY, PENALTY_POSITIONS);
                    }
                }
            }
        }

        // 4. only admitted shoppers may hold or pay
        if (uid != null && ((hold && (method.equals("POST") || method.equals("DELETE"))) || checkout)
                && cfg.queueRequired()) {
            String presented = req.getHeader("X-Admit-Token");
            String actual = presented == null ? null
                    : redis.call(() -> redis.template().opsForValue().get("admit:" + tokenUid(req)));
            if (presented == null || actual == null || !actual.equals(presented)) {
                return fail(res, new ApiException(403, "NOT_ADMITTED",
                        "Please join the waiting room first, or your pass has expired."));
            }
        }
        return true;
    }

    private static String tokenUid(HttpServletRequest req) {
        return (String) req.getAttribute(ATTR_UID);
    }

    private static String classify(String method, String path) {
        if (path.equals("/api/session")) return "SESSION";
        if (path.equals("/api/seats")) return "READ";
        if (path.equals("/api/dashboard") || path.equals("/api/queue/status") || path.equals("/api/telemetry")) return "POLL";
        if (method.equals("GET")) return "READ";
        return "WRITE";
    }

    private record Guard(boolean ok, int retryAfter, int writesPerMin, int ipUsers) {}

    private Guard guard(String uid, String ip, String cls) {
        double[] l = limits(cls);
        String r = redis.runRaw("guard", uid == null ? "-" : uid, ip, cls, l[0], l[1], l[2], l[3]);
        String[] p = r.split(":");
        return new Guard("1".equals(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
    }

    private double[] limits(String cls) {
        switch (cls) {
            case "WRITE": return new double[]{props.writeUserCap, props.writeUserRefill, props.writeIpCap, props.writeIpRefill};
            case "POLL": return new double[]{props.pollUserCap, props.pollUserRefill, props.pollIpCap, props.pollIpRefill};
            case "SESSION": return new double[]{props.sessionUserCap, props.sessionUserRefill, props.sessionIpCap, props.sessionIpRefill};
            default: return new double[]{props.readUserCap, props.readUserRefill, props.readIpCap, props.readIpRefill};
        }
    }

    private boolean fail(HttpServletResponse res, ApiException e) throws IOException {
        Map<String, Object> body = ApiExceptionHandler.body(e);
        res.setStatus(e.status());
        res.setContentType("application/json");
        res.setCharacterEncoding("UTF-8");
        json.writeValue(res.getOutputStream(), body);
        return false;
    }
}
