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
import org.team13.http.ConflictException;
import org.team13.http.NotFoundException;
import org.team13.repository.HiringRepository;
import org.team13.security.Actor;

public final class ApplicationService {
    private final Database db;

    public ApplicationService(Database db) { this.db = db; }

    public List<Map<String, Object>> listByVacancy(Actor actor, long vacancyId) throws SQLException {
        return db.read(c -> {
            requireVacancy(c, vacancyId, actor, false);
            List<Map<String, Object>> result = new ArrayList<>();
            for (Application a : HiringRepository.applications(c, vacancyId)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("application_id", a.applicationId()); row.put("candidate_id", a.candidateId()); row.put("status", a.status());
                row.put("candidate", HiringRepository.candidate(c, a.candidateId()));
                result.add(row);
            }
            return result;
        });
    }

    public Application get(Actor actor, long id) throws SQLException { return db.read(c -> requireApplication(c, id, actor, false)); }

    public Application propose(Actor actor, long vacancyId, String raw) throws SQLException {
        actor.require("recruiter");
        return db.write(c -> {
            // Та же строка блокируется при закрытии, чтобы не добавить предложение в закрытую вакансию.
            Vacancy vacancy = requireVacancy(c, vacancyId, actor, true);
            JsonNode node = body(raw);
            long candidateId = id(node, "candidate_id");
            if (HiringRepository.candidate(c, candidateId) == null) throw new NotFoundException("Кандидат не найден");
            if (!"open".equals(vacancy.status())) throw new ConflictException("Вакансия закрыта");
            try (PreparedStatement s = c.prepareStatement("SELECT 1 FROM applications WHERE vacancy_id=? AND candidate_id=?")) {
                s.setLong(1, vacancyId); s.setLong(2, candidateId);
                try (ResultSet r = s.executeQuery()) { if (r.next()) throw new ConflictException("Кандидат уже предложен на эту вакансию"); }
            }
            String now = Instant.now().toString();
            long newId;
            try (PreparedStatement s = c.prepareStatement("INSERT INTO applications(vacancy_id,candidate_id,status,created_at,updated_at) VALUES (?,?,'proposed',?,?)", Statement.RETURN_GENERATED_KEYS)) {
                s.setLong(1, vacancyId); s.setLong(2, candidateId); s.setString(3, now); s.setString(4, now);
                newId = HiringRepository.insertId(s);
            }
            history(c, newId, null, "proposed", actor, null, now);
            return HiringRepository.application(c, newId, false);
        });
    }

    public Application transition(Actor actor, long id, String action, String raw) throws SQLException {
        if (!"start".equals(action) && !"accept".equals(action) && !"reject".equals(action) && !"confirm-offer".equals(action)) throw new NotFoundException("Операция не найдена");
        actor.require("start".equals(action) ? "recruiter" : "company");
        return db.write(c -> {
            Application initial = requireApplication(c, id, actor, false);
            // Сначала блокируем вакансию, затем повторно читаем кандидатуру с блокировкой.
            Vacancy vacancy = requireVacancy(c, initial.vacancyId(), actor, true);
            Application current = requireApplication(c, id, actor, true);
            String reason = "reject".equals(action) ? text(body(raw), "reason") : null;
            if (!"open".equals(vacancy.status())) throw new ConflictException("Вакансия закрыта");
            if (!Transitions.allowed(action, current.status()))
                throw new ConflictException("Недопустимый переход: " + Transitions.target(action) + " возможен только из " + Transitions.required(action) + ", текущий статус " + current.status());
            String target = Transitions.target(action), now = Instant.now().toString();
            try (PreparedStatement s = c.prepareStatement("UPDATE applications SET status=?, updated_at=? WHERE application_id=? AND status=?")) {
                s.setString(1, target); s.setString(2, now); s.setLong(3, id); s.setString(4, current.status());
                if (s.executeUpdate() != 1) throw new ConflictException("Статус изменился параллельно");
            }
            history(c, id, current.status(), target, actor, reason, now);
            // Если создание пункта не удалось, write откатит статус, историю и остальные пункты.
            if ("confirm-offer".equals(action)) {
                RelocationService.createChecklist(c, id);
            }
            return HiringRepository.application(c, id, false);
        });
    }

    private static void history(Connection c, long id, String from, String to, Actor actor, String reason, String now) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("INSERT INTO application_history(application_id,from_status,to_status,actor_role,actor_company_id,reason,created_at) VALUES (?,?,?,?,?,?,?)")) {
            s.setLong(1, id); s.setString(2, from); s.setString(3, to); s.setString(4, actor.role());
            if (actor.companyId() == null) s.setNull(5, java.sql.Types.BIGINT); else s.setLong(5, actor.companyId());
            s.setString(6, reason); s.setString(7, now); s.executeUpdate();
        }
    }

    public List<Map<String, Object>> history(Actor actor, long id) throws SQLException {
        return db.read(c -> {
            requireApplication(c, id, actor, false);
            List<Map<String, Object>> result = new ArrayList<>();
            try (PreparedStatement s = c.prepareStatement("SELECT * FROM application_history WHERE application_id=? ORDER BY history_id")) {
                s.setLong(1, id);
                try (ResultSet r = s.executeQuery()) {
                    while (r.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (String field : List.of("history_id", "application_id", "from_status", "to_status", "actor_role", "actor_company_id", "reason", "created_at")) row.put(field, r.getObject(field));
                        result.add(row);
                    }
                }
            }
            return result;
        });
    }

    public String exportCsv(Actor actor, long vacancyId) throws SQLException {
        // Выгрузка использует тот же список и проверку владельца, что и JSON.
        List<Map<String, Object>> rows = listByVacancy(actor, vacancyId);
        StringBuilder csv = new StringBuilder("application_id,candidate_id,candidate_name,status\n");
        for (Map<String, Object> row : rows) {
            Candidate candidate = (Candidate) row.get("candidate");
            csv.append(row.get("application_id")).append(',').append(row.get("candidate_id")).append(',')
                .append(csvField(candidate.name())).append(',').append(csvField((String) row.get("status"))).append('\n');
        }
        return csv.toString();
    }

    private static String csvField(String value) {
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
