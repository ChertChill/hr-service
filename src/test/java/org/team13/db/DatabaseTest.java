package org.team13.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.team13.PgTestDatabase;
import org.junit.jupiter.api.Test;

class DatabaseTest {
    @Test void seedPersistsAndResetRestoresInitialData() throws Exception {
        try (PgTestDatabase fixture = new PgTestDatabase()) {
            Database database = fixture.database();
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
        try (PgTestDatabase fixture = new PgTestDatabase()) {
            Database database = fixture.database();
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

    private static long count(Database database, String table) throws Exception {
        try (Connection c = database.connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            r.next(); return r.getLong(1);
        }
    }
}
