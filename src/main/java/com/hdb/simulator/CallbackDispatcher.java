package com.hdb.simulator;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
final class CallbackDispatcher {
    private static final Logger LOG = LoggerFactory.getLogger(CallbackDispatcher.class);
    private final MockSettings settings;
    private final CallbackTransport transport;
    private final ScheduledExecutorService scheduler;
    private final Clock clock;

    CallbackDispatcher(MockSettings settings, CallbackTransport transport, ScheduledExecutorService scheduler, Clock clock) {
        this.settings = settings; this.transport = transport; this.scheduler = scheduler; this.clock = clock;
    }

    void enqueue(SigningDocument document, String payload) {
        document.callbackProgress = new CallbackProgress(CallbackProgress.Status.QUEUED, 0, null,
                null, null, clock.instant().toString(), null, "Queued");
        scheduler.execute(() -> deliver(document, payload, 1));
    }

    private void deliver(SigningDocument document, String payload, int attempt) {
        Instant attemptedAt = clock.instant();
        CallbackProgress previous = document.callbackProgress;
        document.callbackProgress = new CallbackProgress(CallbackProgress.Status.SENDING, attempt,
                previous.lastHttpStatus(), attemptedAt.toString(), null, null, previous.lastError(), "Sending callback");
        Integer httpStatus = null;
        String result;
        try {
            int status = transport.post(document.request.webhook(), payload);
            httpStatus = status;
            if (status >= 200 && status < 300) {
                document.callbackProgress = new CallbackProgress(CallbackProgress.Status.ACKNOWLEDGED, attempt, status,
                        attemptedAt.toString(), clock.instant().toString(), null, null, "Delivered (HTTP " + status + ")");
                LOG.info("Callback delivered documentId={} attempt={} status={}", document.id, attempt, status);
                return;
            }
            result = "HTTP " + status;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            document.callbackProgress = new CallbackProgress(CallbackProgress.Status.INTERRUPTED, attempt, null,
                    attemptedAt.toString(), null, null, "InterruptedException", "Interrupted");
            return;
        } catch (Exception e) {
            result = e.getClass().getSimpleName();
        }
        if (attempt < settings.callbackAttempts()) {
            document.callbackProgress = new CallbackProgress(CallbackProgress.Status.RETRYING, attempt, httpStatus,
                    attemptedAt.toString(), null, clock.instant().plus(settings.callbackRetryDelay()).toString(), result,
                    "Retrying after " + result);
            LOG.warn("Callback retry documentId={} attempt={} result={}", document.id, attempt, result);
            scheduler.schedule(() -> deliver(document, payload, attempt + 1),
                    settings.callbackRetryDelay().toMillis(), TimeUnit.MILLISECONDS);
        } else {
            document.callbackProgress = new CallbackProgress(CallbackProgress.Status.FAILED, attempt, httpStatus,
                    attemptedAt.toString(), null, null, result, "Failed after " + attempt + " attempts (" + result + ")");
            LOG.error("Callback failed documentId={} attempts={} result={}", document.id, attempt, result);
        }
    }
}
