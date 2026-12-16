package org.team13.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.team13.db.Database;
import org.team13.http.exceptions.ApiException;
import org.team13.http.exceptions.NotFoundException;
import org.team13.http.exceptions.ValidationException;
import org.team13.security.Actor;
import org.team13.service.AnalyticsService;
import org.team13.service.ApplicationService;
import org.team13.service.CandidateService;
import org.team13.service.RelocationService;
import org.team13.service.VacancyService;

public final class ApiServer implements AutoCloseable {
    public static final int DEFAULT_HTTP_THREADS = 8;
    public static final int DEFAULT_HTTP_QUEUE_SIZE = 64;

    @FunctionalInterface
    private interface Action {
        Object run(Actor actor, Matcher path, String body) throws SQLException;
    }

    private record Route(String method, Pattern path, int status, Action action) {}

    private record Csv(String value) {}

    private final HttpServer server;
    private final ExecutorService executor;
    private final Database db;
    private final ObjectMapper json =
            new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    private final List<Route> routes = new ArrayList<>();

    public ApiServer(Database db, int port) throws IOException {
        this(db, port, DEFAULT_HTTP_THREADS, DEFAULT_HTTP_QUEUE_SIZE);
    }

    public ApiServer(Database db, int port, int threads, int queueSize) throws IOException {
        this.db = db;
        VacancyService vacancies = new VacancyService(db);
        CandidateService candidates = new CandidateService(db);
        ApplicationService applications = new ApplicationService(db);
        RelocationService relocation = new RelocationService(db);
        AnalyticsService analytics = new AnalyticsService(db);
        executor =
                new ThreadPoolExecutor(
                        threads,
                        threads,
                        0,
                        TimeUnit.MILLISECONDS,
                        new ArrayBlockingQueue<>(queueSize),
                        new ThreadPoolExecutor.CallerRunsPolicy());
        server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(executor);
        add("GET", "/vacancies", 200, (actor, path, body) -> vacancies.list(actor));
        add("POST", "/vacancies", 201, (actor, path, body) -> vacancies.create(actor, body));
        add(
                "GET",
                "/vacancies/(\\d+)",
                200,
                (actor, path, body) -> vacancies.get(actor, number(path.group(1))));
        add(
                "GET",
                "/vacancies/(\\d+)/matches",
                200,
                (actor, path, body) -> vacancies.matches(actor, number(path.group(1))));
        add(
                "GET",
                "/vacancies/(\\d+)/applications",
                200,
                (actor, path, body) -> applications.listByVacancy(actor, number(path.group(1))));
        add(
                "GET",
                "/vacancies/(\\d+)/applications/export\\.csv",
                200,
                (actor, path, body) ->
                        new Csv(applications.exportCsv(actor, number(path.group(1)))));
        add(
                "POST",
                "/vacancies/(\\d+)/applications",
                201,
                (actor, path, body) -> applications.propose(actor, number(path.group(1)), body));
        add(
                "POST",
                "/vacancies/(\\d+)/close",
                200,
                (actor, path, body) -> vacancies.close(actor, number(path.group(1))));
        add("GET", "/candidates", 200, (actor, path, body) -> candidates.list(actor));
        add("POST", "/candidates", 201, (actor, path, body) -> candidates.create(actor, body));
        add(
                "GET",
                "/candidates/(\\d+)",
                200,
                (actor, path, body) -> candidates.get(actor, number(path.group(1))));
        add(
                "GET",
                "/applications/(\\d+)",
                200,
                (actor, path, body) -> applications.get(actor, number(path.group(1))));
        for (String action : List.of("accept", "reject", "confirm-offer", "start")) {
            add(
                    "POST",
                    "/applications/(\\d+)/" + action,
                    200,
                    (actor, path, body) ->
                            applications.transition(actor, number(path.group(1)), action, body));
        }
        add(
                "GET",
                "/applications/(\\d+)/history",
                200,
                (actor, path, body) -> applications.history(actor, number(path.group(1))));
        add(
                "GET",
                "/applications/(\\d+)/checklist",
                200,
                (actor, path, body) -> relocation.checklist(actor, number(path.group(1))));
        add(
                "POST",
                "/applications/(\\d+)/checklist/(\\d+)/complete",
                200,
                (actor, path, body) ->
                        relocation.complete(actor, number(path.group(1)), number(path.group(2))));
        add("GET", "/analytics/summary", 200, (actor, path, body) -> analytics.summary(actor));
        add("GET", "/analytics/vacancies", 200, (actor, path, body) -> analytics.byVacancy(actor));
        server.createContext("/", this::handle);
    }

    private void add(String method, String path, int status, Action action) {
        routes.add(new Route(method, Pattern.compile("^" + path + "$"), status, action));
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        try {
            server.stop(0);
        } finally {
            executor.shutdownNow();
        }
    }

    private static long number(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException exception) {
            throw new ValidationException("id", "Числовой ID слишком велик");
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            boolean knownPath = false;
            for (Route route : routes) {
                Matcher match = route.path.matcher(path);
                if (!match.matches()) {
                    continue;
                }
                knownPath = true;
                if (!route.method.equals(exchange.getRequestMethod())) {
                    continue;
                }
                Actor actor = Actor.from(exchange, db);
                String body =
                        new String(
                                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                send(exchange, route.status, route.action.run(actor, match, body));
                return;
            }
            if (knownPath) {
                throw new ApiException(405, "METHOD_NOT_ALLOWED", "Метод не поддерживается");
            }
            throw new NotFoundException("Маршрут не найден");
        } catch (ApiException exception) {
            send(
                    exchange,
                    exception.status(),
                    Map.of(
                            "error",
                            exception.code(),
                            "message",
                            exception.getMessage(),
                            "details",
                            exception.details()));
        } catch (Exception exception) {
            System.err.println("Ошибка обработки запроса: " + exception.getClass().getSimpleName());
            send(
                    exchange,
                    500,
                    Map.of(
                            "error",
                            "INTERNAL_ERROR",
                            "message",
                            "Внутренняя ошибка сервера",
                            "details",
                            List.of()));
        } finally {
            exchange.close();
        }
    }

    private void send(HttpExchange exchange, int status, Object result) throws IOException {
        if (result instanceof Csv csv) {
            byte[] bytes = csv.value().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/csv; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            return;
        }
        byte[] bytes = json.writeValueAsBytes(result);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
