package org.team13;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.team13.db.Database;
import org.team13.http.ApiServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;

class HiringIntegrationTest {
    private final HttpClient client = HttpClient.newHttpClient();
    private final ObjectMapper json =
            new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private Database db;
    private ApiServer server;
    private PgTestDatabase fixture;

    private void start(boolean reset) throws Exception {
        if (fixture == null) {
            fixture = new PgTestDatabase();
        }
        db = fixture.database();
        db.initialize(reset);
        server = new ApiServer(db, 0);
        server.start();
    }

    @AfterEach
    void dropTestSchema() throws Exception {
        if (db != null) {
            db.close();
        }
        if (fixture != null) {
            fixture.close();
        }
    }

    private HttpResponse<String> request(
            String method, String path, String role, int company, String body) throws Exception {
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path));
        if (role != null) {
            builder.header("X-Role", role);
        }
        if (company > 0) {
            builder.header("X-Company-Id", Integer.toString(company));
        }
        builder.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode ok(
            int status, String method, String path, String role, int company, String body)
            throws Exception {
        HttpResponse<String> response = request(method, path, role, company, body);
        assertEquals(status, response.statusCode(), response.body());
        assertTrue(
                response.headers()
                        .firstValue("content-type")
                        .orElse("")
                        .contains("application/json"));
        return json.readTree(response.body());
    }

    private void fails(
            int status, String method, String path, String role, int company, String body)
            throws Exception {
        JsonNode response = ok(status, method, path, role, company, body);
        assertTrue(response.has("error"));
        assertTrue(response.has("message"));
        assertTrue(response.has("details"));
    }

    private void failsWithoutDataChange(
            int status, String method, String path, String role, int company, String body)
            throws Exception {
        Map<String, List<String>> before = snapshotRows();
        fails(status, method, path, role, company, body);
        assertEquals(before, snapshotRows(), "Ошибка не должна менять сохранённые строки");
    }

    private long count(String sql, long... parameters) throws Exception {
        try (Connection connection = db.connect();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) {
                statement.setLong(index + 1, parameters[index]);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getLong(1);
            }
        }
    }

    private Map<String, List<String>> snapshotRows() throws Exception {
        Map<String, List<String>> result = new LinkedHashMap<>();
        Map<String, String> keys =
                Map.of(
                        "companies",
                        "company_id",
                        "vacancies",
                        "vacancy_id",
                        "candidates",
                        "candidate_id",
                        "applications",
                        "application_id",
                        "application_history",
                        "history_id",
                        "relocation_items",
                        "item_id");
        try (Connection connection = db.connect();
                Statement statement = connection.createStatement()) {
            for (String table :
                    List.of(
                            "companies",
                            "vacancies",
                            "candidates",
                            "applications",
                            "application_history",
                            "relocation_items")) {
                List<String> rows = new ArrayList<>();
                try (ResultSet resultSet =
                        statement.executeQuery(
                                "SELECT to_jsonb(t)::text FROM "
                                        + table
                                        + " t ORDER BY "
                                        + keys.get(table))) {
                    while (resultSet.next()) {
                        rows.add(resultSet.getString(1));
                    }
                }
                result.put(table, rows);
            }
        }
        return result;
    }

    private static void assertCriteria(
            JsonNode match, int specialization, int experience, int salary) {
        int[] expected = {specialization, experience, salary};
        String[] names = {"specialization", "experience", "salary"};
        String[][] phrases = {
            {"не совпадает", "совпадает"},
            {"меньше", "не меньше"},
            {"превышают", "не превышают"}
        };
        JsonNode criteria = match.get("criteria");
        assertNotNull(criteria);
        assertEquals(3, criteria.size());
        for (int i = 0; i < 3; i++) {
            JsonNode item = criteria.get(i);
            assertEquals(names[i], item.path("criterion").asText());
            assertEquals(expected[i], item.path("score").asInt());
            assertEquals(expected[i] == 1, item.path("matched").asBoolean());
            String explanation = item.path("explanation").asText();
            assertFalse(
                    explanation.isBlank(),
                    "Пояснение критерия " + names[i] + " не должно быть пустым");
            assertTrue(explanation.contains(phrases[i][expected[i]]), explanation);
        }
    }

    @Test
    void allMandatoryScenariosAndRestart() throws Exception {
        start(false);
        try {
            JsonNode v1 = ok(200, "GET", "/vacancies/1", "company", 1, null);
            assertEquals("open", v1.get("status").asText());
            fails(403, "GET", "/vacancies/1", "company", 2, null);
            fails(403, "GET", "/vacancies/1/applications", "company", 2, null);
            fails(403, "GET", "/candidates/1", "company", 1, null);
            fails(400, "GET", "/vacancies", null, 0, null);
            fails(403, "GET", "/vacancies", "company", 999, null);
            fails(405, "PUT", "/vacancies", "recruiter", 0, null);
            fails(404, "GET", "/unknown", "recruiter", 0, null);

            Map<String, List<String>> beforeMatching = snapshotRows();
            JsonNode matches1 = ok(200, "GET", "/vacancies/1/matches", "recruiter", 0, null);
            assertEquals(List.of(1, 2, 3), ids(matches1));
            assertEquals(List.of(3, 2, 0), scores(matches1));
            assertCriteria(matches1.get(0), 1, 1, 1);
            assertCriteria(matches1.get(1), 1, 0, 1);
            assertCriteria(matches1.get(2), 0, 0, 0);
            JsonNode matches2 = ok(200, "GET", "/vacancies/2/matches", "recruiter", 0, null);
            assertEquals(List.of(1, 3, 2), ids(matches2));
            assertEquals(List.of(1, 1, 0), scores(matches2));
            assertCriteria(matches2.get(0), 0, 1, 0);
            assertCriteria(matches2.get(1), 1, 0, 0);
            assertCriteria(matches2.get(2), 0, 0, 0);
            assertEquals(beforeMatching, snapshotRows(), "Подбор не должен менять данные");

            failsWithoutDataChange(400, "POST", "/vacancies", "company", 1, "{}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/vacancies",
                    "company",
                    1,
                    "{\"title\":\" \",\"specialization\":\"Java\","
                            + "\"min_experience_years\":0,\"salary_budget_max\":1}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/vacancies",
                    "company",
                    1,
                    "{\"title\":\"x\",\"specialization\":\"Java\","
                            + "\"min_experience_years\":-1,\"salary_budget_max\":1}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/vacancies",
                    "company",
                    1,
                    "{\"title\":\"x\",\"specialization\":\"Java\","
                            + "\"min_experience_years\":1.5,\"salary_budget_max\":1}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/vacancies",
                    "company",
                    1,
                    "{\"title\":\"x\",\"specialization\":\"Java\","
                            + "\"min_experience_years\":\"3\",\"salary_budget_max\":1}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/vacancies",
                    "company",
                    1,
                    "{\"title\":\"x\",\"specialization\":\"Java\","
                            + "\"min_experience_years\":0,\"salary_budget_max\":0}");
            JsonNode newVacancy =
                    ok(
                            201,
                            "POST",
                            "/vacancies",
                            "company",
                            1,
                            "{\"title\":\" New \",\"specialization\":\"Java\","
                                    + "\"min_experience_years\":0,\"salary_budget_max\":100,"
                                    + "\"company_id\":2}");
            assertEquals(1, newVacancy.get("company_id").asInt());
            assertEquals("New", newVacancy.get("title").asText());
            failsWithoutDataChange(400, "POST", "/candidates", "recruiter", 0, "{}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/candidates",
                    "recruiter",
                    0,
                    "{\"name\":\"\",\"specialization\":\"Java\","
                            + "\"experience_years\":0,\"salary_expectation\":1}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/candidates",
                    "recruiter",
                    0,
                    "{\"name\":\"x\",\"specialization\":\"Java\","
                            + "\"experience_years\":-1,\"salary_expectation\":1}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/candidates",
                    "recruiter",
                    0,
                    "{\"name\":\"x\",\"specialization\":\"Java\","
                            + "\"experience_years\":1.5,\"salary_expectation\":1}");
            JsonNode newCandidate =
                    ok(
                            201,
                            "POST",
                            "/candidates",
                            "recruiter",
                            0,
                            "{\"name\":\" Test \",\"specialization\":\" java \","
                                    + "\"experience_years\":3,\"salary_expectation\":200000}");
            assertEquals("Test", newCandidate.get("name").asText());
            assertEquals(4, ok(200, "GET", "/candidates", "recruiter", 0, null).size());
            failsWithoutDataChange(403, "POST", "/candidates", "company", 1, "{}");
            fails(403, "GET", "/vacancies/1/matches", "company", 1, null);
            failsWithoutDataChange(403, "POST", "/vacancies/1/close", "company", 1, null);
            failsWithoutDataChange(409, "POST", "/vacancies/2/close", "recruiter", 0, null);
            failsWithoutDataChange(
                    404,
                    "POST",
                    "/vacancies/1/applications",
                    "recruiter",
                    0,
                    "{\"candidate_id\":999}");
            failsWithoutDataChange(
                    404,
                    "POST",
                    "/vacancies/999/applications",
                    "recruiter",
                    0,
                    "{\"candidate_id\":1}");

            long first =
                    ok(
                                    201,
                                    "POST",
                                    "/vacancies/1/applications",
                                    "recruiter",
                                    0,
                                    "{\"candidate_id\":1}")
                            .get("application_id")
                            .asLong();
            JsonNode companyApplications =
                    ok(200, "GET", "/vacancies/1/applications", "company", 1, null);
            assertEquals(1, companyApplications.size());
            assertEquals(first, companyApplications.get(0).get("application_id").asLong());
            assertEquals(1, companyApplications.get(0).get("candidate_id").asInt());
            assertEquals("proposed", companyApplications.get(0).get("status").asText());
            ok(200, "GET", "/candidates/1", "company", 1, null);
            fails(403, "GET", "/candidates/1", "company", 2, null);
            failsWithoutDataChange(
                    409,
                    "POST",
                    "/vacancies/1/applications",
                    "recruiter",
                    0,
                    "{\"candidate_id\":1}");
            failsWithoutDataChange(
                    409, "POST", "/applications/" + first + "/confirm-offer", "company", 1, null);
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/applications/" + first + "/reject",
                    "company",
                    1,
                    "{\"reason\":\"  \"}");
            assertEquals(
                    "proposed",
                    ok(200, "GET", "/applications/" + first, "recruiter", 0, null)
                            .get("status")
                            .asText());
            failsWithoutDataChange(
                    403, "POST", "/applications/" + first + "/accept", "company", 2, null);
            failsWithoutDataChange(
                    403, "POST", "/applications/" + first + "/accept", "recruiter", 0, null);
            failsWithoutDataChange(
                    403,
                    "POST",
                    "/applications/" + first + "/reject",
                    "recruiter",
                    0,
                    "{\"reason\":\"X\"}");
            failsWithoutDataChange(
                    403, "POST", "/applications/" + first + "/confirm-offer", "recruiter", 0, null);
            ok(
                    200,
                    "POST",
                    "/applications/" + first + "/reject",
                    "company",
                    1,
                    "{\"reason\":\" Не подходит \"}");
            JsonNode rejectedHistory =
                    ok(200, "GET", "/applications/" + first + "/history", "company", 1, null);
            assertEquals("Не подходит", rejectedHistory.get(1).get("reason").asText());
            assertEquals(2, rejectedHistory.size());
            assertEquals("proposed", rejectedHistory.get(1).get("from_status").asText());
            assertEquals("rejected", rejectedHistory.get(1).get("to_status").asText());
            assertEquals("company", rejectedHistory.get(1).get("actor_role").asText());
            assertEquals(1, rejectedHistory.get(1).get("actor_company_id").asInt());
            assertFalse(rejectedHistory.get(1).get("created_at").asText().isBlank());
            fails(403, "GET", "/applications/" + first + "/history", "company", 2, null);

            long second =
                    ok(
                                    201,
                                    "POST",
                                    "/vacancies/1/applications",
                                    "recruiter",
                                    0,
                                    "{\"candidate_id\":2}")
                            .get("application_id")
                            .asLong();
            failsWithoutDataChange(
                    403, "POST", "/applications/" + second + "/start", "company", 1, null);
            assertEquals(
                    0,
                    ok(200, "GET", "/applications/" + second + "/checklist", "recruiter", 0, null)
                            .size());
            assertEquals(
                    "accepted",
                    ok(200, "POST", "/applications/" + second + "/accept", "company", 1, null)
                            .get("status")
                            .asText());
            assertEquals(
                    "offer_confirmed",
                    ok(
                                    200,
                                    "POST",
                                    "/applications/" + second + "/confirm-offer",
                                    "company",
                                    1,
                                    null)
                            .get("status")
                            .asText());
            JsonNode checklist =
                    ok(200, "GET", "/applications/" + second + "/checklist", "recruiter", 0, null);
            assertEquals(4, checklist.size());
            assertEquals("разрешение на работу", checklist.get(0).get("item_name").asText());
            assertFalse(checklist.get(0).get("completed").asBoolean());
            fails(403, "GET", "/applications/" + second + "/checklist", "company", 1, null);
            failsWithoutDataChange(
                    409, "POST", "/applications/" + second + "/confirm-offer", "company", 1, null);
            assertEquals(
                    3,
                    count(
                            "SELECT COUNT(*) FROM application_history WHERE application_id = ?",
                            second));
            assertEquals(
                    4,
                    count(
                            "SELECT COUNT(*) FROM relocation_items WHERE application_id = ?",
                            second));
            long item = checklist.get(0).get("item_id").asLong();
            ok(
                    200,
                    "POST",
                    "/applications/" + second + "/checklist/" + item + "/complete",
                    "recruiter",
                    0,
                    null);
            ok(
                    200,
                    "POST",
                    "/applications/" + second + "/checklist/" + item + "/complete",
                    "recruiter",
                    0,
                    null);
            assertEquals(
                    4,
                    count(
                            "SELECT COUNT(*) FROM relocation_items WHERE application_id = ?",
                            second));
            assertEquals(
                    "started",
                    ok(200, "POST", "/applications/" + second + "/start", "recruiter", 0, null)
                            .get("status")
                            .asText());
            assertEquals(
                    "closed",
                    ok(200, "POST", "/vacancies/1/close", "recruiter", 0, null)
                            .get("status")
                            .asText());
            failsWithoutDataChange(409, "POST", "/vacancies/1/close", "recruiter", 0, null);
            fails(409, "GET", "/vacancies/1/matches", "recruiter", 0, null);
            failsWithoutDataChange(
                    409,
                    "POST",
                    "/vacancies/1/applications",
                    "recruiter",
                    0,
                    "{\"candidate_id\":3}");
            failsWithoutDataChange(
                    409, "POST", "/applications/" + first + "/accept", "company", 1, null);
            ok(
                    200,
                    "POST",
                    "/applications/"
                            + second
                            + "/checklist/"
                            + checklist.get(1).get("item_id").asLong()
                            + "/complete",
                    "recruiter",
                    0,
                    null);
            assertEquals(
                    4,
                    count(
                            "SELECT COUNT(*) FROM application_history WHERE application_id = ?",
                            second));
            assertEquals(2, count("SELECT COUNT(*) FROM applications WHERE vacancy_id=1"));
            JsonNode summary = ok(200, "GET", "/analytics/summary", "recruiter", 0, null);
            assertEquals(
                    json.readTree(
                            "{\"vacancies\":{\"open\":2,\"closed\":1},"
                                    + "\"applications\":{\"proposed\":0,\"accepted\":0,"
                                    + "\"rejected\":1,\"offer_confirmed\":0,\"started\":1}}"),
                    summary);
            JsonNode companySummary = ok(200, "GET", "/analytics/summary", "company", 2, null);
            assertEquals(
                    json.readTree(
                            "{\"vacancies\":{\"open\":1,\"closed\":0},"
                                    + "\"applications\":{\"proposed\":0,\"accepted\":0,"
                                    + "\"rejected\":0,\"offer_confirmed\":0,\"started\":0}}"),
                    companySummary);

            server.close();
            db.close();
            start(false);
            assertEquals(
                    "closed",
                    ok(200, "GET", "/vacancies/1", "recruiter", 0, null).get("status").asText());
            assertEquals(
                    "started",
                    ok(200, "GET", "/applications/" + second, "recruiter", 0, null)
                            .get("status")
                            .asText());
            assertEquals(
                    4,
                    ok(200, "GET", "/applications/" + second + "/history", "recruiter", 0, null)
                            .size());
            assertEquals(
                    4,
                    ok(200, "GET", "/applications/" + second + "/checklist", "recruiter", 0, null)
                            .size());
            assertEquals(
                    "Test",
                    ok(200, "GET", "/candidates/4", "recruiter", 0, null).get("name").asText());
        } finally {
            server.close();
        }
    }

    @Test
    void failedChecklistCreationRollsBackTransition() throws Exception {
        start(false);
        try {
            long id =
                    ok(
                                    201,
                                    "POST",
                                    "/vacancies/1/applications",
                                    "recruiter",
                                    0,
                                    "{\"candidate_id\":1}")
                            .get("application_id")
                            .asLong();
            ok(200, "POST", "/applications/" + id + "/accept", "company", 1, null);
            try (Connection connection = db.connect();
                    PreparedStatement statement =
                            connection.prepareStatement(
                                    """
                        INSERT INTO relocation_items(application_id, item_name, completed)
                        VALUES (?, 'жильё', FALSE)
                        """)) {
                statement.setLong(1, id);
                statement.executeUpdate();
            }
            failsWithoutDataChange(
                    500, "POST", "/applications/" + id + "/confirm-offer", "company", 1, null);
            assertEquals(
                    "accepted",
                    ok(200, "GET", "/applications/" + id, "recruiter", 0, null)
                            .get("status")
                            .asText());
            assertEquals(
                    2,
                    count("SELECT COUNT(*) FROM application_history WHERE application_id = ?", id));
            assertEquals(
                    1, count("SELECT COUNT(*) FROM relocation_items WHERE application_id = ?", id));
        } finally {
            server.close();
        }
    }

    @Test
    void parallelConfirmationCreatesOnlyFourItems() throws Exception {
        start(false);
        try {
            long id =
                    ok(
                                    201,
                                    "POST",
                                    "/vacancies/1/applications",
                                    "recruiter",
                                    0,
                                    "{\"candidate_id\":1}")
                            .get("application_id")
                            .asLong();
            ok(200, "POST", "/applications/" + id + "/accept", "company", 1, null);
            List<CompletableFuture<Integer>> requests = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                requests.add(
                        CompletableFuture.supplyAsync(
                                () -> {
                                    try {
                                        return request(
                                                        "POST",
                                                        "/applications/" + id + "/confirm-offer",
                                                        "company",
                                                        1,
                                                        null)
                                                .statusCode();
                                    } catch (Exception exception) {
                                        throw new RuntimeException(exception);
                                    }
                                }));
            }
            assertEquals(
                    List.of(200, 409),
                    requests.stream().map(CompletableFuture::join).sorted().toList());
            assertEquals(
                    4, count("SELECT COUNT(*) FROM relocation_items WHERE application_id = ?", id));
            assertEquals(
                    3,
                    count("SELECT COUNT(*) FROM application_history WHERE application_id = ?", id));
        } finally {
            server.close();
        }
    }

    @Test
    void optionalCsvAndVacancyAnalyticsRespectCompanyScope() throws Exception {
        start(false);
        try {
            ok(201, "POST", "/vacancies/1/applications", "recruiter", 0, "{\"candidate_id\":1}");
            long quotedCandidate =
                    ok(
                                    201,
                                    "POST",
                                    "/candidates",
                                    "recruiter",
                                    0,
                                    "{\"name\":\"Тест, \\\"Имя\\\"\","
                                            + "\"specialization\":\"Java\",\"experience_years\":2,"
                                            + "\"salary_expectation\":100000}")
                            .get("candidate_id")
                            .asLong();
            ok(
                    201,
                    "POST",
                    "/vacancies/1/applications",
                    "recruiter",
                    0,
                    "{\"candidate_id\":" + quotedCandidate + "}");
            ok(201, "POST", "/vacancies/2/applications", "recruiter", 0, "{\"candidate_id\":1}");
            JsonNode count = ok(200, "GET", "/analytics/vacancies", "company", 1, null);
            assertEquals(1, count.size());
            assertEquals(2, count.get(0).get("application_count").asInt());
            assertEquals(2, ok(200, "GET", "/analytics/vacancies", "recruiter", 0, null).size());
            HttpResponse<String> csv =
                    request("GET", "/vacancies/1/applications/export.csv", "company", 1, null);
            assertEquals(200, csv.statusCode());
            assertTrue(csv.headers().firstValue("content-type").orElse("").contains("text/csv"));
            assertTrue(
                    csv.body().startsWith("application_id,candidate_id,candidate_name,status\n"));
            assertTrue(csv.body().contains("\"Иван\",\"proposed\""));
            assertTrue(csv.body().contains("\"Тест, \"\"Имя\"\"\",\"proposed\""));
            fails(403, "GET", "/vacancies/1/applications/export.csv", "company", 2, null);
        } finally {
            server.close();
        }
    }

    @Test
    void positiveFractionalAmountsPersist() throws Exception {
        start(false);
        try {
            JsonNode vacancy =
                    ok(
                            201,
                            "POST",
                            "/vacancies",
                            "company",
                            1,
                            "{\"title\":\"Тест\",\"specialization\":\"QA\","
                                    + "\"min_experience_years\":0,\"salary_budget_max\":0.001}");
            JsonNode candidate =
                    ok(
                            201,
                            "POST",
                            "/candidates",
                            "recruiter",
                            0,
                            "{\"name\":\"Тест\",\"specialization\":\"QA\","
                                    + "\"experience_years\":0,\"salary_expectation\":0.001}");
            assertEquals(
                    0,
                    vacancy.get("salary_budget_max")
                            .decimalValue()
                            .compareTo(new java.math.BigDecimal("0.001")));
            assertEquals(
                    0,
                    candidate
                            .get("salary_expectation")
                            .decimalValue()
                            .compareTo(new java.math.BigDecimal("0.001")));
            JsonNode small =
                    ok(
                            201,
                            "POST",
                            "/candidates",
                            "recruiter",
                            0,
                            "{\"name\":\"Малое значение\",\"specialization\":\"QA\","
                                    + "\"experience_years\":0,"
                                    + "\"salary_expectation\":0.0000000000000000001}");
            assertEquals(
                    0,
                    small.get("salary_expectation")
                            .decimalValue()
                            .compareTo(new java.math.BigDecimal("0.0000000000000000001")));
            JsonNode precise =
                    ok(
                            201,
                            "POST",
                            "/candidates",
                            "recruiter",
                            0,
                            "{\"name\":\"Точное значение\",\"specialization\":\"QA\","
                                    + "\"experience_years\":0,"
                                    + "\"salary_expectation\":0.123456789012345678901}");
            assertEquals(
                    0,
                    precise.get("salary_expectation")
                            .decimalValue()
                            .compareTo(new java.math.BigDecimal("0.123456789012345678901")));
            long boundaryVacancy =
                    ok(
                                    201,
                                    "POST",
                                    "/vacancies",
                                    "company",
                                    1,
                                    "{\"title\":\"Проверка границы\",\"specialization\":\"QA\","
                                            + "\"min_experience_years\":0,"
                                            + "\"salary_budget_max\":100000}")
                            .get("vacancy_id")
                            .asLong();
            long boundaryCandidate =
                    ok(
                                    201,
                                    "POST",
                                    "/candidates",
                                    "recruiter",
                                    0,
                                    "{\"name\":\"Выше бюджета\",\"specialization\":\"QA\","
                                            + "\"experience_years\":0,"
                                            + "\"salary_expectation\":100000.00000000001}")
                            .get("candidate_id")
                            .asLong();
            JsonNode results =
                    ok(
                            200,
                            "GET",
                            "/vacancies/" + boundaryVacancy + "/matches",
                            "recruiter",
                            0,
                            null);
            for (JsonNode result : results) {
                if (result.get("candidate_id").asLong() == boundaryCandidate) {
                    assertEquals(2, result.get("total_score").asInt());
                    assertFalse(result.get("criteria").get(2).get("matched").asBoolean());
                    return;
                }
            }
            fail("Созданный кандидат отсутствует в подборе");
        } finally {
            server.close();
        }
    }

    @Test
    void unrepresentablePositiveAmountsReturnValidationErrorWithoutChangingData() throws Exception {
        start(false);
        try {
            List<String> unexpected = new ArrayList<>();
            for (String amount : List.of("1e131072", "1e-16384")) {
                for (String entity : List.of("vacancy", "candidate")) {
                    String path = entity.equals("vacancy") ? "/vacancies" : "/candidates";
                    String role = entity.equals("vacancy") ? "company" : "recruiter";
                    int company = entity.equals("vacancy") ? 1 : 0;
                    String field =
                            entity.equals("vacancy") ? "salary_budget_max" : "salary_expectation";
                    String body =
                            entity.equals("vacancy")
                                    ? "{\"title\":\"Тест\",\"specialization\":\"Java\","
                                            + "\"min_experience_years\":0,\"salary_budget_max\":"
                                            + amount
                                            + "}"
                                    : "{\"name\":\"Тест\",\"specialization\":\"Java\","
                                            + "\"experience_years\":0,\"salary_expectation\":"
                                            + amount
                                            + "}";
                    Map<String, List<String>> before = snapshotRows();
                    HttpResponse<String> response = request("POST", path, role, company, body);
                    assertEquals(before, snapshotRows(), field + "=" + amount + " изменил данные");
                    if (response.statusCode() != 400) {
                        unexpected.add(
                                field
                                        + "="
                                        + amount
                                        + " -> HTTP "
                                        + response.statusCode()
                                        + ": "
                                        + response.body());
                        continue;
                    }
                    JsonNode error = json.readTree(response.body());
                    assertEquals("VALIDATION_ERROR", error.path("error").asText());
                    assertTrue(error.path("details").isArray());
                    assertTrue(error.path("details").findValuesAsText("field").contains(field));
                }
            }
            assertTrue(unexpected.isEmpty(), String.join("\n", unexpected));
        } finally {
            server.close();
        }
    }

    @Test
    void malformedJsonAndHeadersDoNotCreateData() throws Exception {
        start(false);
        try {
            long before = count("SELECT COUNT(*) FROM candidates");
            String valid =
                    "{\"name\":\"Тест\",\"specialization\":\"Java\","
                            + "\"experience_years\":0,\"salary_expectation\":1}";
            failsWithoutDataChange(400, "POST", "/candidates", null, 0, valid);
            failsWithoutDataChange(400, "POST", "/candidates", "unknown", 0, valid);
            failsWithoutDataChange(400, "POST", "/vacancies", "company", 0, "{}");
            failsWithoutDataChange(403, "POST", "/vacancies", "company", 999, "{}");
            failsWithoutDataChange(400, "POST", "/candidates", "recruiter", 0, "{broken");
            failsWithoutDataChange(400, "POST", "/candidates", "recruiter", 0, valid + " trailing");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/candidates",
                    "recruiter",
                    0,
                    "{\"name\":\"Первое\",\"name\":\"Второе\","
                            + "\"specialization\":\"Java\",\"experience_years\":0,"
                            + "\"salary_expectation\":1}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/candidates",
                    "recruiter",
                    0,
                    "{\"name\":\"Тест\",\"specialization\":\"Java\","
                            + "\"experience_years\":null,\"salary_expectation\":1}");
            failsWithoutDataChange(
                    400,
                    "POST",
                    "/candidates",
                    "recruiter",
                    0,
                    "{\"name\":\"Тест\",\"specialization\":\"Java\","
                            + "\"experience_years\":0,\"salary_expectation\":\"1\"}");
            JsonNode allErrors =
                    ok(
                            400,
                            "POST",
                            "/candidates",
                            "recruiter",
                            0,
                            "{\"name\":\" \",\"specialization\":\"\","
                                    + "\"experience_years\":-1,\"salary_expectation\":0}");
            assertEquals(4, allErrors.get("details").size());
            assertEquals(before, count("SELECT COUNT(*) FROM candidates"));
        } finally {
            server.close();
        }
    }

    @Test
    void longTextHasNoUnspecifiedLengthLimit() throws Exception {
        start(false);
        try {
            String name = "Т".repeat(300);
            JsonNode candidate =
                    ok(
                            201,
                            "POST",
                            "/candidates",
                            "recruiter",
                            0,
                            "{\"name\":\""
                                    + name
                                    + "\",\"specialization\":\"Java\",\"experience_years\":0,"
                                    + "\"salary_expectation\":1}");
            assertEquals(name, candidate.get("name").asText());
        } finally {
            server.close();
        }
    }

    private static List<Integer> ids(JsonNode matches) {
        List<Integer> result = new ArrayList<>();
        for (JsonNode match : matches) {
            result.add(match.get("candidate_id").asInt());
        }
        return result;
    }

    private static List<Integer> scores(JsonNode matches) {
        List<Integer> result = new ArrayList<>();
        for (JsonNode match : matches) {
            result.add(match.get("total_score").asInt());
        }
        return result;
    }
}
