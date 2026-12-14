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
import org.team13.http.NotFoundException;
import org.team13.security.Actor;

public final class RelocationService {
    private static final List<String> ITEMS = List.of("разрешение на работу", "виза", "жильё", "первичное обустройство");

    private final Database db;

    public RelocationService(Database db) { this.db = db; }

    // Офер передаёт своё соединение, чтобы статус, история и пункты откатывались вместе.
    static void createChecklist(Connection c, long id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("INSERT INTO relocation_items(application_id,item_name,completed) VALUES (?,?,FALSE)")) {
            for (String item : ITEMS) { s.setLong(1, id); s.setString(2, item); s.executeUpdate(); }
        }
    }

    public List<Map<String, Object>> checklist(Actor actor, long id) throws SQLException {
        actor.require("recruiter");
        return db.read(c -> { requireApplication(c, id, actor, false); return checklistRows(c, id); });
    }

    private static List<Map<String, Object>> checklistRows(Connection c, long id) throws SQLException {
        List<Map<String, Object>> result = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement("SELECT * FROM relocation_items WHERE application_id=? ORDER BY item_id")) {
            s.setLong(1, id);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("item_id", r.getLong("item_id")); row.put("application_id", r.getLong("application_id"));
                    row.put("item_name", r.getString("item_name")); row.put("completed", r.getBoolean("completed"));
                    row.put("completed_at", r.getString("completed_at")); result.add(row);
                }
            }
        }
        return result;
    }

    public Map<String, Object> complete(Actor actor, long applicationId, long itemId) throws SQLException {
        actor.require("recruiter");
        return db.write(c -> {
            // Рекрутер может отметить пункт и после закрытия вакансии.
            requireApplication(c, applicationId, actor, false);
            Map<String, Object> item = checklistRows(c, applicationId).stream()
                .filter(row -> ((Long) row.get("item_id")) == itemId).findFirst()
                .orElseThrow(() -> new NotFoundException("Пункт чек-листа не найден"));
            if (!(Boolean) item.get("completed")) {
                // Условие в UPDATE сохраняет дату первой отметки при повторных запросах.
                try (PreparedStatement s = c.prepareStatement("UPDATE relocation_items SET completed=TRUE, completed_at=? WHERE item_id=? AND completed=FALSE")) {
                    s.setString(1, Instant.now().toString()); s.setLong(2, itemId); s.executeUpdate();
                }
            }
            return checklistRows(c, applicationId).stream().filter(row -> ((Long) row.get("item_id")) == itemId).findFirst().orElseThrow();
        });
    }
}
