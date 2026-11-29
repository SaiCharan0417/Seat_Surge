package com.seatsurge.web;

import java.util.LinkedHashMap;
import java.util.Map;

/** An error that maps straight to an HTTP status and a {error, message, ...} JSON body. */
public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final Map<String, Object> extra = new LinkedHashMap<>();

    public ApiException(int status, String code, String message) {
        super(message, null, false, false);
        this.status = status;
        this.code = code;
    }

    public ApiException with(String key, Object value) {
        extra.put(key, value);
        return this;
    }

    public int status() { return status; }
    public String code() { return code; }
    public Map<String, Object> extra() { return extra; }

    public static ApiException redisDown() {
        return new ApiException(503, "REDIS_DOWN",
                "Sales are briefly paused while we recover. Your place and holds are safe.");
    }
}
