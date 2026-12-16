package org.team13;

import org.team13.db.Database;
import org.team13.http.ApiServer;

public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        String url = setting("DB_URL", "jdbc:postgresql://localhost:55432/team13");
        String user = setting("DB_USER", "team13");
        String password = setting("DB_PASSWORD", "team13");
        int port = Integer.parseInt(setting("APP_PORT", "8080"));
        int httpThreads = positiveSetting("APP_HTTP_THREADS", ApiServer.DEFAULT_HTTP_THREADS);
        int httpQueueSize =
                positiveSetting("APP_HTTP_QUEUE_SIZE", ApiServer.DEFAULT_HTTP_QUEUE_SIZE);
        int dbPoolSize = positiveSetting("DB_POOL_SIZE", Database.DEFAULT_POOL_SIZE);
        boolean reset = Boolean.parseBoolean(setting("APP_RESET_DB", "false"));
        for (String arg : args) {
            if ("--reset".equals(arg)) {
                reset = true;
            }
        }
        Database db = new Database(url, user, password, dbPoolSize);
        ApiServer server;
        try {
            db.initialize(reset);
            server = new ApiServer(db, port, httpThreads, httpQueueSize);
        } catch (Exception | Error failure) {
            db.close();
            throw failure;
        }
        Runnable shutdown =
                () -> {
                    try {
                        server.close();
                    } finally {
                        db.close();
                    }
                };
        try {
            server.start();
            Runtime.getRuntime().addShutdownHook(new Thread(shutdown, "hiring-shutdown"));
        } catch (RuntimeException | Error failure) {
            shutdown.run();
            throw failure;
        }
        System.out.println("Team13 Hiring Service API: http://localhost:" + server.port());
    }

    private static String setting(String key, String fallback) {
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) {
            value = System.getenv(key);
        }
        return value == null || value.isBlank() ? fallback : value;
    }

    private static int positiveSetting(String key, int fallback) {
        String message = key + " должен быть положительным целым числом";
        int value;
        try {
            value = Integer.parseInt(setting(key, Integer.toString(fallback)));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(message, invalid);
        }
        if (value < 1) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }
}
