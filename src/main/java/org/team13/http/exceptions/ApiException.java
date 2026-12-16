package org.team13.http.exceptions;

import java.util.List;
import java.util.Map;

public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final List<Map<String, String>> details;

    public ApiException(int status, String code, String message) {
        this(status, code, message, List.of());
    }

    public ApiException(
            int status, String code, String message, List<Map<String, String>> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public List<Map<String, String>> details() {
        return details;
    }
}
