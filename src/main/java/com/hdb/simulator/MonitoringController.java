package com.hdb.simulator;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only mock monitoring; this is not an HDB provider API. */
@RestController
final class MonitoringController {
    enum SigningStatus { PENDING_ESIGN, PARTIALLY_SIGNED, ESIGNED, EXPIRED }
    enum RequestStatus {
        PENDING_ESIGN, PARTIALLY_SIGNED, EXPIRED, ESIGNED, CALLBACK_PENDING,
        CALLBACK_IN_PROGRESS, CALLBACK_RETRYING, CALLBACK_ACKNOWLEDGED, CALLBACK_FAILED, CALLBACK_INTERRUPTED
    }

    record RequestSummary(String documentId, String applicationId, String irn, String fileName,
                          RequestStatus status, SigningStatus signingStatus, String createdAt, String expiresAt,
                          String completedAt, int inviteeCount, int signedInviteeCount, CallbackProgress callback) { }
    record RequestList(int total, int count, List<RequestSummary> requests) { }

    private final SigningService signing;
    private final Clock clock;
    MonitoringController(SigningService signing, Clock clock) { this.signing = signing; this.clock = clock; }

    @GetMapping(value = "/mock/esign-requests", produces = "application/json")
    ResponseEntity<RequestList> list(@RequestParam(required = false) String status) {
        RequestStatus filter = parse(status);
        Instant now = clock.instant();
        List<RequestSummary> all = signing.listDocuments().stream().map(document -> snapshot(document, now)).toList();
        List<RequestSummary> matched = filter == null ? all : all.stream().filter(item -> item.status() == filter).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new RequestList(all.size(), matched.size(), matched));
    }

    private RequestSummary snapshot(SigningDocument document, Instant now) {
        synchronized (document) {
            int signed = (int) document.invitations.stream().filter(invitation -> invitation.signed().get()).count();
            SigningStatus signingStatus = document.completed.get() ? SigningStatus.ESIGNED
                    : !now.isBefore(document.expires) ? SigningStatus.EXPIRED
                    : signed > 0 ? SigningStatus.PARTIALLY_SIGNED : SigningStatus.PENDING_ESIGN;
            CallbackProgress callback = document.callbackProgress;
            RequestStatus status = switch (signingStatus) {
                case PENDING_ESIGN -> RequestStatus.PENDING_ESIGN;
                case PARTIALLY_SIGNED -> RequestStatus.PARTIALLY_SIGNED;
                case EXPIRED -> RequestStatus.EXPIRED;
                case ESIGNED -> switch (callback.status()) {
                    case DISABLED -> RequestStatus.ESIGNED;
                    case WAITING_FOR_ESIGN, QUEUED -> RequestStatus.CALLBACK_PENDING;
                    case SENDING -> RequestStatus.CALLBACK_IN_PROGRESS;
                    case RETRYING -> RequestStatus.CALLBACK_RETRYING;
                    case ACKNOWLEDGED -> RequestStatus.CALLBACK_ACKNOWLEDGED;
                    case FAILED -> RequestStatus.CALLBACK_FAILED;
                    case INTERRUPTED -> RequestStatus.CALLBACK_INTERRUPTED;
                };
            };
            return new RequestSummary(document.id, document.applicationId, document.request.irn(), document.request.fileName(),
                    status, signingStatus, document.created.toString(), document.expires.toString(),
                    document.completedAt == null ? null : document.completedAt.toString(),
                    document.invitations.size(), signed, callback);
        }
    }

    private RequestStatus parse(String status) {
        if (status == null) return null;
        try {
            return RequestStatus.valueOf(status);
        } catch (IllegalArgumentException e) {
            throw MockFailure.badRequest("Unknown status. Allowed values: " + Arrays.stream(RequestStatus.values())
                    .map(Enum::name).collect(Collectors.joining(", ")));
        }
    }
}
