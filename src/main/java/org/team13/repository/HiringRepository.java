package org.team13.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.team13.domain.Application;
import org.team13.domain.Candidate;
import org.team13.domain.Vacancy;

public final class HiringRepository {
    public record ApplicationCandidate(long applicationId, String status, Candidate candidate) {}

    private HiringRepository() {}

    public static Vacancy vacancy(Connection connection, long id, boolean lock)
            throws SQLException {
        String sql = "SELECT * FROM vacancies WHERE vacancy_id=?" + (lock ? " FOR UPDATE" : "");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, id);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? vacancy(resultSet) : null;
            }
        }
    }

    public static Candidate candidate(Connection connection, long id) throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement("SELECT * FROM candidates WHERE candidate_id=?")) {
            statement.setLong(1, id);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? candidate(resultSet) : null;
            }
        }
    }

    public static Application application(Connection connection, long id, boolean lock)
            throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        "SELECT * FROM applications WHERE application_id=?"
                                + (lock ? " FOR UPDATE" : ""))) {
            statement.setLong(1, id);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? application(resultSet) : null;
            }
        }
    }

    public static List<Vacancy> vacancies(Connection connection, Long companyId)
            throws SQLException {
        String sql =
                "SELECT * FROM vacancies"
                        + (companyId == null ? "" : " WHERE company_id=?")
                        + " ORDER BY vacancy_id";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (companyId != null) {
                statement.setLong(1, companyId);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                List<Vacancy> result = new ArrayList<>();
                while (resultSet.next()) {
                    result.add(vacancy(resultSet));
                }
                return result;
            }
        }
    }

    public static List<Candidate> candidates(Connection connection) throws SQLException {
        try (PreparedStatement statement =
                        connection.prepareStatement(
                                "SELECT * FROM candidates ORDER BY candidate_id");
                ResultSet resultSet = statement.executeQuery()) {
            List<Candidate> result = new ArrayList<>();
            while (resultSet.next()) {
                result.add(candidate(resultSet));
            }
            return result;
        }
    }

    public static List<ApplicationCandidate> applicationsWithCandidates(
            Connection connection, long vacancyId) throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        """
                SELECT a.application_id, a.status, c.candidate_id, c.name, c.specialization,
                       c.experience_years, c.salary_expectation, c.created_at
                FROM applications a
                JOIN candidates c ON c.candidate_id = a.candidate_id
                WHERE a.vacancy_id = ?
                ORDER BY a.application_id
                """)) {
            statement.setLong(1, vacancyId);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<ApplicationCandidate> result = new ArrayList<>();
                while (resultSet.next()) {
                    result.add(
                            new ApplicationCandidate(
                                    resultSet.getLong("application_id"),
                                    resultSet.getString("status"),
                                    candidate(resultSet)));
                }
                return result;
            }
        }
    }

    public static long insertId(PreparedStatement statement) throws SQLException {
        statement.executeUpdate();
        try (ResultSet resultSet = statement.getGeneratedKeys()) {
            if (!resultSet.next()) {
                throw new SQLException("Новый ID не получен");
            }
            return resultSet.getLong(1);
        }
    }

    private static Vacancy vacancy(ResultSet resultSet) throws SQLException {
        return new Vacancy(
                resultSet.getLong("vacancy_id"),
                resultSet.getLong("company_id"),
                resultSet.getString("title"),
                resultSet.getString("specialization"),
                resultSet.getInt("min_experience_years"),
                resultSet.getBigDecimal("salary_budget_max"),
                resultSet.getString("status"),
                resultSet.getString("created_at"),
                resultSet.getString("closed_at"));
    }

    private static Candidate candidate(ResultSet resultSet) throws SQLException {
        return new Candidate(
                resultSet.getLong("candidate_id"),
                resultSet.getString("name"),
                resultSet.getString("specialization"),
                resultSet.getInt("experience_years"),
                resultSet.getBigDecimal("salary_expectation"),
                resultSet.getString("created_at"));
    }

    private static Application application(ResultSet resultSet) throws SQLException {
        return new Application(
                resultSet.getLong("application_id"),
                resultSet.getLong("vacancy_id"),
                resultSet.getLong("candidate_id"),
                resultSet.getString("status"),
                resultSet.getString("created_at"),
                resultSet.getString("updated_at"));
    }
}
