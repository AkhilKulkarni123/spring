package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.*;
import static com.open.spring.mvc.assignments.SixBandGradingFixtures.*;
import java.util.List;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AiRubricAssessmentTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<AssignmentRubricService.HackWeight> hacks = List.of(
        new AssignmentRubricService.HackWeight("Hack #1", 60, "First"),
        new AssignmentRubricService.HackWeight("Hack #2", 40, "Second"));

    @ParameterizedTest
    @CsvSource({".9,1", ".88,.95", ".85,.9", ".77,.7", ".66,.5", ".55,0"})
    void acceptsEveryBandAtItsUnroundedEligibilityThreshold(double band, double attempted) throws Exception {
        var result = AiRubricAssessment.parse(json.readTree(response(band,
            List.of(component("Assignment", attempted, attempted * .8)))), List.of());
        assertEquals(band, result.band());
        assertEquals(attempted * 100, result.attemptedPercent(), 1e-9);
    }
    @ParameterizedTest
    @CsvSource({".9,.999999,.88", ".88,.949999,.85", ".85,.899999,.77", ".77,.699999,.66", ".66,.499999,.55"})
    void lowersBelowThresholdEvenWhenDisplayWouldRoundUp(double band, double attempted, double eligible) throws Exception {
        var body = json.readTree(response(band, List.of(component("Assignment", attempted, attempted * .8))));
        var result = AiRubricAssessment.parse(body, List.of());
        assertEquals(eligible, result.band());
        assertTrue(result.summary().contains("Final AI Grade: " + eligible + "\nGrade lowered from the AI's proposed " + band));
    }
    @Test void lowersAnIneligibleBandToTheHighestOneTheWeightedAttemptAllows() throws Exception {
        var weighted = List.of(new AssignmentRubricService.HackWeight("Hack #1", 20, "Redirect"),
            new AssignmentRubricService.HackWeight("Hack #2", 20, "Copy"),
            new AssignmentRubricService.HackWeight("Hack #3", 60, "Levels"));
        var partial = AiRubricAssessment.parse(json.readTree(response(.77, List.of(component("Hack #1", 1, .5),
            component("Hack #2", 1, .5), component("Hack #3", .2, .1)))), weighted);
        assertEquals(52, partial.attemptedPercent());
        assertEquals(.66, partial.band());
        assertEquals(2, partial.quality());
        var little = AiRubricAssessment.parse(json.readTree(response(.66, List.of(component("Hack #1", 0, 0),
            component("Hack #2", 1, .25), component("Hack #3", 0, 0)))), weighted);
        assertEquals(.55, little.band());
        assertTrue(little.summary().contains("does not meet that band's minimum"));
    }
    @Test void neverRaisesAnEligibleBand() throws Exception {
        var result = AiRubricAssessment.parse(json.readTree(response(.66, List.of(component("Assignment", 1, 1)))), List.of());
        assertEquals(.66, result.band());
        assertFalse(result.summary().contains("Grade lowered"));
    }
    @ParameterizedTest
    @CsvSource({".88,.950001", ".85,.900001", ".77,.700001", ".66,.500001"})
    void acceptsJustAboveEachThreshold(double band, double attempted) throws Exception {
        var body = json.readTree(response(band, List.of(component("Assignment", attempted, attempted * .8))));
        assertEquals(band, AiRubricAssessment.parse(body, List.of()).band());
    }
    @Test void invalidAssignmentWeightsAreNotRedistributed() throws Exception {
        var body = json.readTree(twoHacks());
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body,
            List.of(new AssignmentRubricService.HackWeight("Hack #1",0,"Missing weight"))));
    }
    @Test void highAttemptWithLowCorrectnessMayReceiveLowerBand() throws Exception {
        var result = AiRubricAssessment.parse(json.readTree(response(.55,
            List.of(component("Assignment", 1, 0)))), List.of());
        assertEquals(100, result.attemptedPercent());
        assertEquals(0, result.earnedPercent());
        assertEquals(.55, result.band());
    }
    @Test void whollyIncorrectWorkCannotReceiveAnUpperBand() throws Exception {
        var result = AiRubricAssessment.parse(json.readTree(response(.9, List.of(component("Assignment",1,0)))), List.of());
        assertEquals(.55, result.band());
        assertTrue(result.summary().contains("because no component earned credit."));
    }
    @Test void weightsComeFromAssignmentAndAttemptIsDistinctFromCorrectness() throws Exception {
        var result = AiRubricAssessment.parse(json.readTree(response(.85,
            List.of(component("Hack #2", .9, .5), component("Hack #1", 1, 1)))), hacks);
        assertEquals(96, result.attemptedPercent());
        assertEquals(80, result.earnedPercent());
        assertTrue(result.summary().contains("AI-assessed evidence"));
        assertTrue(result.summary().contains("Next Learning Step:"));
    }
    @Test void rejectsMissingDuplicateForeignOrInconsistentComponents() throws Exception {
        for (var components : List.of(List.of(component("Hack #1", 1, 1)),
                List.of(component("Hack #1", 1, 1), component("Hack #1", 1, 1)),
                List.of(component("Hack #1", 1, 1), component("Foreign", 1, 1)),
                List.of(component("Hack #1", .5, 1), component("Hack #2", 1, 1)),
                List.of(component("Hack #1", 1.1, 1), component("Hack #2", 1, 1)))) {
            var body = json.readTree(response(.55, components));
            assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body, hacks));
        }
    }
    /** Gemini's real reply for a GitHub Pages (index.md) submission copied each whole prompt line as the identifier. */
    @Test void acceptsAComponentNamedByItsWholePromptLine() throws Exception {
        var weighted = List.of(new AssignmentRubricService.HackWeight("Hack #1", 20, ": Redirect the Home Page"),
            new AssignmentRubricService.HackWeight("Hack #2", 20, ": Make Your Own Game Project"),
            new AssignmentRubricService.HackWeight("Hack #3", 60, ": Build and Connect Four Levels"));
        var result = AiRubricAssessment.parse(json.readTree(response(.77, List.of(
            component("Hack #1 (weight 20.0): : Redirect the Home Page Point the portfolio's root `index.md` ...", 0, 0),
            component("Hack #2 (weight 20.0): : Make Your Own Game Project Copy the existing Gamify folder ...", .7, .5),
            component("Hack #3 (weight 60.0): : Build and Connect Four Levels ... ### Live Review ...", 1, .95)))), weighted);
        assertEquals(.77, result.band());
        assertEquals(74, result.attemptedPercent());
        assertTrue(result.summary().contains("\nHack #1: attempted 0.0%"));
    }
    @Test void aPrefixNeverMatchesALongerIdentifierOrTwoAtOnce() {
        var ten = List.of(new AssignmentRubricService.HackWeight("Hack #1", 50, "One"),
            new AssignmentRubricService.HackWeight("Hack #10", 50, "Ten"));
        assertEquals("Hack #10", AiRubricAssessment.component("Hack #10 (weight 50.0): Ten", ten).hack());
        assertEquals("Hack #1", AiRubricAssessment.component(" Hack #1: One ", ten).hack());
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.component("Hack #100", ten));
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.component("Hack", ten));
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.component("", ten));
    }
    @Test void aPrefixedNameStillCountsAsADuplicate() throws Exception {
        var body = json.readTree(response(.55, List.of(component("Hack #1", 1, 1), component("Hack #1 (weight 60.0): First", 1, 1))));
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body, hacks));
    }
    @Test void rejectsOldContractsUnsupportedBandsAndMissingExplanations() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(json.readTree("{\"score\":0.9}"), List.of()));
        for (String field : List.of("understanding", "execution", "engagement", "rationale", "nextStep")) {
            var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(completeAssignment());
            body.remove(field);
            assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body, List.of()));
        }
        var body = json.readTree(response(.75, List.of(component("Assignment",1,1))));
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body,List.of()));
    }
}
