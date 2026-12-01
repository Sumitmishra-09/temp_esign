package com.hdb.simulator;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Local stand-in for the application's callback receiver, hosted inside this Spring process. */
@RestController
final class MockCallbackController {
    private static final Logger LOG = LoggerFactory.getLogger(MockCallbackController.class);
    record Receipt(String documentId, String applicationId, String irn, int deliveries,
                   String firstReceivedAt, String lastReceivedAt) { }
    record Inbox(int totalDocuments, int totalDeliveries, List<Receipt> callbacks) { }
    private record ReceivedCallback(Receipt receipt, JsonNode payload) { }

    private final Map<String, ReceivedCallback> received = new ConcurrentHashMap<>();
    private final Clock clock;

    MockCallbackController(Clock clock) { this.clock = clock; }

    @PostMapping(value = "/mock/callback", consumes = "application/json")
    ResponseEntity<Void> receive(@RequestBody JsonNode payload) {
        JsonNode details = payload.at("/leegalityGetDocumentDetailAPIResponse/messageBody/responseDetails");
        String documentId = Requests.text(details, "documentid");
        String applicationId = Requests.text(details, "application_id");
        JsonNode data = details.path("data").path("data");
        if (!documentId.equals(Requests.text(data, "documentId"))) {
            throw MockFailure.badRequest("Callback documentid must match data.data.documentId");
        }
        String irn = Requests.text(data, "irn");
        String now = clock.instant().toString();
        JsonNode copy = payload.deepCopy();
        ReceivedCallback stored = received.compute(documentId, (id, previous) -> new ReceivedCallback(
                new Receipt(id, applicationId, irn, previous == null ? 1 : previous.receipt().deliveries() + 1,
                        previous == null ? now : previous.receipt().firstReceivedAt(), now), copy));
        LOG.info("Built-in callback receiver accepted documentId={} deliveries={}", documentId, stored.receipt().deliveries());
        return ResponseEntity.noContent().build();
    }

    @GetMapping(value = "/mock/callbacks", produces = "application/json")
    ResponseEntity<Inbox> inbox() {
        List<Receipt> callbacks = received.values().stream().map(ReceivedCallback::receipt)
                .sorted(Comparator.comparing((Receipt receipt) -> Instant.parse(receipt.lastReceivedAt()))
                        .thenComparing(Receipt::documentId).reversed()).toList();
        int totalDeliveries = callbacks.stream().mapToInt(Receipt::deliveries).sum();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Inbox(callbacks.size(), totalDeliveries, callbacks));
    }

    @GetMapping(value = "/mock/callbacks/{documentId}", produces = "application/json")
    ResponseEntity<JsonNode> payload(@PathVariable String documentId) {
        ReceivedCallback callback = received.get(documentId);
        if (callback == null) throw new MockFailure(HttpStatus.NOT_FOUND, "No callback received for this documentId");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(callback.payload().deepCopy());
    }
}
