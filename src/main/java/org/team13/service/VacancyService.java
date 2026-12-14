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
import org.team13.http.ConflictException;
import org.team13.http.ValidationException;
import org.team13.repository.HiringRepository;
import org.team13.security.Actor;

public final class VacancyService {
    private final Database db;

    public VacancyService(Database db) { this.db = db; }

    public List<Vacancy> list(Actor actor) throws SQLException {
        return db.read(c -> HiringRepository.vacancies(c, actor.companyId()));
    }

    public Vacancy get(Actor actor, long id) throws SQLException { return db.read(c -> requireVacancy(c, id, actor, false)); }

    public Vacancy create(Actor actor, String raw) throws SQLException {
        actor.require("company");
        JsonNode node = body(raw);
        List<Map<String, String>> errors = new ArrayList<>();
        String title = collect(errors, () -> text(node, "title"));
        String spec = collect(errors, () -> text(node, "specialization"));
        Integer experience = collect(errors, () -> years(node, "min_experience_years"));
        BigDecimal salary = collect(errors, () -> amount(node, "salary_budget_max"));
        if (!errors.isEmpty()) throw new ValidationException(errors);
        return db.write(c -> {
            long newId;
            try (PreparedStatement s = c.prepareStatement("INSERT INTO vacancies(company_id,title,specialization,min_experience_years,salary_budget_max,status,created_at) VALUES (?,?,?,?,?,'open',?)", Statement.RETURN_GENERATED_KEYS)) {
                // Компания берётся из проверенного контекста запроса.
                s.setLong(1, actor.companyId()); s.setString(2, title); s.setString(3, spec); s.setInt(4, experience);
                s.setBigDecimal(5, salary); s.setString(6, Instant.now().toString()); newId = HiringRepository.insertId(s);
            }
            return HiringRepository.vacancy(c, newId, false);
        });
    }

    public List<Matcher.Match> matches(Actor actor, long vacancyId) throws SQLException {
        actor.require("recruiter");
        return db.read(c -> {
            Vacancy vacancy = requireVacancy(c, vacancyId, actor, false);
            if (!"open".equals(vacancy.status())) throw new ConflictException("Подбор доступен только для открытой вакансии");
            return Matcher.match(vacancy, HiringRepository.candidates(c));
        });
    }

    public Vacancy close(Actor actor, long id) throws SQLException {
        actor.require("recruiter");
        return db.write(c -> {
            Vacancy vacancy = requireVacancy(c, id, actor, true);
            if (!"open".equals(vacancy.status())) throw new ConflictException("Вакансия уже закрыта");
            try (PreparedStatement s = c.prepareStatement("SELECT 1 FROM applications WHERE vacancy_id=? AND status='started'")) {
                s.setLong(1, id);
                try (ResultSet r = s.executeQuery()) { if (!r.next()) throw new ConflictException("Нельзя закрыть вакансию без вышедшего кандидата"); }
            }
            try (PreparedStatement s = c.prepareStatement("UPDATE vacancies SET status='closed', closed_at=? WHERE vacancy_id=? AND status='open'")) {
                s.setString(1, Instant.now().toString()); s.setLong(2, id);
                if (s.executeUpdate() != 1) throw new ConflictException("Вакансия уже закрыта");
            }
            return HiringRepository.vacancy(c, id, false);
        });
    }
}
