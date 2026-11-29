package com.seatsurge.web;

import jakarta.servlet.http.HttpServletRequest;

final class ClientIp {
    private ClientIp() {}

    /** The gateway puts the real client address first in X-Forwarded-For. */
    static String of(HttpServletRequest req) {
        String xff = req.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int comma = xff.indexOf(',');
            return (comma < 0 ? xff : xff.substring(0, comma)).trim();
        }
        String real = req.getHeader("X-Real-IP");
        if (real != null && !real.isBlank()) return real.trim();
        return req.getRemoteAddr();
    }
}
