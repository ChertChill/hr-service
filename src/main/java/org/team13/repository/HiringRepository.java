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

    public static Vacancy vacancy(Connection c, long id, boolean lock) throws SQLException {
        String sql = "SELECT * FROM vacancies WHERE vacancy_id=?" + (lock ? " FOR UPDATE" : "");
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setLong(1, id);
            try (ResultSet r = s.executeQuery()) { return r.next() ? vacancy(r) : null; }
        }
    }

    public static Candidate candidate(Connection c, long id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT * FROM candidates WHERE candidate_id=?")) {
            s.setLong(1, id);
            try (ResultSet r = s.executeQuery()) { return r.next() ? candidate(r) : null; }
        }
    }

    public static Application application(Connection c, long id, boolean lock) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT * FROM applications WHERE application_id=?" + (lock ? " FOR UPDATE" : ""))) {
            s.setLong(1, id);
            try (ResultSet r = s.executeQuery()) { return r.next() ? application(r) : null; }
        }
    }

    public static List<Vacancy> vacancies(Connection c, Long companyId) throws SQLException {
        String sql = "SELECT * FROM vacancies" + (companyId == null ? "" : " WHERE company_id=?") + " ORDER BY vacancy_id";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            if (companyId != null) s.setLong(1, companyId);
            try (ResultSet r = s.executeQuery()) {
                List<Vacancy> result = new ArrayList<>();
                while (r.next()) result.add(vacancy(r));
                return result;
            }
        }
    }

    public static List<Candidate> candidates(Connection c) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT * FROM candidates ORDER BY candidate_id"); ResultSet r = s.executeQuery()) {
            List<Candidate> result = new ArrayList<>();
            while (r.next()) result.add(candidate(r));
            return result;
        }
    }

    public static List<ApplicationCandidate> applicationsWithCandidates(Connection c, long vacancyId) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                SELECT a.application_id, a.status, c.candidate_id, c.name, c.specialization,
                       c.experience_years, c.salary_expectation, c.created_at
                FROM applications a
                JOIN candidates c ON c.candidate_id = a.candidate_id
                WHERE a.vacancy_id = ?
                ORDER BY a.application_id
                """)) {
            s.setLong(1, vacancyId);
            try (ResultSet r = s.executeQuery()) {
                List<ApplicationCandidate> result = new ArrayList<>();
                while (r.next()) {
                    result.add(new ApplicationCandidate(r.getLong("application_id"), r.getString("status"), candidate(r)));
                }
                return result;
            }
        }
    }

    public static long insertId(PreparedStatement s) throws SQLException {
        s.executeUpdate();
        try (ResultSet r = s.getGeneratedKeys()) { if (!r.next()) throw new SQLException("Новый ID не получен"); return r.getLong(1); }
    }

    private static Vacancy vacancy(ResultSet r) throws SQLException {
        return new Vacancy(r.getLong("vacancy_id"), r.getLong("company_id"), r.getString("title"), r.getString("specialization"),
            r.getInt("min_experience_years"), r.getBigDecimal("salary_budget_max"), r.getString("status"), r.getString("created_at"), r.getString("closed_at"));
    }
    private static Candidate candidate(ResultSet r) throws SQLException {
        return new Candidate(r.getLong("candidate_id"), r.getString("name"), r.getString("specialization"),
            r.getInt("experience_years"), r.getBigDecimal("salary_expectation"), r.getString("created_at"));
    }
    private static Application application(ResultSet r) throws SQLException {
        return new Application(r.getLong("application_id"), r.getLong("vacancy_id"), r.getLong("candidate_id"),
            r.getString("status"), r.getString("created_at"), r.getString("updated_at"));
    }
}
