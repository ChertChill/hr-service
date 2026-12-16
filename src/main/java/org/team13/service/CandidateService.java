package org.team13.service;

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
import org.team13.domain.Candidate;
import org.team13.http.exceptions.ForbiddenException;
import org.team13.http.exceptions.NotFoundException;
import org.team13.http.exceptions.ValidationException;
import org.team13.repository.HiringRepository;
import org.team13.security.Actor;

public final class CandidateService {
    private final Database db;

    public CandidateService(Database db) { this.db = db; }

    public List<Candidate> list(Actor actor) throws SQLException {
        actor.require("recruiter");
        return db.read(HiringRepository::candidates);
    }

    public Candidate get(Actor actor, long id) throws SQLException {
        return db.read(c -> {
            Candidate candidate = HiringRepository.candidate(c, id);
            if (candidate == null) throw new NotFoundException("Кандидат не найден");
            if ("company".equals(actor.role())) {
                try (PreparedStatement s = c.prepareStatement("SELECT 1 FROM applications a JOIN vacancies v ON v.vacancy_id=a.vacancy_id WHERE a.candidate_id=? AND v.company_id=?")) {
                    s.setLong(1, id); s.setLong(2, actor.companyId());
                    try (ResultSet r = s.executeQuery()) { if (!r.next()) throw new ForbiddenException("Кандидат не предложен этой компании"); }
                }
            }
            return candidate;
        });
    }

    public Candidate create(Actor actor, String raw) throws SQLException {
        actor.require("recruiter");
        JsonNode node = body(raw);
        List<Map<String, String>> errors = new ArrayList<>();
        String name = collect(errors, () -> text(node, "name"));
        String spec = collect(errors, () -> text(node, "specialization"));
        Integer experience = collect(errors, () -> years(node, "experience_years"));
        BigDecimal salary = collect(errors, () -> amount(node, "salary_expectation"));
        if (!errors.isEmpty()) throw new ValidationException(errors);
        return db.write(c -> {
            long newId;
            try (PreparedStatement s = c.prepareStatement("INSERT INTO candidates(name,specialization,experience_years,salary_expectation,created_at) VALUES (?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                s.setString(1, name); s.setString(2, spec); s.setInt(3, experience); s.setBigDecimal(4, salary);
                s.setString(5, Instant.now().toString()); newId = HiringRepository.insertId(s);
            }
            return HiringRepository.candidate(c, newId);
        });
    }
}
