package com.hdb.simulator;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContractTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private ConfigurableApplicationContext context;
    private MockMvc mvc;
    private RecordingTransport transport;
    private TestClock clock;
    private SigningService signing;
    private String token;

    @BeforeAll void start() {
        SpringApplication application = new SpringApplication(EsignApplication.class, TestBeans.class);
        application.setApplicationContextFactory(type -> {
            var web = new GenericWebApplicationContext();
            web.setServletContext(new MockServletContext());
            return web;
        });
        context = application.run("--mock.auto-complete=false", "--mock.callback-retry-delay=20ms",
                "--spring.main.banner-mode=off", "--logging.level.root=WARN");
        mvc = MockMvcBuilders.webAppContextSetup((GenericWebApplicationContext) context).build();
        transport = context.getBean(RecordingTransport.class);
        clock = context.getBean(TestClock.class);
        signing = context.getBean(SigningService.class);
    }

    @BeforeEach void reset() throws Exception {
        transport.deliveries.clear(); transport.responses.clear();
        transport.responseGate = null;
        transport.callbackReceiver = null;
        clock.current.set(Instant.parse("2026-12-01T08:00:00Z"));
        token = read(issueToken()).path("accessToken").asText();
    }

    @AfterAll void stop() { if (context != null) context.close(); }

    @Test void tokenMatchesPdfContractAndContainsExpiringRs256Claims() throws Exception {
        var response = issueToken();
        assertEquals(200, response.getStatus());
        JsonNode body = read(response);
        assertShape(fixture("token-response.json"), body, "$");
        assertEquals(3600, body.path("expiresIn").asInt());
        assertEquals("Bearer", body.path("tokenType").asText());
        String[] jwt = body.path("accessToken").asText().split("\\.");
        assertEquals(3, jwt.length);
        JsonNode header = json.readTree(Base64.getUrlDecoder().decode(jwt[0]));
        JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(jwt[1]));
        assertEquals("RS256", header.path("alg").asText());
        assertEquals("hdbsupport", header.path("kid").asText());
        assertEquals("Payout", claims.path("sourceCode").asText());
        assertEquals("JWTIssuer", claims.path("iss").asText());
        assertEquals("sys:defaultApplication", claims.path("sub").asText());
        assertEquals(List.of("sys:defaultApplication", "uat"), json.convertValue(claims.path("aud"), List.class));
        assertEquals(3600, claims.path("exp").asLong() - claims.path("iat").asLong());
    }

    @Test void tokenRequiresBasicAndExactClaimsSetShape() throws Exception {
        var withoutBasic = mvc.perform(post("/gateway/security/getJsonWebToken").contentType("application/json")
                .content("{\"claimsSet\":{\"sourceCode\":\"Payout\"}}"));
        assertEquals(401, withoutBasic.andReturn().getResponse().getStatus());
        var wrongBody = mvc.perform(post("/gateway/security/getJsonWebToken").contentType("application/json")
                .header("Authorization", basic()).content("{\"sourceCode\":\"Payout\"}"));
        assertEquals(400, wrongBody.andReturn().getResponse().getStatus());
    }

    @Test void createUsesExactPdfEnvelopeTypesAndCapitalization() throws Exception {
        var response = create(request());
        assertEquals(200, response.getStatus());
        JsonNode body = read(response);
        assertShape(fixture("create-response.json"), body, "$");
        JsonNode envelope = body.path("eStampLeegalityAPIResponse");
        JsonNode details = details(body);
        assertEquals("true", details.path("success").asText());
        assertEquals("1", details.path("status_code").asText());
        assertEquals("Success", details.path("description").asText());
        assertEquals("Ok", envelope.path("messageBody").path("responseStatus").asText());
        assertEquals("MOCK-APPLICATION-001", envelope.path("messageHeader").path("transactionId").asText());
        assertEquals("2026-12-01T13:30:00.0000", envelope.path("messageHeader").path("dateTimeStamp").asText());
        assertEquals("2026-12-02T18:29:59Z", details.path("invitation_detail").path(0).path("expiryDate").asText());
        assertTrue(details.path("application_id").asText().matches("[0-9]{21}"));
        assertTrue(signUrl(body).startsWith("http://localhost:9091/sign/"));
        assertNull(transport.deliveries.poll(), "Manual mode must not deliver at create time");
    }

    @Test void callbackMatchesNewOdtAndCorrelatesWithCreate() throws Exception {
        ObjectNode request = request();
        JsonNode created = read(create(request));
        sign(created);
        Delivery delivery = nextDelivery();
        assertEquals(URI.create("http://localhost:9091/mock/callback"), delivery.target());
        JsonNode callback = json.readTree(delivery.body());
        assertShape(fixture("callback-response.json"), callback, "$");
        JsonNode envelope = callback.path("leegalityGetDocumentDetailAPIResponse");
        JsonNode details = envelope.path("messageBody").path("responseDetails");
        JsonNode data = details.path("data").path("data");
        assertTrue(details.path("success").asBoolean());
        assertEquals("ok", envelope.path("messageBody").path("responseStatus").asText());
        assertEquals("ServiceBus", envelope.path("messageHeader").path("source").asText());
        assertEquals("13:30:00:00:00:00", envelope.path("messageHeader").path("dateTimeStamp").asText());
        assertEquals(details(created).path("documentId"), details.path("documentid"));
        assertEquals(details.path("documentid"), data.path("documentId"));
        assertEquals(details(created).path("application_id"), details.path("application_id"));
        assertEquals("MOCK-APPLICATION-001", data.path("irn").asText());
        assertEquals(1, details.path("data").path("status").asInt());
        assertTrue(details.path("data").path("messages").isEmpty());
        assertTrue(data.path("folderId").isNull());
        assertTrue(data.path("requests").isArray());
        JsonNode invitation = data.path("requests").path(0);
        assertTrue(invitation.path("active").asBoolean());
        assertTrue(invitation.path("signed").asBoolean());
        assertFalse(invitation.path("expired").asBoolean());
        assertFalse(invitation.path("rejected").asBoolean());
        assertEquals(signUrl(created), invitation.path("signUrl").asText());
        assertEquals("02-12-2026 23:59:59", invitation.path("expiryDate").asText());
        assertEquals("AADHAAR", invitation.path("signType").asText());
        assertEquals(request.path("estamp_request").path("file").path("file"), data.path("files").path(0));
        String audit = new String(Base64.getDecoder().decode(data.path("auditTrail").asText()), StandardCharsets.US_ASCII);
        assertTrue(audit.startsWith("%PDF-1.4"));
        assertTrue(audit.contains("MOCK ESIGN - TEST ONLY"));
        assertEquals("000000", data.path("signers").path(0).path("pincode").asText());
        assertEquals(1, data.path("signers").size(), "Mock assumption: one signer per invitee, not the sample's 13 repeated entries");
        await(() -> document(created).callbackState().startsWith("Delivered"));
    }

    @Test void dummyPageEscapesInputAndDownloadReturnsSubmittedPdf() throws Exception {
        ObjectNode request = request();
        ((ObjectNode) request.path("estamp_request").path("invitees").path(0)).put("name", "<script>alert(1)</script>");
        JsonNode created = read(create(request));
        String path = URI.create(signUrl(created)).getPath();
        var page = mvc.perform(get(path)).andReturn().getResponse();
        assertEquals(200, page.getStatus());
        assertTrue(page.getContentAsString().contains("&lt;script&gt;"));
        assertFalse(page.getContentAsString().contains("<script>"));
        assertTrue(page.getContentAsString().contains("Complete mock signing"));
        var download = mvc.perform(get(path + "/document")).andReturn().getResponse();
        assertEquals(200, download.getStatus());
        assertEquals("application/pdf", download.getContentType());
        assertArrayEquals(Files.readAllBytes(Path.of("examples/sample-agreement.pdf")), download.getContentAsByteArray());
    }

    @Test void repeatedSigningDoesNotEmitAnotherCallback() throws Exception {
        JsonNode created = read(create(request()));
        sign(created); nextDelivery();
        await(() -> document(created).callbackState().startsWith("Delivered"));
        sign(created); sign(created);
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test void allInviteesMustSignInManualMode() throws Exception {
        ObjectNode request = request();
        var people = (tools.jackson.databind.node.ArrayNode) request.path("estamp_request").path("invitees");
        ObjectNode second = ((ObjectNode) people.path(0)).deepCopy();
        second.put("name", "Second Signer").put("email", "second@example.test");
        people.add(second);
        JsonNode created = read(create(request));
        sign(created);
        JsonNode partial = monitored(created);
        assertEquals("PARTIALLY_SIGNED", partial.path("status").asText());
        assertEquals(2, partial.path("inviteeCount").asInt());
        assertEquals(1, partial.path("signedInviteeCount").asInt());
        assertEquals("WAITING_FOR_ESIGN", partial.path("callback").path("status").asText());
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
        String secondUrl = details(created).path("invitation_detail").path(1).path("signUrl").asText();
        assertEquals(303, mvc.perform(post(URI.create(secondUrl).getPath())).andReturn().getResponse().getStatus());
        JsonNode payload = json.readTree(nextDelivery().body());
        assertEquals(2, payload.at("/leegalityGetDocumentDetailAPIResponse/messageBody/responseDetails/data/data/requests").size());
        final JsonNode result = created;
        await(() -> document(result).callbackState().startsWith("Delivered"));
    }

    @Test void retriesPreservePayloadAndStopAfterSuccessfulAcknowledgement() throws Exception {
        transport.responses.add(503); transport.responses.add(204);
        JsonNode created = read(create(request()));
        sign(created);
        Delivery first = nextDelivery();
        Delivery second = nextDelivery();
        assertEquals(first, second, "Retries must preserve the same identifiers and payload");
        await(() -> document(created).callbackState().startsWith("Delivered"));
        JsonNode completed = monitored(created);
        assertEquals("CALLBACK_ACKNOWLEDGED", completed.path("status").asText());
        assertEquals("ESIGNED", completed.path("signingStatus").asText());
        assertEquals(2, completed.path("callback").path("attempts").asInt());
        assertEquals(204, completed.path("callback").path("lastHttpStatus").asInt());
        assertEquals(clock.instant().toString(), completed.path("callback").path("acknowledgedAt").asText());
        assertTrue(completed.path("callback").path("lastError").isNull());
        assertTrue(completed.path("callback").path("nextAttemptAt").isNull());
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test void callbackExceptionsAreRetriedAndExhaustionIsVisible() throws Exception {
        transport.responses.add(-1); transport.responses.add(500); transport.responses.add(503);
        JsonNode created = read(create(request()));
        sign(created);
        nextDelivery(); nextDelivery(); nextDelivery();
        await(() -> document(created).callbackState().startsWith("Failed after 3 attempts"));
        JsonNode failed = monitored(created);
        assertEquals("CALLBACK_FAILED", failed.path("status").asText());
        assertEquals("ESIGNED", failed.path("signingStatus").asText());
        assertEquals(3, failed.path("callback").path("attempts").asInt());
        assertEquals(503, failed.path("callback").path("lastHttpStatus").asInt());
        assertEquals("HTTP 503", failed.path("callback").path("lastError").asText());
        assertTrue(failed.path("callback").path("acknowledgedAt").isNull());
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test void usesTopLevelWebhookAndDoesNotFollowInviteeWebhookFields() throws Exception {
        transport.callbackReceiver = mvc;
        ObjectNode request = request();
        ((ObjectNode) request.path("estamp_request").path("invitees").path(0).path("webhook"))
                .put("success", "httpscc://unused.example.test/callback");
        request.put("webhookurl", "http://localhost:7777/my-application/events?test=1");
        JsonNode created = read(create(request));
        sign(created);
        assertEquals(URI.create("http://localhost:7777/my-application/events?test=1"), nextDelivery().target());
        await(() -> document(created).callbackState().startsWith("Delivered"));
        assertEquals(404, mvc.perform(get("/mock/callbacks/" + document(created).id)).andReturn().getResponse().getStatus());
    }

    @Test void builtInReceiverStoresLatestPayloadAndCountsDeliveriesWithoutSigning() throws Exception {
        JsonNode created = read(create(request()));
        String id = document(created).id;
        ObjectNode payload = (ObjectNode) read(fetchDetails(detailsRequest(created)));
        String firstReceivedAt = clock.instant().toString();
        var first = mvc.perform(post("/mock/callback").contentType("application/json")
                .content(json.writeValueAsString(payload))).andReturn().getResponse();
        assertEquals(204, first.getStatus());
        assertEquals(0, first.getContentAsByteArray().length);
        clock.current.set(clock.instant().plusSeconds(5));
        ((ObjectNode) payload.at("/leegalityGetDocumentDetailAPIResponse/messageHeader")).put("transactionId", "second-delivery");
        assertEquals(204, mvc.perform(post("/mock/callback").contentType("application/json")
                .content(json.writeValueAsString(payload))).andReturn().getResponse().getStatus());
        var stored = mvc.perform(get("/mock/callbacks/" + id)).andReturn().getResponse();
        assertEquals(200, stored.getStatus());
        assertEquals("no-store", stored.getHeader("Cache-Control"));
        assertEquals(payload, read(stored));
        var inbox = mvc.perform(get("/mock/callbacks")).andReturn().getResponse();
        assertEquals(200, inbox.getStatus());
        assertEquals("no-store", inbox.getHeader("Cache-Control"));
        JsonNode receipt = read(inbox).path("callbacks").path(0);
        assertEquals(id, receipt.path("documentId").asText());
        assertEquals(2, receipt.path("deliveries").asInt());
        assertEquals(firstReceivedAt, receipt.path("firstReceivedAt").asText());
        assertEquals(clock.instant().toString(), receipt.path("lastReceivedAt").asText());
        assertFalse(receipt.has("files"));
        assertSchema(read(mvc.perform(get("/v3/api-docs")).andReturn().getResponse())
                .at("/components/schemas/CallbackInbox"), read(inbox), "inbox");
        assertEquals("PENDING_ESIGN", monitored(created).path("status").asText());
        assertEquals("WAITING_FOR_ESIGN", monitored(created).path("callback").path("status").asText());
        assertNull(transport.deliveries.poll());
    }

    @Test void builtInReceiverRejectsMalformedAndMismatchedPayloadsAndUnknownLookup() throws Exception {
        for (String body : List.of("{}", "null", "{broken")) {
            assertEquals(400, mvc.perform(post("/mock/callback").contentType("application/json").content(body))
                    .andReturn().getResponse().getStatus());
        }
        ObjectNode payload = (ObjectNode) fixture("callback-response.json");
        ((ObjectNode) payload.at("/leegalityGetDocumentDetailAPIResponse/messageBody/responseDetails"))
                .put("documentid", "mismatched-id");
        assertEquals(400, mvc.perform(post("/mock/callback").contentType("application/json")
                .content(json.writeValueAsString(payload))).andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get("/mock/callbacks/unknown-document")).andReturn().getResponse().getStatus());
    }

    @Test void createRejectsExpiredOrTamperedTokensAndMissingHeaders() throws Exception {
        String valid = token;
        token = token.substring(0, token.lastIndexOf('.') + 1) + "invalid-signature";
        assertEquals(401, create(request()).getStatus());
        token = valid;
        clock.current.set(clock.instant().plusSeconds(3600));
        assertEquals(401, create(request()).getStatus());
        clock.current.set(Instant.parse("2026-12-01T08:00:00Z"));
        var missing = mvc.perform(post("/Estamp_Leegality/1.0/eStampLeegality").contentType("application/json")
                .header("Authorization", "Bearer " + token).content(json.writeValueAsString(request())));
        assertEquals(401, missing.andReturn().getResponse().getStatus());
    }

    @Test void createRejectsSourceMismatch() throws Exception {
        ObjectNode request = request(); request.put("source_system", "Other");
        assertEquals(400, create(request).getStatus());
        assertThrows(MockFailure.class, () -> context.getBean(TokenService.class).verify("Bearer " + token, "Other"));
    }

    @Test void invalidJsonAndInvalidPdfHaveExplicitMockErrors() throws Exception {
        var invalidJson = mvc.perform(authenticated().content("{broken"));
        assertEquals(400, invalidJson.andReturn().getResponse().getStatus());
        ObjectNode request = request();
        ((ObjectNode) request.path("estamp_request").path("file")).put("file", "not base64");
        var response = create(request);
        assertEquals(400, response.getStatus());
        assertTrue(read(response).has("mockError"));
    }

    @Test void invalidTopLevelCallbackSchemeIsRejected() throws Exception {
        ObjectNode request = request(); request.put("webhookurl", "httpscc://example.test/events");
        assertEquals(400, create(request).getStatus());
    }

    @Test void expiredSigningDoesNotSendSuccessCallback() throws Exception {
        JsonNode created = read(create(request()));
        clock.current.set(document(created).expires);
        assertEquals(410, mvc.perform(post(URI.create(signUrl(created)).getPath())).andReturn().getResponse().getStatus());
        assertNull(transport.deliveries.poll());
    }

    @Test void unknownSigningLinkReturns404() throws Exception {
        assertEquals(404, mvc.perform(get("/sign/not-found")).andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(post("/sign/not-found")).andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get("/sign/not-found/document")).andReturn().getResponse().getStatus());
    }

    @Test void getDocumentDetailsMatchesOdtExampleAndEchoesRequestHeader() throws Exception {
        JsonNode created = read(create(request()));
        sign(created);
        JsonNode callback = json.readTree(nextDelivery().body());
        await(() -> document(created).callbackState().startsWith("Delivered"));
        ObjectNode request = detailsRequest(created);
        var response = fetchDetails(request);
        assertEquals(200, response.getStatus());
        JsonNode body = read(response);
        assertShape(fixture("document-details-response.json"), body, "$");
        assertEquals(request.at("/leegalityGetDocumentDetailAPIRequest/messageHeader"),
                body.at("/leegalityGetDocumentDetailAPIResponse/messageHeader"));
        assertEquals(callback.at("/leegalityGetDocumentDetailAPIResponse/messageBody"),
                body.at("/leegalityGetDocumentDetailAPIResponse/messageBody"));
        assertTrue(detailsData(body).path("requests").path(0).path("signed").asBoolean());
        assertTrue(body.at("/leegalityGetDocumentDetailAPIResponse/messageBody/responseDetails/success").isBoolean());
        assertFalse(body.at("/leegalityGetDocumentDetailAPIResponse/messageBody/responseDetails").has("status_code"));
        assertEquals("ok", body.at("/leegalityGetDocumentDetailAPIResponse/messageBody/responseStatus").asText());
        assertEquals(body, read(fetchDetails(request)), "Repeated reads must return the same state");
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS), "Polling must not send a callback");
    }

    @Test void getDocumentDetailsBeforeSigningReportsPendingWithoutCompletingOrCallingWebhook() throws Exception {
        JsonNode created = read(create(request()));
        JsonNode data = detailsData(read(fetchDetails(detailsRequest(created))));
        assertFalse(data.path("requests").path(0).path("signed").asBoolean());
        assertTrue(data.path("requests").path(0).path("active").asBoolean());
        assertFalse(data.path("requests").path(0).path("expired").asBoolean());
        assertEquals("", data.path("auditTrail").asText());
        assertTrue(data.path("signers").isEmpty());
        assertEquals(details(created).path("documentId"), data.path("documentId"));
        assertEquals("MOCK-APPLICATION-001", data.path("irn").asText());
        assertFalse(document(created).completed.get());
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test void getDocumentDetailsTracksPartialSigningAndIndependentDocuments() throws Exception {
        ObjectNode request = request();
        var people = (tools.jackson.databind.node.ArrayNode) request.path("estamp_request").path("invitees");
        ObjectNode second = ((ObjectNode) people.path(0)).deepCopy();
        second.put("name", "Second Signer"); people.add(second);
        JsonNode created = read(create(request));
        JsonNode other = read(create(request()));
        sign(created);
        JsonNode data = detailsData(read(fetchDetails(detailsRequest(created))));
        assertEquals(2, data.path("requests").size());
        assertTrue(data.path("requests").path(0).path("signed").asBoolean());
        assertFalse(data.path("requests").path(1).path("signed").asBoolean());
        assertEquals(1, data.path("signers").size());
        assertEquals("", data.path("auditTrail").asText());
        assertFalse(detailsData(read(fetchDetails(detailsRequest(other)))).path("requests").path(0).path("signed").asBoolean());
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test void getDocumentDetailsReportsExpiryForUnsignedInvitees() throws Exception {
        JsonNode created = read(create(request()));
        clock.current.set(document(created).expires);
        var response = fetchDetails(detailsRequest(created));
        assertEquals(200, response.getStatus(), "An expired document is still retrievable");
        JsonNode invitation = detailsData(read(response)).path("requests").path(0);
        assertFalse(invitation.path("signed").asBoolean());
        assertFalse(invitation.path("active").asBoolean());
        assertTrue(invitation.path("expired").asBoolean());
        assertEquals("EXPIRED", monitored(created).path("status").asText());
        assertNull(transport.deliveries.poll());
    }

    @Test void getDocumentDetailsWorksEvenWhenCallbackDeliveryHasFailed() throws Exception {
        transport.responses.add(500); transport.responses.add(500); transport.responses.add(500);
        JsonNode created = read(create(request()));
        sign(created); nextDelivery(); nextDelivery(); nextDelivery();
        await(() -> document(created).callbackState().startsWith("Failed"));
        JsonNode data = detailsData(read(fetchDetails(detailsRequest(created))));
        assertTrue(data.path("requests").path(0).path("signed").asBoolean());
        assertFalse(data.path("auditTrail").asText().isEmpty());
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test void getDocumentDetailsAcceptsFlatTableRequestAsCompatibilityInput() throws Exception {
        JsonNode created = read(create(request()));
        ObjectNode flat = (ObjectNode) json.readTree(Files.readString(Path.of("examples/get-document-detail-flat-request.json")));
        flat.put("documentid", details(created).path("documentId").asText());
        JsonNode wrappedBody = read(fetchDetails(detailsRequest(created))).at("/leegalityGetDocumentDetailAPIResponse/messageBody");
        var response = fetchDetails(flat);
        assertEquals(200, response.getStatus());
        assertEquals(wrappedBody, read(response).at("/leegalityGetDocumentDetailAPIResponse/messageBody"));
        flat.remove("password");
        assertEquals(400, fetchDetails(flat).getStatus());
    }

    @Test void getDocumentDetailsRequiresItsDocumentedHeaderMethodAndCaseSensitiveBody() throws Exception {
        JsonNode created = read(create(request()));
        ObjectNode request = detailsRequest(created);
        String route = "/Leegality_GetDocumentDetail/1.0/getDocumentDetail";
        assertEquals(401, mvc.perform(post(route).contentType("application/json").content(json.writeValueAsString(request)))
                .andReturn().getResponse().getStatus());
        assertEquals(405, mvc.perform(get(route).header("x-Gateway-APIKey", "mock-key")).andReturn().getResponse().getStatus());
        assertEquals(200, mvc.perform(post(route).contentType("Application/JSON").header("x-Gateway-APIKey", "mock-key")
                .content(json.writeValueAsString(request))).andReturn().getResponse().getStatus());
        ObjectNode body = (ObjectNode) request.at("/leegalityGetDocumentDetailAPIRequest/messageBody");
        body.set("documentId", body.remove("documentid"));
        assertEquals(400, fetchDetails(request).getStatus());
    }

    @Test void getDocumentDetailsRejectsUnknownMalformedAndMixedRequests() throws Exception {
        JsonNode created = read(create(request()));
        ObjectNode request = detailsRequest(created);
        ((ObjectNode) request.at("/leegalityGetDocumentDetailAPIRequest/messageBody")).put("documentid", "DOES-NOT-EXIST");
        var response = fetchDetails(request);
        assertEquals(404, response.getStatus());
        assertEquals("Unknown documentid", read(response).path("mockError").asText());
        request = detailsRequest(created);
        ((ObjectNode) request.at("/leegalityGetDocumentDetailAPIRequest/messageHeader")).put("transactionId", 123);
        assertEquals(400, fetchDetails(request).getStatus());
        request = detailsRequest(created); request.put("documentid", "ambiguous");
        assertEquals(400, fetchDetails(request).getStatus());
    }

    @Test void noLegacyProviderApisAreInstalled() throws Exception {
        for (String path : List.of("/mock/documents",
                "/Estamp_Leegality/1.0/restv2/eStampWebhookAPI", "/Leegality/1.0/api/v3.0/sign/request/resend")) {
            assertEquals(404, mvc.perform(post(path).contentType("application/json").content("{}")).andReturn().getResponse().getStatus());
        }
    }

    @Test void monitoringListsRequestsNewestFirstWithMetadataAndOptionalStatusFilter() throws Exception {
        int before = monitor(null).path("total").asInt();
        JsonNode first = read(create(request()));
        clock.current.set(clock.instant().plusSeconds(1));
        ObjectNode secondRequest = request();
        ((ObjectNode) secondRequest.path("estamp_request")).put("irn", "MONITOR-SECOND-REQUEST");
        JsonNode second = read(create(secondRequest));
        JsonNode list = monitor(null);
        assertEquals(before + 2, list.path("total").asInt());
        assertEquals(list.path("total").asInt(), list.path("count").asInt());
        assertEquals(list.path("count").asInt(), list.path("requests").size());
        int firstIndex = -1, secondIndex = -1;
        Instant previousTime = Instant.MAX;
        for (int i = 0; i < list.path("requests").size(); i++) {
            JsonNode item = list.path("requests").path(i);
            Instant createdAt = Instant.parse(item.path("createdAt").asText());
            assertFalse(createdAt.isAfter(previousTime)); previousTime = createdAt;
            if (item.path("documentId").equals(details(first).path("documentId"))) firstIndex = i;
            if (item.path("documentId").equals(details(second).path("documentId"))) secondIndex = i;
        }
        assertTrue(firstIndex >= 0 && secondIndex >= 0 && secondIndex < firstIndex);
        JsonNode pending = monitored(second);
        assertEquals("MONITOR-SECOND-REQUEST", pending.path("irn").asText());
        assertEquals(details(second).path("application_id"), pending.path("applicationId"));
        assertEquals("mock-agreement.pdf", pending.path("fileName").asText());
        assertEquals("PENDING_ESIGN", pending.path("status").asText());
        assertEquals("PENDING_ESIGN", pending.path("signingStatus").asText());
        assertEquals(1, pending.path("inviteeCount").asInt());
        assertEquals(0, pending.path("signedInviteeCount").asInt());
        assertTrue(pending.path("completedAt").isNull());
        assertEquals("WAITING_FOR_ESIGN", pending.path("callback").path("status").asText());
        assertEquals(0, pending.path("callback").path("attempts").asInt());
        assertTrue(pending.path("callback").path("lastHttpStatus").isNull());
        JsonNode filtered = monitor("PENDING_ESIGN");
        assertEquals(list.path("total"), filtered.path("total"));
        assertEquals(filtered.path("requests").size(), filtered.path("count").asInt());
        for (JsonNode item : filtered.path("requests")) assertEquals("PENDING_ESIGN", item.path("status").asText());
        JsonNode spec = read(mvc.perform(get("/v3/api-docs")).andReturn().getResponse());
        assertSchema(spec.at("/components/schemas/EsignRequestList"), list, "monitor");
        assertTrue(spec.path("paths").has("/mock/esign-requests"));
        assertFalse(pending.has("password")); assertFalse(pending.has("file")); assertFalse(pending.has("webhookurl"));
        assertFalse(document(second).completed.get());
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS), "Monitoring must not sign or send callbacks");
    }

    @Test void monitoringRejectsUnknownStatusFilters() throws Exception {
        for (String status : List.of("unknown", "", "pending_esign")) {
            var response = mvc.perform(get("/mock/esign-requests").param("status", status)).andReturn().getResponse();
            assertEquals(400, response.getStatus());
            assertTrue(read(response).path("mockError").asText().startsWith("Unknown status"));
        }
    }

    @Test void monitoringShowsSendingUntilReceiverReturnsAcknowledgement() throws Exception {
        var gate = new CountDownLatch(1);
        transport.responseGate = gate;
        JsonNode created = read(create(request()));
        try {
            sign(created); nextDelivery();
            JsonNode inProgress = monitored(created);
            assertEquals("CALLBACK_IN_PROGRESS", inProgress.path("status").asText());
            assertEquals("ESIGNED", inProgress.path("signingStatus").asText());
            assertEquals("SENDING", inProgress.path("callback").path("status").asText());
            assertEquals(1, inProgress.path("callback").path("attempts").asInt());
            assertEquals(clock.instant().toString(), inProgress.path("callback").path("lastAttemptAt").asText());
            assertTrue(inProgress.path("callback").path("acknowledgedAt").isNull());
        } finally {
            gate.countDown(); transport.responseGate = null;
        }
        await(() -> document(created).callbackProgress.status() == CallbackProgress.Status.ACKNOWLEDGED);
        assertEquals("CALLBACK_ACKNOWLEDGED", monitored(created).path("status").asText());
    }

    @Test void swaggerUiAndOpenApiAreServedWithLocalAssets() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        JsonNode spec = read(response);
        assertEquals("3.0.3", spec.path("openapi").asText());
        assertEquals("http://localhost:9091", spec.path("servers").path(0).path("url").asText());
        assertTrue(spec.path("paths").has("/Leegality_GetDocumentDetail/1.0/getDocumentDetail"));
        for (String path : List.of("/mock/callback", "/mock/callbacks", "/mock/callbacks/{documentId}")) {
            assertTrue(spec.path("paths").has(path), path);
        }
        JsonNode createOperation = spec.path("paths").path("/Estamp_Leegality/1.0/eStampLeegality").path("post");
        assertTrue(createOperation.path("description").asText().startsWith("Manual signing is enabled"));
        assertEquals("http://localhost:9091/mock/callback", createOperation
                .at("/requestBody/content/application~1json/example/webhookurl").asText());
        assertTrue(spec.path("paths").path("/Estamp_Leegality/1.0/eStampLeegality").path("post")
                .path("callbacks").path("signingCompleted").has("{$request.body#/webhookurl}"));
        var redirect = mvc.perform(get("/swagger-ui.html")).andReturn().getResponse();
        assertEquals(302, redirect.getStatus());
        assertEquals("http://localhost:9091/swagger-ui/index.html", redirect.getHeader("Location"));
        String html = mvc.perform(get("/swagger-ui/index.html")).andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("SwaggerUIBundle"));
        assertTrue(html.contains("../v3/api-docs"));
        assertTrue(html.contains("validatorUrl: null"));
        for (String asset : List.of("swagger-ui-bundle.js", "swagger-ui.css")) {
            var file = mvc.perform(get("/swagger-ui/" + asset)).andReturn().getResponse();
            assertEquals(200, file.getStatus(), asset);
            assertTrue(file.getContentAsByteArray().length > 1000, asset + " must be packaged locally");
        }
    }

    @Test void publishedOpenApiSchemasValidateActualSuccessAndCallbackPayloads() throws Exception {
        JsonNode spec = read(mvc.perform(get("/v3/api-docs")).andReturn().getResponse());
        JsonNode schemas = spec.at("/components/schemas");
        assertSchema(schemas.path("TokenResponse"), read(issueToken()), "token");
        JsonNode created = read(create(request()));
        assertSchema(schemas.path("CreateResponse"), created, "create");
        assertSchema(schemas.path("DocumentDetailsResponse"), read(fetchDetails(detailsRequest(created))), "pending");
        sign(created);
        assertSchema(schemas.path("DocumentDetailsResponse"), json.readTree(nextDelivery().body()), "callback");
        assertSchema(schemas.path("DocumentDetailsResponse"), read(fetchDetails(detailsRequest(created))), "signed");
        await(() -> document(created).callbackState().startsWith("Delivered"));
    }

    @Test void automaticModeCompletesAndDeliversWithoutOpeningSigningPage() throws Exception {
        var original = context.getBean(MockSettings.class);
        var automatic = new MockSettings(original.publicBaseUrl(), true, true, false, Duration.ofMillis(20),
                original.callbackAttempts(), original.callbackRetryDelay(), original.callbackTimeout(), "");
        var service = new SigningService(automatic, clock, context.getBean(WireResponses.class), json,
                context.getBean(CallbackDispatcher.class), context.getBean(java.util.concurrent.ScheduledExecutorService.class));
        var document = service.create(Requests.create(request()));
        JsonNode payload = json.readTree(nextDelivery().body());
        assertEquals(document.id, payload.at("/leegalityGetDocumentDetailAPIResponse/messageBody/responseDetails/documentid").asText());
        assertTrue(document.completed.get());
        await(() -> document.callbackState().startsWith("Delivered"));
        service.sign(document.invitations.get(0).token());
        assertNull(transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
    }

    private MockHttpServletResponse issueToken() throws Exception {
        return mvc.perform(post("/gateway/security/getJsonWebToken").contentType("application/json")
                .header("Authorization", basic()).content(Files.readString(Path.of("examples/token-request.json"))))
                .andReturn().getResponse();
    }

    private String basic() { return "Basic " + Base64.getEncoder().encodeToString("mock-user:mock-password".getBytes(StandardCharsets.UTF_8)); }
    private MockHttpServletRequestBuilder authenticated() {
        return post("/Estamp_Leegality/1.0/eStampLeegality").contentType("application/json")
                .header("Authorization", "Bearer " + token).header("sourceCode", "Payout")
                .header("x-Gateway-APIKey", "mock-key").header("client_id", "mock-client").header("client_secret", "mock-secret");
    }
    private MockHttpServletResponse create(JsonNode request) throws Exception {
        return mvc.perform(authenticated().content(json.writeValueAsString(request))).andReturn().getResponse();
    }
    private ObjectNode request() throws Exception { return (ObjectNode) json.readTree(Files.readString(Path.of("examples/create-request.json"))); }
    private ObjectNode detailsRequest(JsonNode created) throws Exception {
        ObjectNode value = (ObjectNode) json.readTree(Files.readString(Path.of("examples/get-document-detail-request.json")));
        ((ObjectNode) value.at("/leegalityGetDocumentDetailAPIRequest/messageBody"))
                .put("documentid", details(created).path("documentId").asText());
        return value;
    }
    private MockHttpServletResponse fetchDetails(JsonNode request) throws Exception {
        return mvc.perform(post("/Leegality_GetDocumentDetail/1.0/getDocumentDetail")
                .contentType("application/json").header("x-Gateway-APIKey", "mock-key")
                .content(json.writeValueAsString(request))).andReturn().getResponse();
    }
    private JsonNode detailsData(JsonNode response) {
        return response.at("/leegalityGetDocumentDetailAPIResponse/messageBody/responseDetails/data/data");
    }
    private JsonNode monitor(String status) throws Exception {
        var request = get("/mock/esign-requests");
        if (status != null) request.param("status", status);
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        return read(response);
    }
    private JsonNode monitored(JsonNode created) throws Exception {
        for (JsonNode item : monitor(null).path("requests")) {
            if (item.path("documentId").equals(details(created).path("documentId"))) return item;
        }
        throw new AssertionError("Created request missing from monitoring endpoint");
    }
    private JsonNode read(MockHttpServletResponse response) throws Exception { return json.readTree(response.getContentAsString()); }
    private JsonNode fixture(String name) throws Exception {
        try (var input = getClass().getResourceAsStream("/contracts/" + name)) { return json.readTree(input); }
    }
    private JsonNode details(JsonNode created) { return created.at("/eStampLeegalityAPIResponse/messageBody/responseDetails"); }
    private String signUrl(JsonNode created) { return details(created).path("invitation_detail").path(0).path("signUrl").asText(); }
    private SigningDocument document(JsonNode created) { return signing.find(signUrl(created).substring(signUrl(created).lastIndexOf('/') + 1)); }
    private void sign(JsonNode created) throws Exception {
        assertEquals(303, mvc.perform(post(URI.create(signUrl(created)).getPath())).andReturn().getResponse().getStatus());
    }
    private Delivery nextDelivery() throws Exception {
        Delivery value = transport.deliveries.poll(3, TimeUnit.SECONDS);
        assertNotNull(value, "Callback was not attempted");
        return value;
    }
    private void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), "Timed out waiting for callback state");
    }
    private void assertShape(JsonNode expected, JsonNode actual, String path) {
        assertEquals(expected.getNodeType(), actual.getNodeType(), path + " type");
        if (expected.isObject()) {
            assertEquals(expected.propertyNames(), actual.propertyNames(), path + " exact keys");
            for (String key : expected.propertyNames()) assertShape(expected.path(key), actual.path(key), path + "." + key);
        } else if (expected.isArray()) {
            if (expected.isEmpty()) assertTrue(actual.isEmpty(), path + " must remain empty");
            else {
                assertFalse(actual.isEmpty(), path + " must contain entries");
                for (JsonNode element : actual) assertShape(expected.path(0), element, path + "[]");
            }
        }
    }

    private void assertSchema(JsonNode schema, JsonNode value, String path) {
        if (value.isNull() && schema.path("nullable").asBoolean()) return;
        if (schema.has("enum")) {
            boolean matches = false;
            for (JsonNode candidate : schema.path("enum")) matches |= candidate.equals(value);
            assertTrue(matches, path + " enum");
        }
        switch (schema.path("type").asText()) {
            case "object" -> {
                assertTrue(value.isObject(), path + " object");
                for (JsonNode required : schema.path("required")) assertTrue(value.has(required.asText()), path + "." + required.asText());
                for (String key : value.propertyNames()) {
                    assertTrue(schema.path("properties").has(key), path + " undocumented field " + key);
                    assertSchema(schema.path("properties").path(key), value.path(key), path + "." + key);
                }
            }
            case "array" -> {
                assertTrue(value.isArray(), path + " array");
                if (schema.has("maxItems")) assertTrue(value.size() <= schema.path("maxItems").asInt(), path + " maxItems");
                for (JsonNode item : value) assertSchema(schema.path("items"), item, path + "[]");
            }
            case "string" -> assertTrue(value.isString(), path + " string");
            case "boolean" -> assertTrue(value.isBoolean(), path + " boolean");
            case "integer" -> assertTrue(value.isIntegralNumber(), path + " integer");
            case "number" -> assertTrue(value.isNumber(), path + " number");
            default -> { }
        }
    }

    record Delivery(URI target, String body) { }
    static class RecordingTransport implements CallbackTransport {
        final BlockingQueue<Delivery> deliveries = new LinkedBlockingQueue<>();
        final BlockingQueue<Integer> responses = new LinkedBlockingQueue<>();
        volatile CountDownLatch responseGate;
        volatile MockMvc callbackReceiver;
        public int post(URI target, String body) throws Exception {
            CountDownLatch gate = responseGate;
            deliveries.add(new Delivery(target, body));
            if (gate != null && !gate.await(3, TimeUnit.SECONDS)) throw new java.io.IOException("Test response gate timed out");
            Integer response = responses.poll();
            if (response != null && response == -1) throw new java.io.IOException("Synthetic transport failure");
            if (response == null && callbackReceiver != null && URI.create("http://localhost:9091/mock/callback").equals(target)) {
                return callbackReceiver.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mock/callback")
                        .contentType("application/json").content(body)).andReturn().getResponse().getStatus();
            }
            return response == null ? 204 : response;
        }
    }
    static class TestClock extends Clock {
        final AtomicReference<Instant> current = new AtomicReference<>(Instant.parse("2026-12-01T08:00:00Z"));
        @Override public Instant instant() { return current.get(); }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    }
    // Explicit test configuration, deliberately not component-scanned into the runnable application.
    static class TestBeans {
        @Bean @Primary RecordingTransport recordingTransport() { return new RecordingTransport(); }
        @Bean @Primary TestClock testClock() { return new TestClock(); }
    }
}
