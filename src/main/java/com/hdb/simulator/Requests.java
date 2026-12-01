package com.hdb.simulator;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import tools.jackson.databind.JsonNode;

final class Requests {
    private Requests() { }

    record Invitee(String name, String email, String phone, String signType) { }
    record Create(String source, URI webhook, String fileName, byte[] pdf,
                  String irn, String folderId, int expiryDays, List<Invitee> invitees) { }
    record MessageHeader(String source, String transactionId, String dateTimeStamp) { }
    record DocumentDetails(String documentId, MessageHeader header) { }

    static Create create(JsonNode body) {
        return create(body, true);
    }

    static Create create(JsonNode body, boolean callbackEnabled) {
        String source = text(body, "source_system");
        text(body, "username");
        text(body, "password");
        URI webhook = null;
        boolean omittedWebhook = body.path("webhookurl").isMissingNode() || body.path("webhookurl").isNull()
                || (body.path("webhookurl").isString() && body.path("webhookurl").asText().isBlank());
        if (callbackEnabled || !omittedWebhook) {
            try {
                webhook = URI.create(text(body, "webhookurl"));
                if (!MockSettings.isHttpUrl(webhook) || webhook.getFragment() != null) throw new IllegalArgumentException();
            } catch (IllegalArgumentException e) {
                throw MockFailure.badRequest("webhookurl must be an absolute HTTP(S) callback URL");
            }
        }
        JsonNode request = body.path("estamp_request");
        JsonNode file = request.path("file");
        String name = text(file, "name");
        byte[] pdf;
        try {
            pdf = Base64.getDecoder().decode(text(file, "file").replaceAll("\\s", ""));
        } catch (IllegalArgumentException e) {
            throw MockFailure.badRequest("estamp_request.file.file must contain Base64 PDF data");
        }
        if (pdf.length < 5 || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            throw MockFailure.badRequest("estamp_request.file.file must decode to a PDF");
        }
        String irn = text(request, "irn");
        JsonNode days = request.path("expiryDays");
        if (!days.isIntegralNumber() || !days.canConvertToInt() || days.asInt() < 1 || days.asInt() > 3650) {
            throw MockFailure.badRequest("estamp_request.expiryDays must be an integer between 1 and 3650 in this mock");
        }
        JsonNode people = request.path("invitees");
        if (!people.isArray() || people.isEmpty()) throw MockFailure.badRequest("estamp_request.invitees must be a non-empty array");
        List<Invitee> invitees = new ArrayList<>();
        for (JsonNode person : people) {
            String signType = text(person.path("signatures").path(0), "type");
            invitees.add(new Invitee(text(person, "name"), string(person, "email"), string(person, "phone"), signType));
        }
        String folderId = request.path("folderId").isNull() ? null : string(request, "folderId");
        return new Create(source, webhook, name, pdf, irn, folderId, days.asInt(), List.copyOf(invitees));
    }

    static DocumentDetails documentDetails(JsonNode body) {
        if (body.has("leegalityGetDocumentDetailAPIRequest")) {
            if (body.has("documentid") || body.has("source_system") || body.has("username") || body.has("password")) {
                throw MockFailure.badRequest("Use either the wrapped Get Document Detail example or the flat field-table request, not both");
            }
            JsonNode envelope = body.path("leegalityGetDocumentDetailAPIRequest");
            JsonNode header = envelope.path("messageHeader");
            return new DocumentDetails(text(envelope.path("messageBody"), "documentid"),
                    new MessageHeader(text(header, "source"), text(header, "transactionId"), text(header, "dateTimeStamp")));
        }
        // The same ODT's input table conflicts with its concrete wrapped example.
        // Accept the four table fields as a compatibility input, with the same example response envelope.
        text(body, "source_system");
        text(body, "username");
        text(body, "password");
        return new DocumentDetails(text(body, "documentid"), null);
    }

    static String text(JsonNode node, String key) {
        String value = string(node, key);
        if (value.isBlank()) throw MockFailure.badRequest(key + " must be a non-empty string");
        return value;
    }

    static String string(JsonNode node, String key) {
        if (!node.path(key).isString()) throw MockFailure.badRequest(key + " must be a string");
        return node.path(key).asText();
    }
}
