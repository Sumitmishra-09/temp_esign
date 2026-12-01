package com.hdb.simulator;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

final class SigningDocument {
    final String id;
    final String applicationId;
    final String transactionId;
    final Requests.Create request;
    final Instant created;
    final Instant expires;
    final List<Invitation> invitations;
    final AtomicBoolean completed = new AtomicBoolean();
    volatile Instant completedAt;
    volatile CallbackProgress callbackProgress = CallbackProgress.waiting();

    SigningDocument(String id, String applicationId, String transactionId, Requests.Create request,
                    Instant created, Instant expires, List<Invitation> invitations) {
        this.id = id; this.applicationId = applicationId; this.transactionId = transactionId;
        this.request = request; this.created = created; this.expires = expires; this.invitations = invitations;
    }

    record Invitation(String token, String url, Requests.Invitee person, AtomicBoolean signed) { }

    String callbackState() { return callbackProgress.message(); }
}
