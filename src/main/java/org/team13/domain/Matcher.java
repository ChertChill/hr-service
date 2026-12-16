package org.team13.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class Matcher {
    private Matcher() {}

    public record Criterion(String criterion, int score, boolean matched, String explanation) {}

    public record Match(long candidateId, String name, int totalScore, List<Criterion> criteria) {}

    public static List<Match> match(Vacancy vacancy, List<Candidate> candidates) {
        List<Match> result = new ArrayList<>();
        for (Candidate candidate : candidates) {
            boolean spec =
                    candidate
                            .specialization()
                            .trim()
                            .equalsIgnoreCase(vacancy.specialization().trim());
            boolean experience = candidate.experienceYears() >= vacancy.minExperienceYears();
            boolean salary =
                    candidate.salaryExpectation().compareTo(vacancy.salaryBudgetMax()) <= 0;
            List<Criterion> criteria =
                    List.of(
                            new Criterion(
                                    "specialization",
                                    spec ? 1 : 0,
                                    spec,
                                    "Специализация кандидата «"
                                            + candidate.specialization()
                                            + "» "
                                            + (spec ? "совпадает" : "не совпадает")
                                            + " со специализацией вакансии «"
                                            + vacancy.specialization()
                                            + "»"),
                            new Criterion(
                                    "experience",
                                    experience ? 1 : 0,
                                    experience,
                                    "Опыт "
                                            + candidate.experienceYears()
                                            + " г. "
                                            + (experience ? "не меньше" : "меньше")
                                            + " требуемого минимума "
                                            + vacancy.minExperienceYears()
                                            + " г."),
                            new Criterion(
                                    "salary",
                                    salary ? 1 : 0,
                                    salary,
                                    "Ожидания "
                                            + candidate
                                                    .salaryExpectation()
                                                    .stripTrailingZeros()
                                                    .toPlainString()
                                            + (salary ? " не превышают " : " превышают ")
                                            + "бюджет "
                                            + vacancy.salaryBudgetMax()
                                                    .stripTrailingZeros()
                                                    .toPlainString()));
            result.add(
                    new Match(
                            candidate.candidateId(),
                            candidate.name(),
                            (spec ? 1 : 0) + (experience ? 1 : 0) + (salary ? 1 : 0),
                            criteria));
        }
        result.sort(
                Comparator.comparingInt(Match::totalScore)
                        .reversed()
                        .thenComparingLong(Match::candidateId));
        return result;
    }
}
