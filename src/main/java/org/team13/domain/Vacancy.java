package org.team13.domain;

import java.math.BigDecimal;

public record Vacancy(
        long vacancyId,
        long companyId,
        String title,
        String specialization,
        int minExperienceYears,
        BigDecimal salaryBudgetMax,
        String status,
        String createdAt,
        String closedAt) {}
