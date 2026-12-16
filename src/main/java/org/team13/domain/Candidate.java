package org.team13.domain;

import java.math.BigDecimal;

public record Candidate(
        long candidateId,
        String name,
        String specialization,
        int experienceYears,
        BigDecimal salaryExpectation,
        String createdAt) {}
