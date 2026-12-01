package com.hdb.simulator;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.springframework.stereotype.Component;

@Component
final class HttpCallbackTransport implements CallbackTransport {
    private final MockSettings settings;
    private final HttpClient client;

    HttpCallbackTransport(MockSettings settings) {
        this.settings = settings;
        client = HttpClient.newBuilder().connectTimeout(settings.callbackTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override public int post(URI target, String json) throws Exception {
        var request = HttpRequest.newBuilder(target).timeout(settings.callbackTimeout())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (!settings.callbackAuthorization().isBlank()) {
            request.header("Authorization", settings.callbackAuthorization());
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
