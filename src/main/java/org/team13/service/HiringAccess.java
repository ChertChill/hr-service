package org.team13.service;

import java.sql.Connection;
import java.sql.SQLException;
import org.team13.domain.Application;
import org.team13.domain.Vacancy;
import org.team13.http.exceptions.NotFoundException;
import org.team13.repository.HiringRepository;
import org.team13.security.Actor;

final class HiringAccess {
    private HiringAccess() {}

    static Vacancy requireVacancy(Connection connection, long id, Actor actor, boolean lock)
            throws SQLException {
        Vacancy vacancy = HiringRepository.vacancy(connection, id, lock);
        if (vacancy == null) {
            throw new NotFoundException("Вакансия не найдена");
        }
        actor.own(vacancy.companyId());
        return vacancy;
    }

    static Application requireApplication(Connection connection, long id, Actor actor, boolean lock)
            throws SQLException {
        Application application = HiringRepository.application(connection, id, lock);
        if (application == null) {
            throw new NotFoundException("Кандидатура не найдена");
        }
        requireVacancy(connection, application.vacancyId(), actor, false);
        return application;
    }
}
