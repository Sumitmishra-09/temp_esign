package com.hdb.simulator;

/** Immutable delivery snapshot so monitoring never combines fields from different attempts. */
record CallbackProgress(Status status, int attempts, Integer lastHttpStatus, String lastAttemptAt,
                        String acknowledgedAt, String nextAttemptAt, String lastError, String message) {
    enum Status { WAITING_FOR_ESIGN, DISABLED, QUEUED, SENDING, RETRYING, ACKNOWLEDGED, FAILED, INTERRUPTED }

    static CallbackProgress waiting() {
        return new CallbackProgress(Status.WAITING_FOR_ESIGN, 0, null, null, null, null, null, "Waiting for mock signing");
    }

    static CallbackProgress disabled() {
        return new CallbackProgress(Status.DISABLED, 0, null, null, null, null, null, "Disabled (polling-only mode)");
    }
}
