package com.hdb.simulator;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
final class TokenService {
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final KeyPair keys;
    private final JsonMapper json;
    private final Clock clock;

    TokenService(JsonMapper json, Clock clock) throws Exception {
        this.json = json;
        this.clock = clock;
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
    }

    Map<String, Object> issue(String authorization, JsonNode body) {
        validateBasic(authorization);
        String source = Requests.text(body.path("claimsSet"), "sourceCode");
        long issued = clock.instant().getEpochSecond();
        var claims = Map.of("sub", "sys:defaultApplication", "sourceCode", source,
                "aud", List.of("sys:defaultApplication", "uat"), "iss", "JWTIssuer",
                "iat", issued, "exp", issued + 3600);
        String unsigned = encode(Map.of("kid", "hdbsupport", "alg", "RS256")) + "." + encode(claims);
        try {
            var signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(keys.getPrivate());
            signature.update(unsigned.getBytes(StandardCharsets.US_ASCII));
            String token = unsigned + "." + URL_ENCODER.encodeToString(signature.sign());
            return Map.of("expiresIn", 3600, "tokenType", "Bearer", "accessToken", token);
        } catch (Exception e) {
            throw new IllegalStateException("Could not sign mock token", e);
        }
    }

    void verify(String authorization, String source) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw MockFailure.unauthorized("Authorization: Bearer <mock token> is required");
        }
        try {
            String[] parts = authorization.substring(7).trim().split("\\.", -1);
            if (parts.length != 3) throw new IllegalArgumentException();
            var signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(keys.getPublic());
            signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!signature.verify(Base64.getUrlDecoder().decode(parts[2]))) throw new IllegalArgumentException();
            JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(parts[1]));
            if (claims.path("exp").asLong() <= clock.instant().getEpochSecond()
                    || !source.equals(claims.path("sourceCode").asText())) throw new IllegalArgumentException();
        } catch (Exception e) {
            throw MockFailure.unauthorized("Mock token is invalid, expired, or belongs to a different sourceCode");
        }
    }

    private String encode(Object value) { return URL_ENCODER.encodeToString(json.writeValueAsBytes(value)); }

    private void validateBasic(String value) {
        if (value != null && value.regionMatches(true, 0, "Basic ", 0, 6)) {
            try {
                String decoded = new String(Base64.getDecoder().decode(value.substring(6).trim()), StandardCharsets.UTF_8);
                int split = decoded.indexOf(':');
                if (split > 0 && split < decoded.length() - 1) return;
            } catch (IllegalArgumentException ignored) { }
        }
        throw MockFailure.unauthorized("HTTP Basic credentials are required; any non-empty mock username/password is accepted");
    }
}
