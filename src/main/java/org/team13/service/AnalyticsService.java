package org.team13.service;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.team13.db.Database;
import org.team13.security.Actor;

public final class AnalyticsService {
    private final Database db;

    public AnalyticsService(Database db) { this.db = db; }

    public Map<String, Object> summary(Actor actor) throws SQLException {
        return db.read(c -> {
            Map<String, Long> vacancies = new LinkedHashMap<>(), applications = new LinkedHashMap<>();
            // SQL вернёт только встречающиеся статусы. В ответе нужны и нулевые счётчики.
            for (String status : List.of("open", "closed")) vacancies.put(status, 0L);
            for (String status : List.of("proposed", "accepted", "rejected", "offer_confirmed", "started")) applications.put(status, 0L);
            String vacancySql = "SELECT status, COUNT(*) n FROM vacancies" + (actor.companyId() == null ? "" : " WHERE company_id=?") + " GROUP BY status";
            try (PreparedStatement s = c.prepareStatement(vacancySql)) {
                if (actor.companyId() != null) s.setLong(1, actor.companyId());
                try (ResultSet r = s.executeQuery()) { while (r.next()) vacancies.put(r.getString(1), r.getLong(2)); }
            }
            String applicationSql = "SELECT a.status, COUNT(*) n FROM applications a JOIN vacancies v ON v.vacancy_id=a.vacancy_id" +
                (actor.companyId() == null ? "" : " WHERE v.company_id=?") + " GROUP BY a.status";
            try (PreparedStatement s = c.prepareStatement(applicationSql)) {
                if (actor.companyId() != null) s.setLong(1, actor.companyId());
                try (ResultSet r = s.executeQuery()) { while (r.next()) applications.put(r.getString(1), r.getLong(2)); }
            }
            return Map.of("vacancies", vacancies, "applications", applications);
        });
    }

    public List<Map<String, Object>> byVacancy(Actor actor) throws SQLException {
        return db.read(c -> {
            List<Map<String, Object>> result = new ArrayList<>();
            // LEFT JOIN оставляет в списке вакансии без предложений.
            String sql = "SELECT v.vacancy_id, COUNT(a.application_id) n FROM vacancies v LEFT JOIN applications a ON a.vacancy_id=v.vacancy_id" +
                (actor.companyId() == null ? "" : " WHERE v.company_id=?") + " GROUP BY v.vacancy_id ORDER BY v.vacancy_id";
            try (PreparedStatement s = c.prepareStatement(sql)) {
                if (actor.companyId() != null) s.setLong(1, actor.companyId());
                try (ResultSet r = s.executeQuery()) {
                    while (r.next()) result.add(Map.of("vacancy_id", r.getLong(1), "application_count", r.getLong(2)));
                }
            }
            return result;
        });
    }
}
