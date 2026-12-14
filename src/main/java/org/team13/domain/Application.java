package org.team13.domain;

/** Кандидатура хранит текущее состояние одной пары «вакансия и кандидат». */
public record Application(long applicationId, long vacancyId, long candidateId,
                          String status, String createdAt, String updatedAt) {}
