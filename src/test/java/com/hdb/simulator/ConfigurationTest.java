package com.hdb.simulator;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class ConfigurationTest {
    @Test void defaultManualSigningDeliversToSpringReceiverOnlyAfterCompletionClick() throws Exception {
        try (var app = new Harness("--mock.completion-delay=20ms")) {
            assertFalse(app.context.getBean(MockSettings.class).autoComplete());
            JsonNode created = app.create(true);
            String id = created.at("/eStampLeegalityAPIResponse/messageBody/responseDetails/documentId").asText();
            String path = URI.create(created.at("/eStampLeegalityAPIResponse/messageBody/responseDetails/invitation_detail/0/signUrl").asText()).getPath();
            assertNull(app.transport.deliveries.poll(100, TimeUnit.MILLISECONDS), "No callback after create, even after completion-delay");
            assertEquals(200, app.mvc.perform(get(path)).andReturn().getResponse().getStatus());
            assertNull(app.transport.deliveries.poll(100, TimeUnit.MILLISECONDS), "Opening the page must not sign");
            assertFalse(app.signed(app.details(id, null)));
            assertEquals("PENDING_ESIGN", app.monitored(id).path("status").asText());
            assertEquals(0, app.monitored(id).path("callback").path("attempts").asInt());
            assertEquals(404, app.mvc.perform(get("/mock/callbacks/" + id)).andReturn().getResponse().getStatus());
            var emptyInbox = app.mvc.perform(get("/mock/callbacks")).andReturn().getResponse();
            assertEquals(app.json.readTree("{\"totalDocuments\":0,\"totalDeliveries\":0,\"callbacks\":[]}"),
                    app.json.readTree(emptyInbox.getContentAsString()));
            assertEquals(303, app.mvc.perform(post(path)).andReturn().getResponse().getStatus());
            var document = app.context.getBean(SigningService.class).findByDocumentId(id);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (document.callbackProgress.status() != CallbackProgress.Status.ACKNOWLEDGED && System.nanoTime() < deadline) Thread.sleep(5);
            JsonNode monitored = app.monitored(id);
            assertEquals("CALLBACK_ACKNOWLEDGED", monitored.path("status").asText());
            assertEquals(204, monitored.path("callback").path("lastHttpStatus").asInt());
            assertEquals(1, monitored.path("callback").path("attempts").asInt());
            assertTrue(app.signed(app.details(id, null)));
            var delivery = app.transport.deliveries.poll();
            assertNotNull(delivery);
            assertEquals(URI.create("http://localhost:9091/mock/callback"), delivery.target());
            var received = app.mvc.perform(get("/mock/callbacks/" + id)).andReturn().getResponse();
            assertEquals(200, received.getStatus());
            assertEquals(app.json.readTree(delivery.body()), app.json.readTree(received.getContentAsString()));
            JsonNode inbox = app.json.readTree(app.mvc.perform(get("/mock/callbacks")).andReturn().getResponse().getContentAsString());
            assertEquals(1, inbox.path("totalDocuments").asInt());
            assertEquals(1, inbox.path("totalDeliveries").asInt());
            assertEquals(id, inbox.at("/callbacks/0/documentId").asText());
        }
    }

    @Test void pollingOnlyModeAcceptsCreateWithoutWebhookAndNeverPostsCallback() throws Exception {
        try (var app = new Harness("--mock.auto-complete=false", "--mock.callback-enabled=false", "--mock.public-base-url=https://mock.example.test:5443")) {
            JsonNode created = app.createWithoutWebhook();
            String id = created.at("/eStampLeegalityAPIResponse/messageBody/responseDetails/documentId").asText();
            String url = created.at("/eStampLeegalityAPIResponse/messageBody/responseDetails/invitation_detail/0/signUrl").asText();
            assertTrue(url.startsWith("https://mock.example.test:5443/sign/"));
            JsonNode spec = app.openapi();
            assertEquals("https://mock.example.test:5443", spec.path("servers").path(0).path("url").asText());
            assertEquals("https://mock.example.test:5443/mock/callback", spec.path("paths")
                    .path("/Estamp_Leegality/1.0/eStampLeegality").path("post")
                    .at("/requestBody/content/application~1json/example/webhookurl").asText());
            assertFalse(spec.path("paths").path("/Estamp_Leegality/1.0/eStampLeegality").path("post").has("callbacks"));
            for (JsonNode field : spec.at("/components/schemas/CreateRequest/required")) assertNotEquals("webhookurl", field.asText());
            assertFalse(app.signed(app.details(id, null)));
            assertEquals(303, app.mvc.perform(post(URI.create(url).getPath())).andReturn().getResponse().getStatus());
            assertTrue(app.signed(app.details(id, null)));
            assertNull(app.transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
            assertTrue(app.context.getBean(SigningService.class).findByDocumentId(id).callbackState().startsWith("Disabled"));
            JsonNode monitored = app.monitored(id);
            assertEquals("ESIGNED", monitored.path("status").asText());
            assertEquals("DISABLED", monitored.path("callback").path("status").asText());
            assertEquals(0, monitored.path("callback").path("attempts").asInt());
        }
    }

    @Test void pollingOnlyModeStillCompletesAutomatically() throws Exception {
        try (var app = new Harness("--mock.auto-complete=true", "--mock.completion-delay=20ms", "--mock.callback-enabled=false")) {
            JsonNode created = app.createWithoutWebhook();
            String id = created.at("/eStampLeegalityAPIResponse/messageBody/responseDetails/documentId").asText();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!app.signed(app.details(id, null)) && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(app.signed(app.details(id, null)));
            assertNull(app.transport.deliveries.poll(100, TimeUnit.MILLISECONDS));
        }
    }

    @Test void documentDetailsCanBeDisabledIndependently() throws Exception {
        try (var app = new Harness("--mock.document-details-enabled=false", "--mock.callback-enabled=false")) {
            assertEquals(404, app.details("any-document", null).getStatus());
            assertFalse(app.context.containsBean("documentDetailsController"));
            assertFalse(app.openapi().path("paths").has("/Leegality_GetDocumentDetail/1.0/getDocumentDetail"));
            assertFalse(app.context.getBean(MockSettings.class).autoComplete());
            var list = app.mvc.perform(get("/mock/esign-requests")).andReturn().getResponse();
            assertEquals(200, list.getStatus());
            assertEquals(app.json.readTree("{\"total\":0,\"count\":0,\"requests\":[]}"), app.json.readTree(list.getContentAsString()));
        }
    }

    @Test void monitoringExposesFailedAttemptAndNextRetryBeforeAcknowledgement() throws Exception {
        try (var app = new Harness("--mock.auto-complete=false", "--mock.callback-retry-delay=2s")) {
            app.transport.responses.add(503); app.transport.responses.add(204);
            JsonNode created = app.create(true);
            String id = created.at("/eStampLeegalityAPIResponse/messageBody/responseDetails/documentId").asText();
            String url = created.at("/eStampLeegalityAPIResponse/messageBody/responseDetails/invitation_detail/0/signUrl").asText();
            assertEquals(303, app.mvc.perform(post(URI.create(url).getPath())).andReturn().getResponse().getStatus());
            var document = app.context.getBean(SigningService.class).findByDocumentId(id);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (document.callbackProgress.status() != CallbackProgress.Status.RETRYING && System.nanoTime() < deadline) Thread.sleep(5);
            JsonNode retrying = app.monitored(id);
            assertEquals("CALLBACK_RETRYING", retrying.path("status").asText());
            assertEquals("RETRYING", retrying.path("callback").path("status").asText());
            assertEquals(1, retrying.path("callback").path("attempts").asInt());
            assertEquals(503, retrying.path("callback").path("lastHttpStatus").asInt());
            assertEquals("HTTP 503", retrying.path("callback").path("lastError").asText());
            assertEquals("2026-12-01T08:00:02Z", retrying.path("callback").path("nextAttemptAt").asText());
            assertTrue(retrying.path("callback").path("acknowledgedAt").isNull());
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (document.callbackProgress.status() != CallbackProgress.Status.ACKNOWLEDGED && System.nanoTime() < deadline) Thread.sleep(5);
            assertEquals("CALLBACK_ACKNOWLEDGED", app.monitored(id).path("status").asText());
            assertEquals(2, app.monitored(id).path("callback").path("attempts").asInt());
        }
    }

    @Test void optionalDetailsBearerRequirementValidatesMockTokenWithoutCreateOnlyHeaders() throws Exception {
        try (var app = new Harness("--mock.document-details-require-bearer=true", "--mock.callback-enabled=false", "--mock.auto-complete=false")) {
            JsonNode created = app.createWithoutWebhook();
            String id = created.at("/eStampLeegalityAPIResponse/messageBody/responseDetails/documentId").asText();
            assertEquals(401, app.details(id, null).getStatus());
            assertEquals(401, app.details(id, "Bearer invalid").getStatus());
            assertEquals(200, app.details(id, "Bearer " + app.token).getStatus());
            assertTrue(app.openapi().path("paths").path("/Leegality_GetDocumentDetail/1.0/getDocumentDetail")
                    .path("post").path("security").path(0).has("BearerAuth"));
        }
    }

    private static final class Harness implements AutoCloseable {
        final JsonMapper json = JsonMapper.builder().build();
        final ConfigurableApplicationContext context;
        final MockMvc mvc;
        final ContractTest.RecordingTransport transport;
        String token;

        Harness(String... overrides) {
            SpringApplication application = new SpringApplication(EsignApplication.class, ContractTest.TestBeans.class);
            application.setApplicationContextFactory(type -> {
                var web = new GenericWebApplicationContext(); web.setServletContext(new MockServletContext()); return web;
            });
            List<String> args = new ArrayList<>(List.of("--spring.main.banner-mode=off", "--logging.level.root=WARN"));
            args.addAll(List.of(overrides));
            context = application.run(args.toArray(String[]::new));
            mvc = MockMvcBuilders.webAppContextSetup((GenericWebApplicationContext) context).build();
            transport = context.getBean(ContractTest.RecordingTransport.class);
            transport.callbackReceiver = mvc;
        }

        JsonNode createWithoutWebhook() throws Exception {
            return create(false);
        }

        JsonNode create(boolean includeWebhook) throws Exception {
            String basic = Base64.getEncoder().encodeToString("mock-user:mock-password".getBytes(StandardCharsets.UTF_8));
            var auth = mvc.perform(post("/gateway/security/getJsonWebToken").contentType("application/json")
                    .header("Authorization", "Basic " + basic).content("{\"claimsSet\":{\"sourceCode\":\"Payout\"}}"))
                    .andReturn().getResponse();
            assertEquals(200, auth.getStatus()); token = json.readTree(auth.getContentAsString()).path("accessToken").asText();
            ObjectNode request = (ObjectNode) json.readTree(Files.readString(Path.of("examples/create-request.json")));
            if (!includeWebhook) request.remove("webhookurl");
            var response = mvc.perform(post("/Estamp_Leegality/1.0/eStampLeegality").contentType("application/json")
                    .header("Authorization", "Bearer " + token).header("sourceCode", "Payout")
                    .header("x-Gateway-APIKey", "mock-key").header("client_id", "mock-client").header("client_secret", "mock-secret")
                    .content(json.writeValueAsString(request))).andReturn().getResponse();
            assertEquals(200, response.getStatus()); return json.readTree(response.getContentAsString());
        }

        MockHttpServletResponse details(String id, String authorization) throws Exception {
            ObjectNode body = (ObjectNode) json.readTree(Files.readString(Path.of("examples/get-document-detail-request.json")));
            ((ObjectNode) body.at("/leegalityGetDocumentDetailAPIRequest/messageBody")).put("documentid", id);
            var request = post("/Leegality_GetDocumentDetail/1.0/getDocumentDetail").contentType("application/json")
                    .header("x-Gateway-APIKey", "mock-key").content(json.writeValueAsString(body));
            if (authorization != null) request.header("Authorization", authorization);
            return mvc.perform(request).andReturn().getResponse();
        }

        boolean signed(MockHttpServletResponse response) throws Exception {
            assertEquals(200, response.getStatus());
            return json.readTree(response.getContentAsString())
                    .at("/leegalityGetDocumentDetailAPIResponse/messageBody/responseDetails/data/data/requests/0/signed").asBoolean();
        }

        JsonNode openapi() throws Exception {
            var response = mvc.perform(get("/v3/api-docs")).andReturn().getResponse();
            assertEquals(200, response.getStatus());
            return json.readTree(response.getContentAsString());
        }

        JsonNode monitored(String id) throws Exception {
            var response = mvc.perform(get("/mock/esign-requests")).andReturn().getResponse();
            assertEquals(200, response.getStatus());
            for (JsonNode item : json.readTree(response.getContentAsString()).path("requests")) {
                if (id.equals(item.path("documentId").asText())) return item;
            }
            throw new AssertionError("Request missing from monitor");
        }

        @Override public void close() { context.close(); }
    }
}
