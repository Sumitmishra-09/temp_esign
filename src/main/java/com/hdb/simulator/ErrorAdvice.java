package com.hdb.simulator;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ErrorAdvice {
    @ExceptionHandler(MockFailure.class)
    ResponseEntity<?> invalid(MockFailure error) {
        return ResponseEntity.status(error.status).body(Map.of("mockError", error.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> malformed() {
        return ResponseEntity.badRequest().body(Map.of("mockError", "A valid JSON body is required"));
    }
}
