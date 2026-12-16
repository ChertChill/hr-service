package org.team13.service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.team13.db.Database;
import org.team13.security.Actor;

public final class AnalyticsService {
    private static final String VACANCY_STATUS_COUNTS =
            """
        SELECT v.status, COUNT(*)
        FROM vacancies v
        WHERE v.company_id = COALESCE(?, v.company_id)
        GROUP BY v.status
        """;
    private static final String APPLICATION_STATUS_COUNTS =
            """
        SELECT a.status, COUNT(*)
        FROM applications a
        JOIN vacancies v ON v.vacancy_id = a.vacancy_id
        WHERE v.company_id = COALESCE(?, v.company_id)
        GROUP BY a.status
        """;
    private static final String APPLICATION_COUNTS_BY_VACANCY =
            """
        SELECT v.vacancy_id, COUNT(a.application_id)
        FROM vacancies v
        LEFT JOIN applications a ON a.vacancy_id = v.vacancy_id
        WHERE v.company_id = COALESCE(?, v.company_id)
        GROUP BY v.vacancy_id
        ORDER BY v.vacancy_id
        """;

    private final Database db;

    public AnalyticsService(Database db) {
        this.db = db;
    }

    public Map<String, Object> summary(Actor actor) throws SQLException {
        Long companyId = actor.companyId();
        return db.read(
                connection -> {
                    Map<String, Long> vacancies =
                            statusCounts(
                                    connection,
                                    VACANCY_STATUS_COUNTS,
                                    companyId,
                                    List.of("open", "closed"));
                    Map<String, Long> applications =
                            statusCounts(
                                    connection,
                                    APPLICATION_STATUS_COUNTS,
                                    companyId,
                                    List.of(
                                            "proposed",
                                            "accepted",
                                            "rejected",
                                            "offer_confirmed",
                                            "started"));
                    return Map.of("vacancies", vacancies, "applications", applications);
                });
    }

    public List<Map<String, Object>> byVacancy(Actor actor) throws SQLException {
        return db.read(
                connection -> {
                    List<Map<String, Object>> result = new ArrayList<>();
                    try (PreparedStatement statement =
                            connection.prepareStatement(APPLICATION_COUNTS_BY_VACANCY)) {
                        statement.setObject(1, actor.companyId(), Types.BIGINT);
                        try (ResultSet rows = statement.executeQuery()) {
                            while (rows.next()) {
                                result.add(
                                        Map.of(
                                                "vacancy_id",
                                                rows.getLong(1),
                                                "application_count",
                                                rows.getLong(2)));
                            }
                        }
                    }
                    return result;
                });
    }

    private static Map<String, Long> statusCounts(
            Connection connection, String sql, Long companyId, List<String> statuses)
            throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String status : statuses) {
            counts.put(status, 0L);
        }
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, companyId, Types.BIGINT);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    counts.put(rows.getString(1), rows.getLong(2));
                }
            }
        }
        return counts;
    }
}
