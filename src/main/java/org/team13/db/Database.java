package org.team13.db;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

public final class Database implements AutoCloseable {
    public static final int DEFAULT_POOL_SIZE = 10;

    @FunctionalInterface
    public interface SqlWork<T> {
        T run(Connection connection) throws SQLException;
    }

    private final PgConnectionPool pool;

    public Database(String url, String user, String password) {
        this(url, user, password, DEFAULT_POOL_SIZE);
    }

    public Database(String url, String user, String password, int poolSize) {
        if (!url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("Нужен JDBC URL PostgreSQL");
        }
        if (poolSize < 1) {
            throw new IllegalArgumentException("Размер пула PostgreSQL должен быть положительным");
        }
        pool = new PgConnectionPool(url, user, password, poolSize);
    }

    public Connection connect() throws SQLException {
        return pool.connect();
    }

    @Override
    public void close() {
        pool.close();
    }

    public <T> T read(SqlWork<T> work) throws SQLException {
        try (Connection connection = connect()) {
            return work.run(connection);
        }
    }

    public <T> T write(SqlWork<T> work) throws SQLException {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    public void initialize(boolean reset) throws SQLException, IOException {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                if (reset) {
                    try (Statement statement = connection.createStatement()) {
                        for (String table :
                                new String[] {
                                    "relocation_items",
                                    "application_history",
                                    "applications",
                                    "candidates",
                                    "vacancies",
                                    "companies"
                                }) {
                            statement.execute("DROP TABLE IF EXISTS " + table);
                        }
                    }
                }
                try (InputStream input = Database.class.getResourceAsStream("/schema.sql")) {
                    if (input == null) {
                        throw new IOException("schema.sql не найден");
                    }
                    String schema = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    try (Statement statement = connection.createStatement()) {
                        for (String sql : schema.split(";")) {
                            if (!sql.isBlank()) {
                                statement.execute(sql.trim());
                            }
                        }
                    }
                }
                widenLegacySalaryColumns(connection);
                DemoData.seed(connection);
                connection.commit();
            } catch (SQLException | IOException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    private static void widenLegacySalaryColumns(Connection connection) throws SQLException {
        for (String[] column :
                new String[][] {
                    {"vacancies", "salary_budget_max"},
                    {"candidates", "salary_expectation"}
                }) {
            try (PreparedStatement check =
                    connection.prepareStatement(
                            """
                    SELECT numeric_precision IS NOT NULL OR numeric_scale IS NOT NULL
                    FROM information_schema.columns
                    WHERE table_schema = current_schema() AND table_name = ? AND column_name = ?
                    """)) {
                check.setString(1, column[0]);
                check.setString(2, column[1]);
                try (ResultSet resultSet = check.executeQuery()) {
                    if (resultSet.next() && resultSet.getBoolean(1)) {
                        try (Statement alter = connection.createStatement()) {
                            alter.execute(
                                    "ALTER TABLE "
                                            + column[0]
                                            + " ALTER COLUMN "
                                            + column[1]
                                            + " TYPE NUMERIC");
                        }
                    }
                }
            }
        }
    }
}
