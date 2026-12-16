package org.team13.domain;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class DomainTest {
    @Test
    void matchingUsesThreeCriteriaAndIdTieBreak() {
        Vacancy vacancy =
                new Vacancy(
                        1,
                        1,
                        "Java-разработчик",
                        " java ",
                        3,
                        new BigDecimal("200000"),
                        "open",
                        "",
                        null);
        Candidate k1 = new Candidate(1, "Иван", "Java", 4, new BigDecimal("180000"), "");
        Candidate k2 = new Candidate(2, "Анна", "JAVA ", 1, new BigDecimal("190000"), "");
        Candidate k3 = new Candidate(3, "Олег", "QA", 1, new BigDecimal("230000"), "");
        List<Matcher.Match> result = Matcher.match(vacancy, List.of(k3, k2, k1));
        assertEquals(List.of(1L, 2L, 3L), result.stream().map(Matcher.Match::candidateId).toList());
        assertEquals(List.of(3, 2, 0), result.stream().map(Matcher.Match::totalScore).toList());
        assertEquals(3, result.get(1).criteria().size());
        assertFalse(result.get(1).criteria().get(1).matched());
        Vacancy qa = new Vacancy(2, 2, "QA", "QA", 2, new BigDecimal("150000"), "open", "", null);
        assertEquals(
                List.of(1L, 3L, 2L),
                Matcher.match(qa, List.of(k3, k2, k1)).stream()
                        .map(Matcher.Match::candidateId)
                        .toList());
    }

    @Test
    void transitionsOnlyAllowSpecifiedSourceStatus() {
        assertTrue(Transitions.allowed("accept", "proposed"));
        assertTrue(Transitions.allowed("reject", "proposed"));
        assertTrue(Transitions.allowed("confirm-offer", "accepted"));
        assertTrue(Transitions.allowed("start", "offer_confirmed"));
        assertFalse(Transitions.allowed("confirm-offer", "proposed"));
        assertFalse(Transitions.allowed("start", "started"));
        assertEquals("offer_confirmed", Transitions.target("confirm-offer"));
    }
}
