package com.seatsurge.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Stateless sessions. The session id is signed with a secret shared by every instance, so ANY
 * instance can verify it without a lookup. Stopping an instance therefore never logs anyone out.
 * Token format: u-&lt;random&gt;.&lt;signature&gt;
 */
public final class SessionTokens {
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private final byte[] key;
    private final SecureRandom random = new SecureRandom();

    public SessionTokens(String secret) {
        this.key = secret.getBytes(StandardCharsets.UTF_8);
    }

    /** Creates a new signed token. The user id is the part before the dot. */
    public String create() {
        byte[] raw = new byte[9];
        random.nextBytes(raw);
        String id = "u-" + B64.encodeToString(raw);
        return id + "." + sign(id);
    }

    /** Returns the user id, or null if the token is missing, malformed or forged. */
    public String verify(String token) {
        if (token == null) return null;
        int dot = token.lastIndexOf('.');
        if (dot <= 0 || dot == token.length() - 1 || token.length() > 100) return null;
        String id = token.substring(0, dot);
        byte[] given = token.substring(dot + 1).getBytes(StandardCharsets.UTF_8);
        byte[] expected = sign(id).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(given, expected) ? id : null;
    }

    private String sign(String id) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] sig = mac.doFinal(id.getBytes(StandardCharsets.UTF_8));
            return B64.encodeToString(sig).substring(0, 22);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
