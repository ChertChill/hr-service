package org.team13;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.team13.db.Database;
import org.team13.http.ApiServer;
import org.junit.jupiter.api.Test;

class ChecklistPersistenceTest {
    private final HttpClient client = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();
    private PgTestDatabase fixture;
    private Database db;
    private ApiServer server;

    @Test
    void checklistRulesAndEverySavedRowSurviveApplicationRestart() throws Exception {
        fixture = new PgTestDatabase();
        try {
            db = fixture.database();
            db.initialize(false);
            startServer();

            JsonNode vacancy =
                    ok(
                            201,
                            "POST",
                            "/vacancies",
                            "company",
                            1,
                            "{\"title\":\"Тестовая вакансия\","
                                    + "\"specialization\":\"Java\",\"min_experience_years\":1,"
                                    + "\"salary_budget_max\":120000}");
            JsonNode candidate =
                    ok(
                            201,
                            "POST",
                            "/candidates",
                            "recruiter",
                            0,
                            "{\"name\":\"Тестовый кандидат\","
                                    + "\"specialization\":\"Java\",\"experience_years\":2,"
                                    + "\"salary_expectation\":100000}");
            long rejected = propose(1, 1);
            assertEquals(
                    0,
                    ok(200, "GET", "/applications/" + rejected + "/checklist", "recruiter", 0, null)
                            .size());
            ok(
                    200,
                    "POST",
                    "/applications/" + rejected + "/reject",
                    "company",
                    1,
                    "{\"reason\":\"Учебный отказ\"}");
            assertEquals(
                    0,
                    ok(200, "GET", "/applications/" + rejected + "/checklist", "recruiter", 0, null)
                            .size());

            long hired = propose(1, 2);
            assertEquals(
                    0,
                    ok(200, "GET", "/applications/" + hired + "/checklist", "recruiter", 0, null)
                            .size());
            ok(200, "POST", "/applications/" + hired + "/accept", "company", 1, null);
            assertEquals(
                    0,
                    ok(200, "GET", "/applications/" + hired + "/checklist", "recruiter", 0, null)
                            .size());
            ok(200, "POST", "/applications/" + hired + "/confirm-offer", "company", 1, null);
            JsonNode items =
                    ok(200, "GET", "/applications/" + hired + "/checklist", "recruiter", 0, null);
            assertEquals(
                    List.of("разрешение на работу", "виза", "жильё", "первичное обустройство"),
                    names(items));
            for (JsonNode item : items) {
                assertFalse(item.get("completed").asBoolean());
                assertTrue(item.get("completed_at").isNull());
            }
            Map<String, List<String>> beforeRepeatOffer = snapshot();
            ok(409, "POST", "/applications/" + hired + "/confirm-offer", "company", 1, null);
            assertEquals(beforeRepeatOffer, snapshot());
            ok(403, "GET", "/applications/" + hired + "/checklist", "company", 1, null);
            ok(
                    403,
                    "POST",
                    "/applications/"
                            + hired
                            + "/checklist/"
                            + items.get(0).get("item_id").asLong()
                            + "/complete",
                    "company",
                    1,
                    null);
            ok(
                    404,
                    "POST",
                    "/applications/" + hired + "/checklist/99999/complete",
                    "recruiter",
                    0,
                    null);

            // Выход разрешён при четырёх невыполненных пунктах.
            ok(200, "POST", "/applications/" + hired + "/start", "recruiter", 0, null);
            long firstItem = items.get(0).get("item_id").asLong();
            JsonNode afterStart =
                    ok(
                            200,
                            "POST",
                            "/applications/" + hired + "/checklist/" + firstItem + "/complete",
                            "recruiter",
                            0,
                            null);
            assertTrue(afterStart.get("completed").asBoolean());
            Instant.parse(afterStart.get("completed_at").asText());
            ok(200, "POST", "/vacancies/1/close", "recruiter", 0, null);
            long secondItem = items.get(1).get("item_id").asLong();
            JsonNode afterClose =
                    ok(
                            200,
                            "POST",
                            "/applications/" + hired + "/checklist/" + secondItem + "/complete",
                            "recruiter",
                            0,
                            null);
            JsonNode repeatComplete =
                    ok(
                            200,
                            "POST",
                            "/applications/" + hired + "/checklist/" + secondItem + "/complete",
                            "recruiter",
                            0,
                            null);
            assertEquals(afterClose, repeatComplete);
            assertEquals(
                    4,
                    ok(200, "GET", "/applications/" + hired + "/checklist", "recruiter", 0, null)
                            .size());

            // Пункт другой кандидатуры нельзя отметить через этот application_id.
            long other = propose(2, 1);
            ok(200, "POST", "/applications/" + other + "/accept", "company", 2, null);
            ok(200, "POST", "/applications/" + other + "/confirm-offer", "company", 2, null);
            long foreignItem =
                    ok(200, "GET", "/applications/" + other + "/checklist", "recruiter", 0, null)
                            .get(0)
                            .get("item_id")
                            .asLong();
            ok(
                    404,
                    "POST",
                    "/applications/" + hired + "/checklist/" + foreignItem + "/complete",
                    "recruiter",
                    0,
                    null);

            Map<String, List<String>> beforeRestart = snapshot();
            JsonNode summaryBefore = ok(200, "GET", "/analytics/summary", "recruiter", 0, null);
            JsonNode checklistBefore =
                    ok(200, "GET", "/applications/" + hired + "/checklist", "recruiter", 0, null);
            server.close();
            server = null;

            // Main при каждом запуске снова вызывает initialize(false).
            db.close();
            db = fixture.database();
            db.initialize(false);
            startServer();
            assertEquals(
                    beforeRestart, snapshot(), "Все значения строк и полей БД должны совпадать");
            assertEquals(summaryBefore, ok(200, "GET", "/analytics/summary", "recruiter", 0, null));
            assertEquals(
                    checklistBefore,
                    ok(200, "GET", "/applications/" + hired + "/checklist", "recruiter", 0, null));
            assertEquals(
                    vacancy.get("vacancy_id").asLong(),
                    ok(
                                    200,
                                    "GET",
                                    "/vacancies/" + vacancy.get("vacancy_id").asLong(),
                                    "recruiter",
                                    0,
                                    null)
                            .get("vacancy_id")
                            .asLong());
            assertEquals(
                    candidate.get("name").asText(),
                    ok(
                                    200,
                                    "GET",
                                    "/candidates/" + candidate.get("candidate_id").asLong(),
                                    "recruiter",
                                    0,
                                    null)
                            .get("name")
                            .asText());
            assertEquals(
                    "closed",
                    ok(200, "GET", "/vacancies/1", "recruiter", 0, null).get("status").asText());
            assertEquals(
                    "started",
                    ok(200, "GET", "/applications/" + hired, "recruiter", 0, null)
                            .get("status")
                            .asText());
            assertEquals(
                    4,
                    ok(200, "GET", "/applications/" + hired + "/history", "recruiter", 0, null)
                            .size());
            assertEquals(
                    "Учебный отказ",
                    ok(200, "GET", "/applications/" + rejected + "/history", "recruiter", 0, null)
                            .get(1)
                            .get("reason")
                            .asText());
        } finally {
            if (server != null) {
                server.close();
            }
            if (db != null) {
                db.close();
            }
            fixture.close();
        }
    }

    private void startServer() throws Exception {
        server = new ApiServer(db, 0);
        server.start();
    }

    private long propose(long vacancy, long candidate) throws Exception {
        return ok(
                        201,
                        "POST",
                        "/vacancies/" + vacancy + "/applications",
                        "recruiter",
                        0,
                        "{\"candidate_id\":" + candidate + "}")
                .get("application_id")
                .asLong();
    }

    private JsonNode ok(
            int expected, String method, String path, String role, int company, String body)
            throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path))
                        .header("X-Role", role);
        if (company > 0) {
            request.header("X-Company-Id", Integer.toString(company));
        }
        request.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response =
                client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.body());
        return json.readTree(response.body());
    }

    private Map<String, List<String>> snapshot() throws Exception {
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
        assertNotNull(result.get("relocation_items"));
        return result;
    }

    private static List<String> names(JsonNode items) {
        List<String> names = new ArrayList<>();
        for (JsonNode item : items) {
            names.add(item.get("item_name").asText());
        }
        return names;
    }
}
