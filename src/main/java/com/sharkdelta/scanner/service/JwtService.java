package com.sharkdelta.scanner.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharkdelta.scanner.config.ScannerProperties;
import com.sharkdelta.scanner.entity.BotUser;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stateless HS256 JWT token service with constant-time signature verification
 * and logout revocation support.
 */
@Service
public class JwtService {

    private static final String HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";

    private final ObjectMapper objectMapper;
    private final byte[] secretBytes;
    private final long expirationSeconds;
    private final Set<String> revokedTokens = ConcurrentHashMap.newKeySet();

    public JwtService(ObjectMapper objectMapper, ScannerProperties properties) {
        this.objectMapper = objectMapper;
        var botCfg = properties.tradingBot();
        String secret = (botCfg != null && botCfg.jwtSecret() != null && botCfg.jwtSecret().length() >= 32)
                ? botCfg.jwtSecret()
                : "ArbiPulse-2026-Super-Secure-HMAC-SHA256-Signing-Key-Change-In-Prod!";
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        this.expirationSeconds = (botCfg != null && botCfg.jwtExpirationSeconds() > 0)
                ? botCfg.jwtExpirationSeconds()
                : 86400L;
    }

    public record JwtClaims(String username, String role, long expEpochSec) {}

    public String generateToken(BotUser user) {
        try {
            long nowSec = System.currentTimeMillis() / 1000L;
            long expSec = nowSec + expirationSeconds;
            String header = b64Url(HEADER_JSON.getBytes(StandardCharsets.UTF_8));
            Map<String, Object> payloadMap = Map.of(
                    "sub", user.getUsername(),
                    "email", user.getEmail(),
                    "mobile", user.getMobileNumber(),
                    "role", user.getRole(),
                    "iat", nowSec,
                    "exp", expSec
            );
            String payload = b64Url(objectMapper.writeValueAsBytes(payloadMap));
            String signingInput = header + "." + payload;
            String signature = b64Url(hmacSha256(signingInput));
            return signingInput + "." + signature;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to generate JWT", e);
        }
    }

    public JwtClaims validateAndParse(String token) {
        if (token == null || token.isBlank() || revokedTokens.contains(token)) {
            return null;
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return null;
        }
        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput);
            byte[] actualSig = Base64.getUrlDecoder().decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                return null;
            }
            byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode claims = objectMapper.readTree(payloadBytes);
            long exp = claims.path("exp").asLong(0L);
            long nowSec = System.currentTimeMillis() / 1000L;
            if (exp <= nowSec) {
                return null;
            }
            String sub = claims.path("sub").asText("");
            String role = claims.path("role").asText("OPERATOR");
            if (sub.isBlank()) {
                return null;
            }
            return new JwtClaims(sub, role, exp);
        } catch (Exception e) {
            return null;
        }
    }

    public void revokeToken(String token) {
        if (token != null && !token.isBlank()) {
            revokedTokens.add(token);
        }
    }

    public long getExpirationSeconds() {
        return expirationSeconds;
    }

    private byte[] hmacSha256(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secretBytes, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    private static String b64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
