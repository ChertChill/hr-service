package org.team13.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.JsonParser;
import java.math.BigDecimal;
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
import java.util.function.Supplier;
import org.team13.db.Database;
import org.team13.domain.Application;
import org.team13.domain.Candidate;
import org.team13.domain.Matcher;
import org.team13.domain.Transitions;
import org.team13.domain.Vacancy;
import org.team13.http.ConflictException;
import org.team13.http.ForbiddenException;
import org.team13.http.NotFoundException;
import org.team13.http.ValidationException;
import org.team13.repository.HiringRepository;
import org.team13.security.Actor;

public final class HiringService {
    // BigDecimal сохраняет точное значение зарплаты при разборе JSON.
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final List<String> ITEMS = List.of("разрешение на работу", "виза", "жильё", "первичное обустройство");
    // Физические пределы PostgreSQL NUMERIC для целой и дробной частей.
    private static final int MAX_NUMERIC_INTEGER_DIGITS = 131072;
    private static final int MAX_NUMERIC_FRACTIONAL_DIGITS = 16383;
    private final Database db;

    public HiringService(Database db) { this.db = db; }

    @FunctionalInterface private interface Work<T> { T run(Connection c) throws SQLException; }

    private <T> T read(Work<T> work) throws SQLException {
        try (Connection c = db.connect()) { return work.run(c); }
    }

    // Все записи одной операции используют одно соединение и фиксируются вместе.
    private <T> T write(Work<T> work) throws SQLException {
        try (Connection c = db.connect()) {
            c.setAutoCommit(false);
            try { T result = work.run(c); c.commit(); return result; }
            catch (SQLException | RuntimeException exception) { c.rollback(); throw exception; }
        }
    }

    private static JsonNode body(String raw) {
        try {
            JsonNode node = JSON.readTree(raw);
            if (node == null || !node.isObject()) throw new ValidationException("body", "Тело запроса должно быть JSON-объектом");
            return node;
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new ValidationException("body", "Некорректный JSON");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().trim().isEmpty()) throw new ValidationException(field, "Укажите непустую строку");
        return value.asText().trim();
    }

    private static int years(JsonNode node, String field) {
        JsonNode value = node.get(field);
        // Проверяем тип до чтения числа, иначе дробная часть могла бы потеряться.
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0)
            throw new ValidationException(field, "Укажите целое неотрицательное число");
        return value.intValue();
    }

    private static BigDecimal amount(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isNumber() || value.decimalValue().compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException(field, "Укажите положительное число");
        BigDecimal amount = value.decimalValue().stripTrailingZeros();
        long integerDigits = (long) amount.precision() - amount.scale();
        if (integerDigits > MAX_NUMERIC_INTEGER_DIGITS || amount.scale() > MAX_NUMERIC_FRACTIONAL_DIGITS)
            throw new ValidationException(field, "Число слишком большое или слишком точное для хранения");
        return amount;
    }

    private static long id(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0)
            throw new ValidationException(field, "Укажите положительный числовой ID");
        return value.longValue();
    }

    private static <T> T collect(List<Map<String, String>> errors, Supplier<T> value) {
        try { return value.get(); }
        catch (ValidationException exception) { errors.addAll(exception.details()); return null; }
    }

    private static Vacancy vacancy(Connection c, long id, Actor actor, boolean lock) throws SQLException {
        Vacancy vacancy = HiringRepository.vacancy(c, id, lock);
        if (vacancy == null) throw new NotFoundException("Вакансия не найдена");
        actor.own(vacancy.companyId());
        return vacancy;
    }

    private static Application application(Connection c, long id, Actor actor, boolean lock) throws SQLException {
        Application application = HiringRepository.application(c, id, lock);
        if (application == null) throw new NotFoundException("Кандидатура не найдена");
        // Владелец кандидатуры определяется через связанную вакансию.
        vacancy(c, application.vacancyId(), actor, false);
        return application;
    }

    public List<Vacancy> vacancies(Actor actor) throws SQLException {
        return read(c -> HiringRepository.vacancies(c, actor.companyId()));
    }

    public Vacancy vacancy(Actor actor, long id) throws SQLException { return read(c -> vacancy(c, id, actor, false)); }

    public Vacancy createVacancy(Actor actor, String raw) throws SQLException {
        actor.require("company");
        JsonNode node = body(raw);
        List<Map<String, String>> errors = new ArrayList<>();
        String title = collect(errors, () -> text(node, "title"));
        String spec = collect(errors, () -> text(node, "specialization"));
        Integer experience = collect(errors, () -> years(node, "min_experience_years"));
        BigDecimal salary = collect(errors, () -> amount(node, "salary_budget_max"));
        if (!errors.isEmpty()) throw new ValidationException(errors);
        return write(c -> {
            long newId;
            try (PreparedStatement s = c.prepareStatement("INSERT INTO vacancies(company_id,title,specialization,min_experience_years,salary_budget_max,status,created_at) VALUES (?,?,?,?,?,'open',?)", Statement.RETURN_GENERATED_KEYS)) {
                // Компания берётся из проверенного контекста запроса.
                s.setLong(1, actor.companyId()); s.setString(2, title); s.setString(3, spec); s.setInt(4, experience);
                s.setBigDecimal(5, salary); s.setString(6, Instant.now().toString()); newId = HiringRepository.insertId(s);
            }
            return HiringRepository.vacancy(c, newId, false);
        });
    }

    public List<Candidate> candidates(Actor actor) throws SQLException {
        actor.require("recruiter");
        return read(HiringRepository::candidates);
    }

    public Candidate candidate(Actor actor, long id) throws SQLException {
        return read(c -> {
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

    public Candidate createCandidate(Actor actor, String raw) throws SQLException {
        actor.require("recruiter");
        JsonNode node = body(raw);
        List<Map<String, String>> errors = new ArrayList<>();
        String name = collect(errors, () -> text(node, "name"));
        String spec = collect(errors, () -> text(node, "specialization"));
        Integer experience = collect(errors, () -> years(node, "experience_years"));
        BigDecimal salary = collect(errors, () -> amount(node, "salary_expectation"));
        if (!errors.isEmpty()) throw new ValidationException(errors);
        return write(c -> {
            long newId;
            try (PreparedStatement s = c.prepareStatement("INSERT INTO candidates(name,specialization,experience_years,salary_expectation,created_at) VALUES (?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                s.setString(1, name); s.setString(2, spec); s.setInt(3, experience); s.setBigDecimal(4, salary);
                s.setString(5, Instant.now().toString()); newId = HiringRepository.insertId(s);
            }
            return HiringRepository.candidate(c, newId);
        });
    }

    public List<Matcher.Match> matches(Actor actor, long vacancyId) throws SQLException {
        actor.require("recruiter");
        return read(c -> {
            Vacancy vacancy = vacancy(c, vacancyId, actor, false);
            if (!"open".equals(vacancy.status())) throw new ConflictException("Подбор доступен только для открытой вакансии");
            return Matcher.match(vacancy, HiringRepository.candidates(c));
        });
    }

    public List<Map<String, Object>> applications(Actor actor, long vacancyId) throws SQLException {
        return read(c -> {
            vacancy(c, vacancyId, actor, false);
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

    public Application application(Actor actor, long id) throws SQLException { return read(c -> application(c, id, actor, false)); }

    public Application propose(Actor actor, long vacancyId, String raw) throws SQLException {
        actor.require("recruiter");
        return write(c -> {
            // Та же строка блокируется при закрытии, чтобы не добавить предложение в закрытую вакансию.
            Vacancy vacancy = vacancy(c, vacancyId, actor, true);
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
        return write(c -> {
            Application initial = application(c, id, actor, false);
            // Сначала блокируем вакансию, затем повторно читаем кандидатуру с блокировкой.
            Vacancy vacancy = vacancy(c, initial.vacancyId(), actor, true);
            Application current = application(c, id, actor, true);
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
                try (PreparedStatement s = c.prepareStatement("INSERT INTO relocation_items(application_id,item_name,completed) VALUES (?,?,FALSE)")) {
                    for (String item : ITEMS) { s.setLong(1, id); s.setString(2, item); s.executeUpdate(); }
                }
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

    public Vacancy close(Actor actor, long id) throws SQLException {
        actor.require("recruiter");
        return write(c -> {
            Vacancy vacancy = vacancy(c, id, actor, true);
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

    public List<Map<String, Object>> history(Actor actor, long id) throws SQLException {
        return read(c -> {
            application(c, id, actor, false);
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

    public List<Map<String, Object>> checklist(Actor actor, long id) throws SQLException {
        actor.require("recruiter");
        return read(c -> { application(c, id, actor, false); return checklistRows(c, id); });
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
        return write(c -> {
            // Рекрутер может отметить пункт и после закрытия вакансии.
            application(c, applicationId, actor, false);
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

    public Map<String, Object> summary(Actor actor) throws SQLException {
        return read(c -> {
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

    public String exportCsv(Actor actor, long vacancyId) throws SQLException {
        // Выгрузка использует тот же список и проверку владельца, что и JSON.
        List<Map<String, Object>> rows = applications(actor, vacancyId);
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

    public List<Map<String, Object>> vacancyAnalytics(Actor actor) throws SQLException {
        return read(c -> {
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
