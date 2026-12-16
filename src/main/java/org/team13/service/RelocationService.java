package org.team13.service;

import static org.team13.service.HiringAccess.requireApplication;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.team13.db.Database;
import org.team13.http.exceptions.NotFoundException;
import org.team13.security.Actor;

public final class RelocationService {
    private static final List<String> ITEMS =
            List.of("разрешение на работу", "виза", "жильё", "первичное обустройство");

    private final Database db;

    public RelocationService(Database db) {
        this.db = db;
    }

    // Офер передаёт своё соединение, чтобы статус, история и пункты откатывались вместе.
    static void createChecklist(Connection connection, long id) throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        """
                        INSERT INTO relocation_items(application_id, item_name, completed)
                        VALUES (?, ?, FALSE)
                        """)) {
            for (String item : ITEMS) {
                statement.setLong(1, id);
                statement.setString(2, item);
                statement.executeUpdate();
            }
        }
    }

    public List<Map<String, Object>> checklist(Actor actor, long id) throws SQLException {
        actor.require("recruiter");
        return db.read(
                connection -> {
                    requireApplication(connection, id, actor, false);
                    return checklistRows(connection, id);
                });
    }

    private static List<Map<String, Object>> checklistRows(Connection connection, long id)
            throws SQLException {
        List<Map<String, Object>> result = new ArrayList<>();
        try (PreparedStatement statement =
                connection.prepareStatement(
                        "SELECT * FROM relocation_items WHERE application_id=? ORDER BY item_id")) {
            statement.setLong(1, id);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("item_id", resultSet.getLong("item_id"));
                    row.put("application_id", resultSet.getLong("application_id"));
                    row.put("item_name", resultSet.getString("item_name"));
                    row.put("completed", resultSet.getBoolean("completed"));
                    row.put("completed_at", resultSet.getString("completed_at"));
                    result.add(row);
                }
            }
        }
        return result;
    }

    public Map<String, Object> complete(Actor actor, long applicationId, long itemId)
            throws SQLException {
        actor.require("recruiter");
        return db.write(
                connection -> {
                    requireApplication(connection, applicationId, actor, false);
                    Map<String, Object> item =
                            checklistRows(connection, applicationId).stream()
                                    .filter(row -> ((Long) row.get("item_id")) == itemId)
                                    .findFirst()
                                    .orElseThrow(
                                            () ->
                                                    new NotFoundException(
                                                            "Пункт чек-листа не найден"));
                    if (!(Boolean) item.get("completed")) {
                        try (PreparedStatement statement =
                                connection.prepareStatement(
                                        """
                                        UPDATE relocation_items
                                        SET completed = TRUE, completed_at = ?
                                        WHERE item_id = ? AND completed = FALSE
                                        """)) {
                            statement.setString(1, Instant.now().toString());
                            statement.setLong(2, itemId);
                            statement.executeUpdate();
                        }
                    }
                    return checklistRows(connection, applicationId).stream()
                            .filter(row -> ((Long) row.get("item_id")) == itemId)
                            .findFirst()
                            .orElseThrow();
                });
    }
}
