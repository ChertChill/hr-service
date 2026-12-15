package org.team13.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import org.team13.PgTestDatabase;
import org.junit.jupiter.api.Test;

class DatabaseTest {
    @Test void poolReusesConnectionAndCloses() throws Exception {
        try (PgTestDatabase fixture = new PgTestDatabase(); Database database = fixture.database()) {
            int firstBackend = database.read(DatabaseTest::backendPid);
            assertEquals(firstBackend, database.read(DatabaseTest::backendPid).intValue());
            database.close();
            assertThrows(SQLException.class, database::connect);
        }
    }

    @Test void borrowedConnectionStartsWithAutoCommitAfterRollbackOnReturn() throws Exception {
        try (PgTestDatabase fixture = new PgTestDatabase(); Database database = fixture.database()) {
            database.initialize(false);
            int backend;
            try (Connection connection = database.connect(); Statement statement = connection.createStatement()) {
                backend = backendPid(connection);
                connection.setAutoCommit(false);
                statement.executeUpdate("UPDATE vacancies SET status='closed' WHERE vacancy_id=1");
            }
            try (Connection connection = database.connect(); Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("SELECT status FROM vacancies WHERE vacancy_id=1")) {
                assertEquals(backend, backendPid(connection));
                assertTrue(connection.getAutoCommit());
                assertTrue(result.next());
                assertEquals("open", result.getString(1));
            }
        }
    }

    @Test void poolEvictsBrokenConnection() throws Exception {
        try (PgTestDatabase fixture = new PgTestDatabase();
             Database database = fixture.database();
             Database admin = fixture.database()) {
            int backend;
            try (Connection connection = database.connect()) {
                backend = backendPid(connection);
                terminate(admin, backend);
                assertThrows(SQLException.class, () -> backendPid(connection));
            }
            assertNotEquals(backend, database.read(DatabaseTest::backendPid).intValue());
        }
    }

    @Test void failedRollbackOnCloseDoesNotExhaustPool() throws Exception {
        try (PgTestDatabase fixture = new PgTestDatabase();
             Database database = fixture.database();
             Database admin = fixture.database()) {
            for (int attempt = 0; attempt < 10; attempt++) {
                Connection connection = database.connect();
                try {
                    connection.setAutoCommit(false);
                    terminate(admin, backendPid(connection));
                } finally {
                    assertThrows(SQLException.class, connection::close);
                }
            }
            assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> assertTrue(database.read(DatabaseTest::backendPid) > 0));
        }
    }

    @Test void seedPersistsAndResetRestoresInitialData() throws Exception {
        try (PgTestDatabase fixture = new PgTestDatabase(); Database database = fixture.database()) {
            database.initialize(false);
            assertEquals(2, count(database, "vacancies"));
            assertEquals(3, count(database, "candidates"));
            try (Connection c = database.connect(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE vacancies SET status='closed' WHERE vacancy_id=1");
            }
            database.initialize(false);
            try (Connection c = database.connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT status FROM vacancies WHERE vacancy_id=1")) {
                r.next(); assertEquals("closed", r.getString(1));
            }
            database.initialize(true);
            assertEquals(2, count(database, "vacancies"));
            try (Connection c = database.connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT status FROM vacancies WHERE vacancy_id=1")) {
                r.next(); assertEquals("open", r.getString(1));
            }
        }
    }

    @Test void legacySalaryColumnsAreMigratedWithoutResetOrDataLoss() throws Exception {
        try (PgTestDatabase fixture = new PgTestDatabase(); Database database = fixture.database()) {
            database.initialize(false);
            try (Connection c = database.connect(); Statement s = c.createStatement()) {
                s.execute("ALTER TABLE vacancies ALTER COLUMN salary_budget_max TYPE NUMERIC(38,18)");
                s.execute("ALTER TABLE candidates ALTER COLUMN salary_expectation TYPE NUMERIC(38,18)");
                s.executeUpdate("UPDATE vacancies SET salary_budget_max=123.456 WHERE vacancy_id=1");
                s.executeUpdate("UPDATE candidates SET salary_expectation=12.345 WHERE candidate_id=1");
            }

            database.initialize(false);

            try (Connection c = database.connect(); Statement s = c.createStatement()) {
                try (ResultSet r = s.executeQuery("SELECT salary_budget_max FROM vacancies WHERE vacancy_id=1")) {
                    r.next(); assertEquals(0, r.getBigDecimal(1).compareTo(new BigDecimal("123.456")));
                }
                try (ResultSet r = s.executeQuery("SELECT salary_expectation FROM candidates WHERE candidate_id=1")) {
                    r.next(); assertEquals(0, r.getBigDecimal(1).compareTo(new BigDecimal("12.345")));
                }
                try (ResultSet r = s.executeQuery("""
                        SELECT count(*) = 2 FROM information_schema.columns
                        WHERE table_schema = current_schema()
                          AND ((table_name = 'vacancies' AND column_name = 'salary_budget_max')
                            OR (table_name = 'candidates' AND column_name = 'salary_expectation'))
                          AND numeric_precision IS NULL AND numeric_scale IS NULL
                        """)) {
                    r.next(); assertTrue(r.getBoolean(1));
                }
                s.executeUpdate("UPDATE vacancies SET salary_budget_max=0.0000000000000000001 WHERE vacancy_id=1");
                try (ResultSet r = s.executeQuery("SELECT salary_budget_max FROM vacancies WHERE vacancy_id=1")) {
                    r.next(); assertEquals(0, r.getBigDecimal(1).compareTo(new BigDecimal("0.0000000000000000001")));
                }
            }
        }
    }

    private static int backendPid(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT pg_backend_pid()")) {
            result.next();
            return result.getInt(1);
        }
    }

    private static void terminate(Database admin, int backend) throws SQLException {
        admin.read(connection -> {
            try (var statement = connection.prepareStatement("SELECT pg_terminate_backend(?, 5000)")) {
                statement.setInt(1, backend);
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertTrue(result.getBoolean(1));
                }
            }
            return null;
        });
    }

    private static long count(Database database, String table) throws Exception {
        try (Connection c = database.connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            r.next(); return r.getLong(1);
        }
    }
}
