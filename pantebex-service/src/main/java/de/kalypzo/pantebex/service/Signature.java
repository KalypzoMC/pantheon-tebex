package de.kalypzo.pantebex.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;

/** Tebex webhook signature: {@code hex(HMAC-SHA256(secret, hex(SHA-256(rawBody))))}. */
public final class Signature {
    private Signature() {}

    public static boolean valid(byte[] secret, byte[] rawBody, @Nullable String header) {
        if (header == null) {
            return false;
        }
        try {
            byte[] bodyHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(rawBody))
                    .getBytes(StandardCharsets.US_ASCII);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] expected = HexFormat.of().formatHex(mac.doFinal(bodyHash)).getBytes(StandardCharsets.US_ASCII);
            byte[] given = header.trim().toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
            return MessageDigest.isEqual(expected, given);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
