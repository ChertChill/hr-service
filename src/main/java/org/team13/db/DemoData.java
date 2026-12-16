package org.team13.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

final class DemoData {
    private DemoData() {}

    static void seed(Connection connection) throws SQLException {
        if (empty(connection, "companies")) {
            try (PreparedStatement statement =
                    connection.prepareStatement("INSERT INTO companies(name) VALUES (?)")) {
                for (String name : List.of("Альфа", "Бета")) {
                    statement.setString(1, name);
                    statement.executeUpdate();
                }
            }
        }

        String now = Instant.now().toString();
        if (empty(connection, "vacancies")) {
            try (PreparedStatement statement =
                    connection.prepareStatement(
                            """
                    INSERT INTO vacancies
                        (company_id, title, specialization, min_experience_years,
                         salary_budget_max, status, created_at)
                    VALUES (?, ?, ?, ?, ?, 'open', ?)
                    """)) {
                vacancy(statement, 1, "Java-разработчик", "Java", 3, 200000, now);
                vacancy(statement, 2, "QA-инженер", "QA", 2, 150000, now);
            }
        }

        if (empty(connection, "candidates")) {
            try (PreparedStatement statement =
                    connection.prepareStatement(
                            """
                    INSERT INTO candidates(name, specialization, experience_years,
                                           salary_expectation, created_at)
                    VALUES (?, ?, ?, ?, ?)
                    """)) {
                candidate(statement, "Иван", "Java", 4, 180000, now);
                candidate(statement, "Анна", "Java", 1, 190000, now);
                candidate(statement, "Олег", "QA", 1, 230000, now);
            }
        }
    }

    private static boolean empty(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rows =
                        statement.executeQuery(
                                "SELECT NOT EXISTS (SELECT 1 FROM %s)".formatted(table))) {
            rows.next();
            return rows.getBoolean(1);
        }
    }

    private static void vacancy(
            PreparedStatement statement,
            long companyId,
            String title,
            String specialization,
            int years,
            int salary,
            String now)
            throws SQLException {
        statement.setLong(1, companyId);
        statement.setString(2, title);
        statement.setString(3, specialization);
        statement.setInt(4, years);
        statement.setInt(5, salary);
        statement.setString(6, now);
        statement.executeUpdate();
    }

    private static void candidate(
            PreparedStatement statement,
            String name,
            String specialization,
            int years,
            int salary,
            String now)
            throws SQLException {
        statement.setString(1, name);
        statement.setString(2, specialization);
        statement.setInt(3, years);
        statement.setInt(4, salary);
        statement.setString(5, now);
        statement.executeUpdate();
    }
}
