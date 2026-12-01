package com.hdb.simulator;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("mock")
public record MockSettings(
        @DefaultValue("http://localhost:9091") String publicBaseUrl,
        @DefaultValue("false") boolean autoComplete,
        @DefaultValue("true") boolean callbackEnabled,
        @DefaultValue("false") boolean documentDetailsRequireBearer,
        @DefaultValue("10s") Duration completionDelay,
        @DefaultValue("3") int callbackAttempts,
        @DefaultValue("2s") Duration callbackRetryDelay,
        @DefaultValue("5s") Duration callbackTimeout,
        @DefaultValue("") String callbackAuthorization) {
    public MockSettings {
        publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
        URI uri = URI.create(publicBaseUrl);
        if (!isHttpUrl(uri) || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("mock.public-base-url must be an absolute HTTP(S) URL without a query or fragment");
        }
        if (completionDelay.isNegative() || completionDelay.isZero()
                || callbackRetryDelay.isNegative() || callbackRetryDelay.isZero()
                || callbackTimeout.isNegative() || callbackTimeout.isZero()
                || callbackAttempts < 1 || callbackAttempts > 10) {
            throw new IllegalArgumentException("Mock durations must be positive; callback-attempts must be between 1 and 10");
        }
    }

    static boolean isHttpUrl(URI uri) {
        return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                && uri.getHost() != null && uri.getUserInfo() == null;
    }
}
