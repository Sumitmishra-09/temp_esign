package com.hdb.simulator;

import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
final class ProviderController {
    private final TokenService tokens;
    private final SigningService signing;
    private final WireResponses wire;
    private final MockSettings settings;

    ProviderController(TokenService tokens, SigningService signing, WireResponses wire, MockSettings settings) {
        this.tokens = tokens; this.signing = signing; this.wire = wire; this.settings = settings;
    }

    @PostMapping(value = "/gateway/security/getJsonWebToken", consumes = "application/json", produces = "application/json")
    Map<String, Object> token(@RequestHeader HttpHeaders headers, @RequestBody JsonNode body) {
        return tokens.issue(headers.getFirst(HttpHeaders.AUTHORIZATION), body);
    }

    @PostMapping(value = "/Estamp_Leegality/1.0/eStampLeegality", consumes = "application/json", produces = "application/json")
    JsonNode create(@RequestHeader HttpHeaders headers, @RequestBody JsonNode body) {
        for (String name : new String[]{"x-Gateway-APIKey", "client_id", "client_secret", "sourceCode"}) {
            if (headers.getFirst(name) == null || headers.getFirst(name).isBlank()) {
                throw MockFailure.unauthorized("Required header missing: " + name);
            }
        }
        String source = headers.getFirst("sourceCode");
        tokens.verify(headers.getFirst(HttpHeaders.AUTHORIZATION), source);
        Requests.Create request = Requests.create(body, settings.callbackEnabled());
        if (!request.source().equals(source)) throw MockFailure.badRequest("source_system must match the sourceCode header and token");
        return wire.created(signing.create(request));
    }
}
