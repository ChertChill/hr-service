package org.team13.service;

import static org.team13.service.HiringAccess.requireVacancy;
import static org.team13.service.RequestFields.amount;
import static org.team13.service.RequestFields.body;
import static org.team13.service.RequestFields.collect;
import static org.team13.service.RequestFields.text;
import static org.team13.service.RequestFields.years;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.team13.db.Database;
import org.team13.domain.Matcher;
import org.team13.domain.Vacancy;
import org.team13.http.exceptions.ConflictException;
import org.team13.http.exceptions.ValidationException;
import org.team13.repository.HiringRepository;
import org.team13.security.Actor;

public final class VacancyService {
    private final Database db;

    public VacancyService(Database db) {
        this.db = db;
    }

    public List<Vacancy> list(Actor actor) throws SQLException {
        return db.read(connection -> HiringRepository.vacancies(connection, actor.companyId()));
    }

    public Vacancy get(Actor actor, long id) throws SQLException {
        return db.read(connection -> requireVacancy(connection, id, actor, false));
    }

    public Vacancy create(Actor actor, String raw) throws SQLException {
        actor.require("company");
        JsonNode node = body(raw);
        List<Map<String, String>> errors = new ArrayList<>();
        String title = collect(errors, () -> text(node, "title"));
        String spec = collect(errors, () -> text(node, "specialization"));
        Integer experience = collect(errors, () -> years(node, "min_experience_years"));
        BigDecimal salary = collect(errors, () -> amount(node, "salary_budget_max"));
        if (!errors.isEmpty()) {
            throw new ValidationException(errors);
        }
        return db.write(
                connection -> {
                    long newId;
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    """
                                    INSERT INTO vacancies
                                        (company_id, title, specialization, min_experience_years,
                                         salary_budget_max, status, created_at)
                                    VALUES (?, ?, ?, ?, ?, 'open', ?)
                                    """,
                                    Statement.RETURN_GENERATED_KEYS)) {
                        statement.setLong(1, actor.companyId());
                        statement.setString(2, title);
                        statement.setString(3, spec);
                        statement.setInt(4, experience);
                        statement.setBigDecimal(5, salary);
                        statement.setString(6, Instant.now().toString());
                        newId = HiringRepository.insertId(statement);
                    }
                    return HiringRepository.vacancy(connection, newId, false);
                });
    }

    public List<Matcher.Match> matches(Actor actor, long vacancyId) throws SQLException {
        actor.require("recruiter");
        return db.read(
                connection -> {
                    Vacancy vacancy = requireVacancy(connection, vacancyId, actor, false);
                    if (!"open".equals(vacancy.status())) {
                        throw new ConflictException("Подбор доступен только для открытой вакансии");
                    }
                    return Matcher.match(vacancy, HiringRepository.candidates(connection));
                });
    }

    public Vacancy close(Actor actor, long id) throws SQLException {
        actor.require("recruiter");
        return db.write(
                connection -> {
                    Vacancy vacancy = requireVacancy(connection, id, actor, true);
                    if (!"open".equals(vacancy.status())) {
                        throw new ConflictException("Вакансия уже закрыта");
                    }
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    """
                                    SELECT 1 FROM applications
                                    WHERE vacancy_id = ? AND status = 'started'
                                    """)) {
                        statement.setLong(1, id);
                        try (ResultSet resultSet = statement.executeQuery()) {
                            if (!resultSet.next()) {
                                throw new ConflictException(
                                        "Нельзя закрыть вакансию без вышедшего кандидата");
                            }
                        }
                    }
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    """
                                    UPDATE vacancies SET status = 'closed', closed_at = ?
                                    WHERE vacancy_id = ? AND status = 'open'
                                    """)) {
                        statement.setString(1, Instant.now().toString());
                        statement.setLong(2, id);
                        if (statement.executeUpdate() != 1) {
                            throw new ConflictException("Вакансия уже закрыта");
                        }
                    }
                    return HiringRepository.vacancy(connection, id, false);
                });
    }
}
