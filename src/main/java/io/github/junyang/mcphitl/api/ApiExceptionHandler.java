package io.github.junyang.mcphitl.api;

import io.github.junyang.mcphitl.guard.GuardException;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(GuardException.class)
    public ResponseEntity<Map<String, Object>> handleGuardException(GuardException ex) {
        return ResponseEntity.status(ex.getStatus()).body(Map.of(
                "error", ex.getErrorCode(),
                "message", ex.getMessage(),
                "status", ex.getStatus().value(),
                "timestamp", Instant.now().toString()));
    }
}
