package com.hdb.simulator;

import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Independent request/response API from section 3.3 of the v1.7 ODT. */
@RestController
@ConditionalOnProperty(name = "mock.document-details-enabled", havingValue = "true", matchIfMissing = true)
final class DocumentDetailsController {
    private final SigningService signing;
    private final WireResponses wire;
    private final Clock clock;
    private final TokenService tokens;
    private final MockSettings settings;

    DocumentDetailsController(SigningService signing, WireResponses wire, Clock clock, TokenService tokens, MockSettings settings) {
        this.signing = signing; this.wire = wire; this.clock = clock; this.tokens = tokens; this.settings = settings;
    }

    @PostMapping(value = "/Leegality_GetDocumentDetail/1.0/getDocumentDetail",
            consumes = "application/json", produces = "application/json")
    JsonNode details(@RequestHeader HttpHeaders headers, @RequestBody JsonNode body) {
        // Only Content-Type and this API key are listed for this endpoint in the ODT.
        // Do not impose create's Bearer/client_id/client_secret/sourceCode headers here.
        String key = headers.getFirst("x-Gateway-APIKey");
        if (key == null || key.isBlank()) throw MockFailure.unauthorized("Required header missing: x-Gateway-APIKey");
        if (settings.documentDetailsRequireBearer() && !headers.containsHeader(HttpHeaders.AUTHORIZATION)) {
            throw MockFailure.unauthorized("Authorization: Bearer <mock token> is required by configuration");
        }
        Requests.DocumentDetails request = Requests.documentDetails(body);
        var document = signing.findByDocumentId(request.documentId());
        if (settings.documentDetailsRequireBearer()) {
            tokens.verify(headers.getFirst(HttpHeaders.AUTHORIZATION), document.request.source());
        }
        return wire.documentDetails(document, request.header(), clock.instant());
    }
}
