package org.team13.db;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;

public final class Database {
    @FunctionalInterface
    public interface SqlWork<T> {
        T run(Connection connection) throws SQLException;
    }

    private final String url;
    private final String user;
    private final String password;

    public Database(String url, String user, String password) {
        if (!url.startsWith("jdbc:postgresql:")) throw new IllegalArgumentException("Нужен JDBC URL PostgreSQL");
        this.url = url;
        this.user = user;
        this.password = password;
    }

    public Connection connect() throws SQLException { return DriverManager.getConnection(url, user, password); }

    public <T> T read(SqlWork<T> work) throws SQLException {
        try (Connection connection = connect()) {
            return work.run(connection);
        }
    }

    // Все записи одной операции используют одно соединение и фиксируются вместе.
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

    // Создание схемы, миграция и начальные данные фиксируются одной транзакцией.
    public void initialize(boolean reset) throws SQLException, IOException {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                if (reset) {
                    try (Statement statement = connection.createStatement()) {
                        for (String table : new String[]{"relocation_items", "application_history", "applications", "candidates", "vacancies", "companies"})
                            statement.execute("DROP TABLE IF EXISTS " + table);
                    }
                }
                try (InputStream input = Database.class.getResourceAsStream("/schema.sql")) {
                    if (input == null) throw new IOException("schema.sql не найден");
                    String schema = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    try (Statement statement = connection.createStatement()) {
                        for (String sql : schema.split(";")) if (!sql.isBlank()) statement.execute(sql.trim());
                    }
                }
                widenLegacySalaryColumns(connection);
                seed(connection);
                connection.commit();
            } catch (SQLException | IOException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    // CREATE TABLE IF NOT EXISTS не меняет тип столбца в уже существующей таблице.
    private static void widenLegacySalaryColumns(Connection connection) throws SQLException {
        for (String[] column : new String[][]{
                {"vacancies", "salary_budget_max"},
                {"candidates", "salary_expectation"}
        }) {
            try (PreparedStatement check = connection.prepareStatement("""
                    SELECT numeric_precision IS NOT NULL OR numeric_scale IS NOT NULL
                    FROM information_schema.columns
                    WHERE table_schema = current_schema() AND table_name = ? AND column_name = ?
                    """)) {
                check.setString(1, column[0]);
                check.setString(2, column[1]);
                try (ResultSet result = check.executeQuery()) {
                    if (result.next() && result.getBoolean(1)) {
                        try (Statement alter = connection.createStatement()) {
                            alter.execute("ALTER TABLE " + column[0] + " ALTER COLUMN " + column[1] + " TYPE NUMERIC");
                        }
                    }
                }
            }
        }
    }

    private static boolean empty(Connection c, String table) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            r.next(); return r.getLong(1) == 0;
        }
    }

    // Учебные записи заполняют только пустые таблицы и не перезаписывают сохранённые карточки.
    private static void seed(Connection c) throws SQLException {
        if (empty(c, "companies")) {
            try (PreparedStatement s = c.prepareStatement("INSERT INTO companies(name) VALUES (?)")) {
                for (String name : new String[]{"Альфа", "Бета"}) { s.setString(1, name); s.executeUpdate(); }
            }
        }
        String now = Instant.now().toString();
        if (empty(c, "vacancies")) {
            try (PreparedStatement s = c.prepareStatement("INSERT INTO vacancies(company_id,title,specialization,min_experience_years,salary_budget_max,status,created_at) VALUES (?,?,?,?,?,'open',?)")) {
                vacancy(s, 1, "Java-разработчик", "Java", 3, 200000, now);
                vacancy(s, 2, "QA-инженер", "QA", 2, 150000, now);
            }
        }
        if (empty(c, "candidates")) {
            try (PreparedStatement s = c.prepareStatement("INSERT INTO candidates(name,specialization,experience_years,salary_expectation,created_at) VALUES (?,?,?,?,?)")) {
                candidate(s, "Иван", "Java", 4, 180000, now);
                candidate(s, "Анна", "Java", 1, 190000, now);
                candidate(s, "Олег", "QA", 1, 230000, now);
            }
        }
    }

    private static void vacancy(PreparedStatement s, long company, String title, String spec, int years, int salary, String now) throws SQLException {
        s.setLong(1, company); s.setString(2, title); s.setString(3, spec); s.setInt(4, years); s.setInt(5, salary); s.setString(6, now); s.executeUpdate();
    }

    private static void candidate(PreparedStatement s, String name, String spec, int years, int salary, String now) throws SQLException {
        s.setString(1, name); s.setString(2, spec); s.setInt(3, years); s.setInt(4, salary); s.setString(5, now); s.executeUpdate();
    }
}
