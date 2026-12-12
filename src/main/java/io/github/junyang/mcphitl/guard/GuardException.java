package io.github.junyang.mcphitl.guard;

import org.springframework.http.HttpStatus;

public class GuardException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;

    public GuardException(HttpStatus status, String errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
