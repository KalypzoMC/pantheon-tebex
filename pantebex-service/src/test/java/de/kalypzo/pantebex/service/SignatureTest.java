package de.kalypzo.pantebex.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class SignatureTest {
    private static final byte[] SECRET = "secret".getBytes(StandardCharsets.UTF_8);

    private static String sign(byte[] secret, byte[] body) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(hash.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void validSignatureMatches() throws Exception {
        byte[] body = "{\"type\":\"payment.completed\"}".getBytes(StandardCharsets.UTF_8);
        String header = sign(SECRET, body);
        assertThat(Signature.valid(SECRET, body, header)).isTrue();
        assertThat(Signature.valid(SECRET, body, header.toUpperCase())).isTrue();
        assertThat(Signature.valid(SECRET, body, null)).isFalse();
        byte[] changed = body.clone();
        changed[3] ^= 1;
        assertThat(Signature.valid(SECRET, changed, header)).isFalse();
        assertThat(Signature.valid("other".getBytes(StandardCharsets.UTF_8), body, header)).isFalse();
    }
}
