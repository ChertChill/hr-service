package org.team13.service;

import static org.team13.service.HiringAccess.requireApplication;
import static org.team13.service.HiringAccess.requireVacancy;
import static org.team13.service.RequestFields.body;
import static org.team13.service.RequestFields.id;
import static org.team13.service.RequestFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.team13.db.Database;
import org.team13.domain.Application;
import org.team13.domain.Candidate;
import org.team13.domain.Transitions;
import org.team13.domain.Vacancy;
import org.team13.http.exceptions.ConflictException;
import org.team13.http.exceptions.NotFoundException;
import org.team13.repository.HiringRepository;
import org.team13.security.Actor;

public final class ApplicationService {
    private final Database db;

    public ApplicationService(Database db) {
        this.db = db;
    }

    public List<Map<String, Object>> listByVacancy(Actor actor, long vacancyId)
            throws SQLException {
        return db.read(
                connection -> {
                    requireVacancy(connection, vacancyId, actor, false);
                    return HiringRepository.applicationsWithCandidates(connection, vacancyId)
                            .stream()
                            .<Map<String, Object>>map(
                                    application -> {
                                        Map<String, Object> row = new LinkedHashMap<>();
                                        row.put("application_id", application.applicationId());
                                        row.put(
                                                "candidate_id",
                                                application.candidate().candidateId());
                                        row.put("status", application.status());
                                        row.put("candidate", application.candidate());
                                        return row;
                                    })
                            .toList();
                });
    }

    public Application get(Actor actor, long id) throws SQLException {
        return db.read(connection -> requireApplication(connection, id, actor, false));
    }

    public Application propose(Actor actor, long vacancyId, String raw) throws SQLException {
        actor.require("recruiter");
        return db.write(
                connection -> {
                    Vacancy vacancy = requireVacancy(connection, vacancyId, actor, true);
                    JsonNode node = body(raw);
                    long candidateId = id(node, "candidate_id");
                    if (HiringRepository.candidate(connection, candidateId) == null) {
                        throw new NotFoundException("Кандидат не найден");
                    }
                    if (!"open".equals(vacancy.status())) {
                        throw new ConflictException("Вакансия закрыта");
                    }
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    """
                                    SELECT 1 FROM applications
                                    WHERE vacancy_id = ? AND candidate_id = ?
                                    """)) {
                        statement.setLong(1, vacancyId);
                        statement.setLong(2, candidateId);
                        try (ResultSet resultSet = statement.executeQuery()) {
                            if (resultSet.next()) {
                                throw new ConflictException(
                                        "Кандидат уже предложен на эту вакансию");
                            }
                        }
                    }
                    String now = Instant.now().toString();
                    long newId;
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    """
                                    INSERT INTO applications
                                        (vacancy_id, candidate_id, status, created_at, updated_at)
                                    VALUES (?, ?, 'proposed', ?, ?)
                                    """,
                                    Statement.RETURN_GENERATED_KEYS)) {
                        statement.setLong(1, vacancyId);
                        statement.setLong(2, candidateId);
                        statement.setString(3, now);
                        statement.setString(4, now);
                        newId = HiringRepository.insertId(statement);
                    }
                    history(connection, newId, null, "proposed", actor, null, now);
                    return HiringRepository.application(connection, newId, false);
                });
    }

    public Application transition(Actor actor, long id, String action, String raw)
            throws SQLException {
        if (!"start".equals(action)
                && !"accept".equals(action)
                && !"reject".equals(action)
                && !"confirm-offer".equals(action)) {
            throw new NotFoundException("Операция не найдена");
        }
        actor.require("start".equals(action) ? "recruiter" : "company");
        return db.write(
                connection -> {
                    Application initial = requireApplication(connection, id, actor, false);
                    Vacancy vacancy = requireVacancy(connection, initial.vacancyId(), actor, true);
                    Application current = requireApplication(connection, id, actor, true);
                    String reason = "reject".equals(action) ? text(body(raw), "reason") : null;
                    if (!"open".equals(vacancy.status())) {
                        throw new ConflictException("Вакансия закрыта");
                    }
                    if (!Transitions.allowed(action, current.status())) {
                        throw new ConflictException(
                                "Недопустимый переход: "
                                        + Transitions.target(action)
                                        + " возможен только из "
                                        + Transitions.required(action)
                                        + ", текущий статус "
                                        + current.status());
                    }
                    String target = Transitions.target(action), now = Instant.now().toString();
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    """
                                    UPDATE applications SET status = ?, updated_at = ?
                                    WHERE application_id = ? AND status = ?
                                    """)) {
                        statement.setString(1, target);
                        statement.setString(2, now);
                        statement.setLong(3, id);
                        statement.setString(4, current.status());
                        if (statement.executeUpdate() != 1) {
                            throw new ConflictException("Статус изменился параллельно");
                        }
                    }
                    history(connection, id, current.status(), target, actor, reason, now);
                    if ("confirm-offer".equals(action)) {
                        RelocationService.createChecklist(connection, id);
                    }
                    return HiringRepository.application(connection, id, false);
                });
    }

    private static void history(
            Connection connection,
            long id,
            String from,
            String to,
            Actor actor,
            String reason,
            String now)
            throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        """
                        INSERT INTO application_history
                            (application_id, from_status, to_status, actor_role,
                             actor_company_id, reason, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """)) {
            statement.setLong(1, id);
            statement.setString(2, from);
            statement.setString(3, to);
            statement.setString(4, actor.role());
            if (actor.companyId() == null) {
                statement.setNull(5, java.sql.Types.BIGINT);
            } else {
                statement.setLong(5, actor.companyId());
            }
            statement.setString(6, reason);
            statement.setString(7, now);
            statement.executeUpdate();
        }
    }

    public List<Map<String, Object>> history(Actor actor, long id) throws SQLException {
        return db.read(
                connection -> {
                    requireApplication(connection, id, actor, false);
                    List<Map<String, Object>> result = new ArrayList<>();
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    """
                                    SELECT * FROM application_history
                                    WHERE application_id = ?
                                    ORDER BY history_id
                                    """)) {
                        statement.setLong(1, id);
                        try (ResultSet resultSet = statement.executeQuery()) {
                            while (resultSet.next()) {
                                Map<String, Object> row = new LinkedHashMap<>();
                                for (String field :
                                        List.of(
                                                "history_id",
                                                "application_id",
                                                "from_status",
                                                "to_status",
                                                "actor_role",
                                                "actor_company_id",
                                                "reason",
                                                "created_at")) {
                                    row.put(field, resultSet.getObject(field));
                                }
                                result.add(row);
                            }
                        }
                    }
                    return result;
                });
    }

    public String exportCsv(Actor actor, long vacancyId) throws SQLException {
        List<Map<String, Object>> rows = listByVacancy(actor, vacancyId);
        StringBuilder csv =
                new StringBuilder("application_id,candidate_id,candidate_name,status\n");
        for (Map<String, Object> row : rows) {
            Candidate candidate = (Candidate) row.get("candidate");
            csv.append(row.get("application_id"))
                    .append(',')
                    .append(row.get("candidate_id"))
                    .append(',')
                    .append(csvField(candidate.name()))
                    .append(',')
                    .append(csvField((String) row.get("status")))
                    .append('\n');
        }
        return csv.toString();
    }

    private static String csvField(String value) {
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
