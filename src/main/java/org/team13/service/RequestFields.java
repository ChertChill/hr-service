package org.team13.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.team13.http.exceptions.ValidationException;

final class RequestFields {
    private static final ObjectMapper JSON =
            new ObjectMapper()
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final int MAX_NUMERIC_INTEGER_DIGITS = 131072;
    private static final int MAX_NUMERIC_FRACTIONAL_DIGITS = 16383;

    private RequestFields() {}

    static JsonNode body(String raw) {
        try {
            JsonNode node = JSON.readTree(raw);
            if (node == null || !node.isObject()) {
                throw new ValidationException("body", "Тело запроса должно быть JSON-объектом");
            }
            return node;
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new ValidationException("body", "Некорректный JSON");
        }
    }

    static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().trim().isEmpty()) {
            throw new ValidationException(field, "Укажите непустую строку");
        }
        return value.asText().trim();
    }

    static int years(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null
                || !value.isIntegralNumber()
                || !value.canConvertToInt()
                || value.intValue() < 0) {
            throw new ValidationException(field, "Укажите целое неотрицательное число");
        }
        return value.intValue();
    }

    static BigDecimal amount(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null
                || !value.isNumber()
                || value.decimalValue().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException(field, "Укажите положительное число");
        }
        BigDecimal amount = value.decimalValue().stripTrailingZeros();
        long integerDigits = (long) amount.precision() - amount.scale();
        if (integerDigits > MAX_NUMERIC_INTEGER_DIGITS
                || amount.scale() > MAX_NUMERIC_FRACTIONAL_DIGITS) {
            throw new ValidationException(
                    field, "Число слишком большое или слишком точное для хранения");
        }
        return amount;
    }

    static long id(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null
                || !value.isIntegralNumber()
                || !value.canConvertToLong()
                || value.longValue() <= 0) {
            throw new ValidationException(field, "Укажите положительный числовой ID");
        }
        return value.longValue();
    }

    static <T> T collect(List<Map<String, String>> errors, Supplier<T> value) {
        try {
            return value.get();
        } catch (ValidationException exception) {
            errors.addAll(exception.details());
            return null;
        }
    }
}
