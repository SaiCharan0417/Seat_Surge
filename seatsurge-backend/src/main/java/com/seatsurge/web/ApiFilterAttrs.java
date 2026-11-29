package com.seatsurge.web;

import jakarta.servlet.http.HttpServletRequest;

/** Request attributes set by ApiGuardFilter. */
public final class ApiFilterAttrs {
    public static final String PENALTY = ApiGuardFilter.ATTR_PENALTY;

    private ApiFilterAttrs() {}

    public static String uid(HttpServletRequest req) {
        Object u = req.getAttribute(ApiGuardFilter.ATTR_UID);
        if (u == null) throw new ApiException(401, "SESSION_INVALID", "Session expired, please start again.");
        return (String) u;
    }

    public static String ip(HttpServletRequest req) {
        Object i = req.getAttribute(ApiGuardFilter.ATTR_IP);
        return i == null ? req.getRemoteAddr() : (String) i;
    }
}
