package com.hdb.simulator;

import java.time.Clock;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.List;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
final class SigningService {
    private final Map<String, SigningDocument> byInvitation = new ConcurrentHashMap<>();
    private final Map<String, SigningDocument> byDocumentId = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong(1);
    private final MockSettings settings;
    private final Clock clock;
    private final WireResponses wire;
    private final JsonMapper json;
    private final CallbackDispatcher callbacks;
    private final ScheduledExecutorService scheduler;

    SigningService(MockSettings settings, Clock clock, WireResponses wire, JsonMapper json,
                   CallbackDispatcher callbacks, ScheduledExecutorService scheduler) {
        this.settings = settings; this.clock = clock; this.wire = wire;
        this.json = json; this.callbacks = callbacks; this.scheduler = scheduler;
    }

    SigningDocument create(Requests.Create request) {
        var now = clock.instant();
        var expiry = now.atZone(WireResponses.INDIA).toLocalDate().plusDays(request.expiryDays())
                .atTime(LocalTime.of(23, 59, 59)).atZone(WireResponses.INDIA).toInstant();
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 26).toUpperCase(java.util.Locale.ROOT);
        String suffix = String.format(java.util.Locale.ROOT, "%07d", sequence.getAndIncrement());
        String application = DateTimeFormatter.ofPattern("ddMMyyyyHHmmss").withZone(WireResponses.INDIA).format(now) + suffix;
        var invitations = request.invitees().stream().map(person -> {
            String token = UUID.randomUUID().toString();
            return new SigningDocument.Invitation(token, settings.publicBaseUrl() + "/sign/" + token, person, new AtomicBoolean());
        }).toList();
        var document = new SigningDocument(id, application, suffix, request, now, expiry, invitations);
        if (!settings.callbackEnabled()) document.callbackProgress = CallbackProgress.disabled();
        byDocumentId.put(id, document);
        for (var invitation : invitations) byInvitation.put(invitation.token(), document);
        if (settings.autoComplete()) {
            scheduler.schedule(() -> {
                synchronized (document) {
                    if (clock.instant().isBefore(document.expires)) {
                        document.invitations.forEach(invitation -> invitation.signed().set(true));
                        complete(document);
                    }
                }
            }, settings.completionDelay().toMillis(), TimeUnit.MILLISECONDS);
        }
        return document;
    }

    SigningDocument find(String token) {
        var document = byInvitation.get(token);
        if (document == null) throw new MockFailure(HttpStatus.NOT_FOUND, "Unknown signing link");
        return document;
    }

    SigningDocument findByDocumentId(String documentId) {
        var document = byDocumentId.get(documentId);
        if (document == null) throw new MockFailure(HttpStatus.NOT_FOUND, "Unknown documentid");
        return document;
    }

    List<SigningDocument> listDocuments() {
        return byDocumentId.values().stream()
                .sorted(Comparator.comparing((SigningDocument document) -> document.created)
                        .thenComparing(document -> document.applicationId).reversed())
                .toList();
    }

    void sign(String token) {
        var document = find(token);
        synchronized (document) {
            if (document.completed.get()) return;
            if (!clock.instant().isBefore(document.expires)) {
                throw new MockFailure(HttpStatus.GONE, "This mock signing link has expired");
            }
            document.invitations.stream().filter(invitation -> invitation.token().equals(token))
                    .findFirst().orElseThrow().signed().set(true);
            if (document.invitations.stream().allMatch(invitation -> invitation.signed().get())) complete(document);
        }
    }

    private void complete(SigningDocument document) {
        if (document.completed.compareAndSet(false, true)) {
            document.completedAt = clock.instant();
            if (settings.callbackEnabled()) {
                callbacks.enqueue(document, json.writeValueAsString(wire.callback(document, document.completedAt)));
            }
        }
    }
}
