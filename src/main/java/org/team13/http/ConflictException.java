package org.team13.http;

public final class ConflictException extends ApiException {
    public ConflictException(String message) { super(409, "CONFLICT", message); }
}
