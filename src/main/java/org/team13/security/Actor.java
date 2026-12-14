package org.team13.security;

import com.sun.net.httpserver.HttpExchange;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.team13.db.Database;
import org.team13.http.ForbiddenException;
import org.team13.http.ValidationException;

/** Учебная роль из HTTP-заголовков. У рекрутера область видимости не ограничена компанией. */
public record Actor(String role, Long companyId) {
    public static Actor from(HttpExchange exchange, Database db) throws SQLException {
        String role = exchange.getRequestHeaders().getFirst("X-Role");
        if (!"recruiter".equals(role) && !"company".equals(role)) throw new ValidationException("X-Role", "Укажите recruiter или company");
        if ("recruiter".equals(role)) return new Actor(role, null);
        String raw = exchange.getRequestHeaders().getFirst("X-Company-Id");
        long id;
        try { id = Long.parseLong(raw); if (id <= 0) throw new NumberFormatException(); }
        catch (NumberFormatException exception) { throw new ValidationException("X-Company-Id", "Укажите положительный числовой ID компании"); }
        try (Connection c = db.connect(); PreparedStatement s = c.prepareStatement("SELECT 1 FROM companies WHERE company_id=?")) {
            s.setLong(1, id);
            try (ResultSet r = s.executeQuery()) { if (!r.next()) throw new ForbiddenException("Неизвестная компания"); }
        }
        return new Actor(role, id);
    }

    public void require(String required) {
        if (!required.equals(role)) throw new ForbiddenException("Операция доступна только роли " + required);
    }
    public void own(long companyId) {
        // Для компании проверяется владелец ресурса, даже если его идентификатор известен.
        if ("company".equals(role) && !this.companyId.equals(companyId)) throw new ForbiddenException("Данные другой компании недоступны");
    }
}
