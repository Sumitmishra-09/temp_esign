package com.hdb.simulator;

import java.io.IOException;
import java.net.URI;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Contract-first OpenAPI keeps the documented string/boolean and envelope differences explicit. */
@RestController
final class ApiDocumentationController {
    private final ObjectNode template;
    private final MockSettings settings;
    private final Environment environment;

    ApiDocumentationController(JsonMapper json, MockSettings settings, Environment environment) throws IOException {
        this.settings = settings; this.environment = environment;
        try (var input = new ClassPathResource("openapi.json").getInputStream()) {
            template = (ObjectNode) json.readTree(input);
        }
    }

    @GetMapping(value = "/v3/api-docs", produces = "application/json")
    ResponseEntity<ObjectNode> document() {
        ObjectNode spec = template.deepCopy();
        spec.putArray("servers").addObject().put("url", settings.publicBaseUrl()).put("description", "Configured mock server");
        ObjectNode paths = (ObjectNode) spec.path("paths");
        ObjectNode create = (ObjectNode) paths.path("/Estamp_Leegality/1.0/eStampLeegality").path("post");
        ObjectNode example = (ObjectNode) create.at("/requestBody/content/application~1json/example");
        String receiverUrl = settings.publicBaseUrl() + "/mock/callback";
        example.put("webhookurl", receiverUrl);
        for (var invitee : example.path("estamp_request").path("invitees")) {
            ((ObjectNode) invitee.path("webhook")).put("success", receiverUrl).put("failure", receiverUrl);
        }
        create.put("description", settings.autoComplete()
                ? "Automatic signing is enabled: all invitees complete after " + settings.completionDelay()
                    + " even if the page is not opened."
                : "Manual signing is enabled: create returns signing links and sends no callback. Open each signUrl and click Complete mock signing.");
        create.put("description", create.path("description").asText() + (settings.callbackEnabled()
                ? " The callback is posted to webhookurl after all invitees complete."
                : " Outbound callbacks are disabled in this configuration; use Get Document Detail to fetch the result."));
        if (!environment.getProperty("mock.document-details-enabled", Boolean.class, true)) {
            paths.remove("/Leegality_GetDocumentDetail/1.0/getDocumentDetail");
        } else if (settings.documentDetailsRequireBearer()) {
            ((ObjectNode) paths.at("/" + escape("/Leegality_GetDocumentDetail/1.0/getDocumentDetail") + "/post/security/0"))
                    .putArray("BearerAuth");
        }
        if (!settings.callbackEnabled()) {
            create.remove("callbacks");
            ArrayNode required = (ArrayNode) spec.at("/components/schemas/CreateRequest/required");
            for (int i = required.size() - 1; i >= 0; i--) {
                if ("webhookurl".equals(required.path(i).asText())) required.remove(i);
            }
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(spec);
    }

    @GetMapping("/swagger-ui.html")
    ResponseEntity<Void> redirect() {
        return ResponseEntity.status(302).location(URI.create(settings.publicBaseUrl() + "/swagger-ui/index.html")).build();
    }

    @GetMapping(value = "/swagger-ui/index.html", produces = "text/html;charset=UTF-8")
    String ui() {
        return """
                <!doctype html><html lang="en"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1"><title>HDB eSign API documentation</title>
                <link rel="stylesheet" href="./swagger-ui.css">
                <style>body{margin:0;background:#fafafa}.intro{font:15px/1.6 system-ui;padding:16px 5%;background:#eef3f8;color:#17263a}</style>
                </head><body><div class="intro"><strong>HDB eSign mock</strong> — Use Authorize to set Basic credentials and gateway headers.
                Get a token, then set BearerAuth to its accessToken. Copy the documentId from Create into Get Document Detail.
                By default, open the returned signUrl and click Complete mock signing. The example callback goes to this Spring app's
                /mock/callback receiver; inspect received payloads under Mock callback receiver.</div><div id="swagger-ui"></div>
                <script src="./swagger-ui-bundle.js"></script><script>
                window.onload = function () {
                  window.ui = SwaggerUIBundle({url: '../v3/api-docs', dom_id: '#swagger-ui', deepLinking: true,
                    presets: [SwaggerUIBundle.presets.apis], layout: 'BaseLayout', validatorUrl: null,
                    docExpansion: 'none', persistAuthorization: false});
                };
                </script></body></html>
                """;
    }

    private String escape(String path) { return path.replace("~", "~0").replace("/", "~1"); }
}
