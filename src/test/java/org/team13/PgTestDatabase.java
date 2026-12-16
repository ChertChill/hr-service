package org.team13;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.team13.db.Database;

/** Отдельная схема PostgreSQL для каждого теста; рабочие таблицы не затрагиваются. */
public final class PgTestDatabase implements AutoCloseable {
    private final String url = setting("TEST_DB_URL", "jdbc:postgresql://localhost:55432/team13");
    private final String user = setting("TEST_DB_USER", "team13");
    private final String password = setting("TEST_DB_PASSWORD", "team13");
    private final String schema = "test_" + UUID.randomUUID().toString().replace("-", "");

    public PgTestDatabase() throws SQLException {
        if (!url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("Тесты требуют PostgreSQL");
        }
        try (Connection connection = DriverManager.getConnection(url, user, password);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
        }
    }

    public Database database() {
        return new Database(
                url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
    }

    @Override
    public void close() throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, user, password);
                Statement statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private static String setting(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
