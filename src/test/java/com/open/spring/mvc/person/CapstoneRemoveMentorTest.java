package com.open.spring.mvc.person;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Taking a mentor's approval for a project back: the rule on Person, and the service that saves it and lists who is
 * approved. FAKE TEST DATA: the accounts and projects are made up.
 */
class CapstoneRemoveMentorTest {

    private static final String PROJECT = "/capstone/fake-test-project/";
    private static final String OTHER = "/capstone/fake-test-other/";

    private final PersonJpaRepository people = mock(PersonJpaRepository.class);
    private PersonDetailsService service;
    private Person mentor;

    @BeforeEach
    void setUp() {
        service = new PersonDetailsService();
        ReflectionTestUtils.setField(service, "personJpaRepository", people);
        mentor = new Person();
        ReflectionTestUtils.setField(mentor, "id", 10L);
        mentor.setUid("fake-test-mentor");
        mentor.setName("Fake Test Mentor");
        mentor.setRoles(new ArrayList<>(List.of("ROLE_MENTOR")));
        mentor.requestCapstone(PROJECT);
        mentor.approveCapstone(PROJECT, "fake-test-teacher");
        when(people.findByIdForCapstoneChange(10L)).thenReturn(mentor);
    }

    @Test
    void anApprovalTakenBackBecomesDeniedAndRecordsWhoDidIt() {
        mentor.removeApprovedCapstone(PROJECT, "fake-test-teacher-2");
        assertEquals("denied", mentor.capstoneStatus(PROJECT));
        assertEquals("fake-test-teacher-2", mentor.getCapstoneMentoring().get(PROJECT).get("decidedBy"));
    }

    @Test
    void aMentorWhoWasRemovedCanApplyAgain() {
        mentor.removeApprovedCapstone(PROJECT, "fake-test-teacher");
        mentor.requestCapstone(PROJECT);
        assertEquals("pending", mentor.capstoneStatus(PROJECT));
    }

    @Test
    void onlyAnApprovalCanBeTakenBack() {
        mentor.requestCapstone(OTHER);                                   // pending
        for (String project : List.of(OTHER, "/capstone/fake-test-never/")) {
            assertThrows(IllegalStateException.class, () -> mentor.removeApprovedCapstone(project, "fake-test-teacher"), project);
        }
        mentor.removeApprovedCapstone(PROJECT, "fake-test-teacher");     // now denied
        assertThrows(IllegalStateException.class, () -> mentor.removeApprovedCapstone(PROJECT, "fake-test-teacher"));
        mentor.markCapstoneInterested(PROJECT);
        assertThrows(IllegalStateException.class, () -> mentor.removeApprovedCapstone(PROJECT, "fake-test-teacher"));
    }

    @Test
    void nobodyTakesBackTheirOwnApproval() {
        assertThrows(IllegalStateException.class, () -> mentor.removeApprovedCapstone(PROJECT, "fake-test-mentor"));
        assertThrows(IllegalStateException.class, () -> mentor.removeApprovedCapstone(PROJECT, null));
        assertEquals("approved", mentor.capstoneStatus(PROJECT));
    }

    @Test
    void aProjectThatIsNotAPermalinkIsRefused() {
        for (String project : List.of("/other/page/", "https://evil.test/capstone/a/", "/capstone/UPPER/", "", "/capstone/" + "a".repeat(130) + "/")) {
            assertThrows(IllegalArgumentException.class, () -> mentor.removeApprovedCapstone(project, "fake-test-teacher"), project);
        }
        assertThrows(IllegalArgumentException.class, () -> mentor.removeApprovedCapstone(null, "fake-test-teacher"));
    }

    @Test
    void theServiceSavesTheChange() {
        service.removeCapstoneMentor(10L, PROJECT, "fake-test-teacher");
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(people).writeCapstoneMentoring(eq(10L), json.capture());
        assertTrue(json.getValue().contains("\"denied\"") && !json.getValue().contains("\"approved\""), json.getValue());
    }

    @Test
    void theServiceSavesNothingForARefusedChange() {
        mentor.removeApprovedCapstone(PROJECT, "fake-test-teacher");
        assertThrows(IllegalStateException.class, () -> service.removeCapstoneMentor(10L, PROJECT, "fake-test-teacher"));
        assertThrows(IllegalArgumentException.class, () -> service.removeCapstoneMentor(99L, PROJECT, "fake-test-teacher"));
        verify(people, never()).writeCapstoneMentoring(any(), any());
    }

    @Test
    void theTableListsEveryApprovalWithNoEmailOrUid() {
        mentor.requestCapstone(OTHER);                                   // pending: not listed
        Person lostRole = new Person();
        ReflectionTestUtils.setField(lostRole, "id", 11L);
        lostRole.setUid("fake-test-former-mentor");
        lostRole.setName("Fake Test Former Mentor");
        lostRole.setRoles(new ArrayList<>(List.of("ROLE_USER")));      // no ROLE_MENTOR any more, still listed
        lostRole.requestCapstone(OTHER);
        lostRole.approveCapstone(OTHER, "fake-test-teacher");
        when(people.findByCapstoneMentoringIsNotNull()).thenReturn(List.of(mentor, lostRole));

        List<Map<String, Object>> rows = service.approvedCapstoneMentors();
        assertEquals(2, rows.size());
        assertEquals(List.of("personId", "mentor", "project", "approvedAt"), new ArrayList<>(rows.get(0).keySet()));
        assertEquals(10L, rows.get(0).get("personId"));
        assertEquals(PROJECT, rows.get(0).get("project"));
        assertEquals("Fake Test Former Mentor", rows.get(1).get("mentor"));
        assertEquals(OTHER, rows.get(1).get("project"));
    }

    @Test
    void theTableIsEmptyWhenNobodyIsApproved() {
        mentor.removeApprovedCapstone(PROJECT, "fake-test-teacher");
        when(people.findByCapstoneMentoringIsNotNull()).thenReturn(List.of(mentor));
        assertTrue(service.approvedCapstoneMentors().isEmpty());
        assertNull(mentor.getCapstoneMentoring().get(PROJECT).get("approvedAt"));
    }
}
