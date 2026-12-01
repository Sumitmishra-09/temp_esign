package com.hdb.simulator;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
final class WireResponses {
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter CREATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSS").withZone(INDIA);
    private static final DateTimeFormatter CALLBACK_TIME = DateTimeFormatter.ofPattern("HH:mm:ss':00:00:00'").withZone(INDIA);
    private static final DateTimeFormatter CALLBACK_EXPIRY = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss").withZone(INDIA);
    private final JsonMapper json;

    WireResponses(JsonMapper json) { this.json = json; }

    ObjectNode created(SigningDocument document) {
        ObjectNode root = json.createObjectNode();
        ObjectNode envelope = root.putObject("eStampLeegalityAPIResponse");
        header(envelope, document.request.source(), document.request.irn(), CREATE_TIME.format(document.created));
        ObjectNode body = envelope.putObject("messageBody");
        ObjectNode details = body.putObject("responseDetails");
        details.put("application_id", document.applicationId);
        details.put("status_code", "1");
        details.put("description", "Success");
        details.put("success", "true"); // The PDF uses a string here, intentionally.
        details.put("documentId", document.id);
        var invitations = details.putArray("invitation_detail");
        for (var invitation : document.invitations) {
            ObjectNode node = invitations.addObject();
            node.put("name", invitation.person().name());
            node.put("email", invitation.person().email());
            node.put("phone", invitation.person().phone());
            node.put("signUrl", invitation.url());
            node.put("active", true);
            node.put("expiryDate", DateTimeFormatter.ISO_INSTANT.format(document.expires));
        }
        body.put("responseStatus", "Ok");
        return root;
    }

    ObjectNode callback(SigningDocument document, Instant completed) {
        return documentDetails(document, new Requests.MessageHeader("ServiceBus", document.transactionId,
                CALLBACK_TIME.format(completed)), completed);
    }

    ObjectNode documentDetails(SigningDocument document, Requests.MessageHeader requestHeader, Instant now) {
        synchronized (document) {
            Requests.MessageHeader responseHeader = requestHeader != null ? requestHeader
                    : new Requests.MessageHeader("ServiceBus", document.transactionId,
                            CALLBACK_TIME.format(document.completedAt != null ? document.completedAt : now));
            return documentDetailsSnapshot(document, responseHeader, now);
        }
    }

    private ObjectNode documentDetailsSnapshot(SigningDocument document, Requests.MessageHeader responseHeader, Instant now) {
        ObjectNode root = json.createObjectNode();
        // This envelope occurs in both the original details response and Webhook Response.odt.
        ObjectNode envelope = root.putObject("leegalityGetDocumentDetailAPIResponse");
        header(envelope, responseHeader.source(), responseHeader.transactionId(), responseHeader.dateTimeStamp());
        ObjectNode body = envelope.putObject("messageBody");
        ObjectNode details = body.putObject("responseDetails");
        details.put("application_id", document.applicationId);
        details.put("documentid", document.id); // Lowercase 'i' in the supplied ODT.
        details.put("description", "Success");
        details.put("success", true); // Boolean in the ODT, unlike create.
        ObjectNode result = details.putObject("data");
        ObjectNode data = result.putObject("data");
        data.put("auditTrail", document.completed.get()
                ? Base64.getEncoder().encodeToString(DummyPdf.audit(document.id)) : "");
        data.put("documentId", document.id);
        data.put("irn", document.request.irn());
        if (document.request.folderId() == null || document.request.folderId().isEmpty()) data.putNull("folderId");
        else data.put("folderId", document.request.folderId());
        var requests = data.putArray("requests");
        for (var invitation : document.invitations) {
            ObjectNode node = requests.addObject();
            boolean signed = invitation.signed().get();
            boolean expired = !signed && !now.isBefore(document.expires);
            node.put("active", !expired);
            node.put("email", invitation.person().email());
            node.put("expired", expired);
            node.put("expiryDate", CALLBACK_EXPIRY.format(document.expires));
            node.put("name", invitation.person().name());
            node.put("phone", invitation.person().phone());
            node.put("rejected", false);
            node.put("signType", invitation.person().signType());
            node.put("signUrl", invitation.url());
            node.put("signed", signed);
        }
        data.putArray("files").add(Base64.getEncoder().encodeToString(document.request.pdf()));
        var signers = data.putArray("signers");
        for (var invitation : document.invitations) {
            if (!invitation.signed().get()) continue;
            // No verified identity metadata is available in a mock: synthetic values of the exact ODT types.
            ObjectNode signer = signers.addObject();
            signer.put("name", invitation.person().name());
            signer.put("pincode", "000000");
            signer.put("state", "Mock State");
            signer.put("title", "0000");
        }
        result.putArray("messages");
        result.put("status", 1);
        body.put("responseStatus", "ok");
        return root;
    }

    private void header(ObjectNode envelope, String source, String transaction, String timestamp) {
        ObjectNode node = envelope.putObject("messageHeader");
        node.put("source", source);
        node.put("transactionId", transaction);
        node.put("dateTimeStamp", timestamp);
    }
}
