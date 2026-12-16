package org.team13.domain;

public record Application(
        long applicationId,
        long vacancyId,
        long candidateId,
        String status,
        String createdAt,
        String updatedAt) {}
