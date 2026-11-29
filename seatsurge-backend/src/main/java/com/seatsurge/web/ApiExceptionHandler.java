package com.seatsurge.web;

import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    public static Map<String, Object> body(ApiException e) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("error", e.code());
        b.put("message", e.getMessage());
        b.putAll(e.extra());
        return b;
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> api(ApiException e) {
        return ResponseEntity.status(e.status()).body(body(e));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> badBody(HttpMessageNotReadableException e) {
        return ResponseEntity.status(400).body(Map.of("error", "BAD_REQUEST", "message", "Malformed request body."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> other(Exception e) {
        // Spring's own web errors (404, 405, 415...) keep their real status instead of becoming 500
        if (e instanceof org.springframework.web.ErrorResponse er) {
            int st = er.getStatusCode().value();
            return ResponseEntity.status(st).body(Map.of("error", "HTTP_" + st, "message", "Request could not be handled."));
        }
        log.error("Unhandled error", e);
        return ResponseEntity.status(500).body(Map.of("error", "INTERNAL", "message", "Something went wrong on our side."));
    }
}
