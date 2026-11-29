package com.seatsurge.checkout;

import com.seatsurge.web.ApiFilterAttrs;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class CheckoutController {
    private final CheckoutService checkout;

    public CheckoutController(CheckoutService checkout) {
        this.checkout = checkout;
    }

    @PostMapping("/checkout")
    public Map<String, Object> pay(HttpServletRequest req,
                                   @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                   @RequestBody Map<String, Object> body) {
        Object h = body.get("holdId");
        return checkout.checkout(ApiFilterAttrs.uid(req), h == null ? null : h.toString(), key);
    }
}
