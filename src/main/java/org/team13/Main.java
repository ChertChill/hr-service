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
        boolean reset = Boolean.parseBoolean(setting("APP_RESET_DB", "false"));
        for (String arg : args) if ("--reset".equals(arg)) reset = true;
        Database db = new Database(url, user, password);
        // Обычный запуск сохраняет данные. Сброс включается только явно.
        db.initialize(reset);
        ApiServer server = new ApiServer(db, port);
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        server.start();
        System.out.println("Team13 Hiring Service API: http://localhost:" + server.port());
    }

    private static String setting(String key, String fallback) {
        // Параметр JVM позволяет переопределить значение из окружения для одного запуска.
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
