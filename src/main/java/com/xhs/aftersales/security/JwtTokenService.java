package com.xhs.aftersales.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xhs.aftersales.config.AfterSalesProperties;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class JwtTokenService {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private final AfterSalesProperties properties;
    private final ObjectMapper objectMapper;

    public JwtTokenService(AfterSalesProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public record JwtPrincipal(Long userId, String role) {}

    public String issueToken(Long userId, String role) {
        if (!"USER".equals(role) && !"SUPERVISOR".equals(role)) {
            throw new IllegalArgumentException("Unsupported role: " + role + " (expected USER or SUPERVISOR)");
        }
        try {
            String headerJson = objectMapper.writeValueAsString(Map.of("alg", "HS256", "typ", "JWT"));
            long now = Instant.now().getEpochSecond();
            long exp = now + properties.getSecurity().getJwtExpireSeconds();

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("sub", String.valueOf(userId));
            payload.put("role", role);
            payload.put("iat", now);
            payload.put("exp", exp);
            String payloadJson = objectMapper.writeValueAsString(payload);

            String encodedHeader = base64UrlEncode(headerJson.getBytes(StandardCharsets.UTF_8));
            String encodedPayload = base64UrlEncode(payloadJson.getBytes(StandardCharsets.UTF_8));
            String signingInput = encodedHeader + "." + encodedPayload;
            String signature = base64UrlEncode(hmacSha256(signingInput));
            return signingInput + "." + signature;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to issue JWT token", e);
        }
    }

    public JwtPrincipal parseAndVerify(String token) {
        if (token == null || token.isBlank()) {
            throw new UnauthorizedException("缺少认证 Token");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            throw new UnauthorizedException("JWT 格式非法");
        }
        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput);
            byte[] actualSig = Base64.getUrlDecoder().decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                throw new UnauthorizedException("JWT 签名校验失败");
            }
            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Map<String, Object> claims = objectMapper.readValue(payloadJson, new TypeReference<>() {});
            long exp = ((Number) claims.get("exp")).longValue();
            if (Instant.now().getEpochSecond() > exp) {
                throw new UnauthorizedException("JWT 已过期，请重新登录");
            }
            Long userId = Long.parseLong(String.valueOf(claims.get("sub")));
            String role = String.valueOf(claims.get("role"));
            return new JwtPrincipal(userId, role);
        } catch (UnauthorizedException ex) {
            throw ex;
        } catch (Exception e) {
            throw new UnauthorizedException("JWT 解析失败");
        }
    }

    private byte[] hmacSha256(String data) throws Exception {
        Mac mac = Mac.getInstance(HMAC_SHA256);
        SecretKeySpec keySpec = new SecretKeySpec(
                properties.getSecurity().getJwtSecret().getBytes(StandardCharsets.UTF_8),
                HMAC_SHA256
        );
        mac.init(keySpec);
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    private String base64UrlEncode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
