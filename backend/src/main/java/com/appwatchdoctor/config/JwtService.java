package com.appwatchdoctor.config;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Minimal HS256 JWT implementation (no external JWT dependency).
 */
@Component
public class JwtService {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private final byte[] secret;
    private final ObjectMapper mapper = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();

    public JwtService(AppProperties props) {
        String s = props.getJwtSecret();
        if (s == null || s.isBlank()) {
            s = loadOrCreateSecret(props.getDataDir());
        }
        this.secret = s.getBytes(StandardCharsets.UTF_8);
    }

    private String loadOrCreateSecret(String dataDir) {
        try {
            Path dir = Path.of(dataDir == null || dataDir.isBlank() ? "./data" : dataDir);
            Files.createDirectories(dir);
            Path f = dir.resolve("jwt.secret");
            if (Files.exists(f)) {
                String v = Files.readString(f).trim();
                if (!v.isBlank()) return v;
            }
            byte[] buf = new byte[48];
            random.nextBytes(buf);
            String v = Base64.getEncoder().encodeToString(buf);
            Files.writeString(f, v);
            try { Files.setPosixFilePermissions(f, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")); } catch (Exception ignore) {}
            return v;
        } catch (Exception e) {
            throw new IllegalStateException("cannot resolve jwt secret", e);
        }
    }

    public String issue(long userId, String username) {
        long now = System.currentTimeMillis() / 1000;
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "HS256");
        header.put("typ", "JWT");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", userId);
        payload.put("usr", username);
        payload.put("iat", now);
        payload.put("exp", now + 60L * 60 * 24 * 30);
        try {
            String h = B64.encodeToString(mapper.writeValueAsBytes(header));
            String p = B64.encodeToString(mapper.writeValueAsBytes(payload));
            String sig = sign(h + "." + p);
            return h + "." + p + "." + sig;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** @return userId, or null when invalid/expired */
    @SuppressWarnings("unchecked")
    public Long verify(String token) {
        if (token == null) return null;
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) return null;
            String expected = sign(parts[0] + "." + parts[1]);
            if (!constantTimeEquals(expected, parts[2])) return null;
            byte[] json = B64D.decode(parts[1]);
            Map<String, Object> payload = mapper.readValue(json, Map.class);
            Object exp = payload.get("exp");
            if (!(exp instanceof Number)) return null;
            if (((Number) exp).longValue() * 1000L < System.currentTimeMillis()) return null;
            Object sub = payload.get("sub");
            if (sub instanceof Number) return ((Number) sub).longValue();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Daily signed token for the public (no-login) waist-plan page: base64url("userId|yyyy-MM-dd").hmac */
    public String planToken(long userId, java.time.LocalDate date) {
        String payload = userId + "|" + date;
        try {
            return B64.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + sign(payload);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** @return [userId, epochDay] or null when invalid */
    public long[] verifyPlanToken(String token) {
        if (token == null) return null;
        try {
            String[] parts = token.trim().split("\\.");
            if (parts.length != 2) return null;
            String payload = new String(B64D.decode(parts[0]), StandardCharsets.UTF_8);
            if (!constantTimeEquals(sign(payload), parts[1])) return null;
            String[] kv = payload.split("\\|");
            if (kv.length != 2) return null;
            long userId = Long.parseLong(kv[0]);
            java.time.LocalDate d = java.time.LocalDate.parse(kv[1]);
            return new long[]{userId, d.toEpochDay()};
        } catch (Exception e) {
            return null;
        }
    }

    private String sign(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        return B64.encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int r = 0;
        for (int i = 0; i < a.length(); i++) r |= a.charAt(i) ^ b.charAt(i);
        return r == 0;
    }
}
