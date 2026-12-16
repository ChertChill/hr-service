package org.team13.http.exceptions;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public final class ValidationException extends ApiException {
    public ValidationException(String field, String message) {
        super(
                400,
                "VALIDATION_ERROR",
                "Некорректное поле: " + field,
                List.of(Map.of("field", field, "message", message)));
    }

    public ValidationException(List<Map<String, String>> details) {
        super(
                400,
                "VALIDATION_ERROR",
                "Некорректные поля: "
                        + details.stream()
                                .map(d -> d.get("field"))
                                .collect(Collectors.joining(", ")),
                details);
    }
}
