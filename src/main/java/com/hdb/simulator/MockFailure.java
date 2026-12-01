package com.hdb.simulator;

import org.springframework.http.HttpStatus;

/** Only success contracts were supplied. These failures are explicitly mock-specific. */
final class MockFailure extends RuntimeException {
    final HttpStatus status;
    MockFailure(HttpStatus status, String message) { super(message); this.status = status; }
    static MockFailure badRequest(String message) { return new MockFailure(HttpStatus.BAD_REQUEST, message); }
    static MockFailure unauthorized(String message) { return new MockFailure(HttpStatus.UNAUTHORIZED, message); }
}
