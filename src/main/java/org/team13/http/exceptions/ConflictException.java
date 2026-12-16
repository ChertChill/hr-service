package org.team13.http.exceptions;

public final class ConflictException extends ApiException {
    public ConflictException(String message) {
        super(409, "CONFLICT", message);
    }
}
