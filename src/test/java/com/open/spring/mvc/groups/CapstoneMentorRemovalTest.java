package com.open.spring.mvc.groups;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.test.util.ReflectionTestUtils;

import com.open.spring.mvc.groups.CapstoneMentorGroups.Removal;
import com.open.spring.mvc.groups.CapstoneMentorGroups.RemovalStatus;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * A mentor whose approval was taken back is taken out of the project's group chat.
 *
 * <p>FAKE TEST DATA: every person, group and project is made up, and its name starts with fake-test.
 */
class CapstoneMentorRemovalTest {

    private static final String PROJECT = "/capstone/fake-test-project/";
    private static final String SAME_GROUP_PROJECT = "/capstone/fake-test-twin/";
    private static final String OTHER_GROUP_PROJECT = "/capstone/fake-test-other/";
    private static final String GROUP = "fake-test-team";

    private final GroupsJpaRepository groups = mock(GroupsJpaRepository.class);
    private final PersonJpaRepository people = mock(PersonJpaRepository.class);
    private final ClassGroupMembershipService classGroups = mock(ClassGroupMembershipService.class);
    private final CapstoneGroupMap map = new CapstoneGroupMap("{\"" + PROJECT + "\": \"" + GROUP + "\", \""
            + SAME_GROUP_PROJECT + "\": \"" + GROUP + "\", \"" + OTHER_GROUP_PROJECT + "\": \"fake-test-elsewhere\"}");
    private CapstoneMentorGroups service;
    private Person mentor;
    private Person teacher;

    private static Person person(long id, String uid, String... roles) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(uid);
        person.setName("Fake Test " + uid);
        person.setRoles(new ArrayList<>(List.of(roles)));
        return person;
    }

    private Groups group(Person... members) {
        Groups group = new Groups(GROUP, "1", "fake-test-course", new ArrayList<>(List.of(members)));
        when(groups.findByName(GROUP)).thenReturn(Optional.of(group));
        return group;
    }

    /** The mentor's approval for the project is already taken back, which is when the chat is changed. */
    private void approvedFor(String... projects) {
        for (String project : projects) {
            mentor.requestCapstone(project);
            mentor.approveCapstone(project, "fake-test-teacher");
        }
    }

    @BeforeEach
    void setUp() {
        service = new CapstoneMentorGroups(map, groups, people, classGroups);
        mentor = person(10, "fake-test-mentor", "ROLE_MENTOR");
        teacher = person(1, "fake-test-teacher", "ROLE_TEACHER");
        when(people.findById(10L)).thenReturn(Optional.of(mentor));
        when(people.findByUid("fake-test-teacher")).thenReturn(teacher);
    }

    @Test
    void aMentorWhoseApprovalWasTakenBackIsTakenOutOfTheProjectsGroup() {
        Person student = person(2, "fake-test-student-1", "ROLE_STUDENT");
        Groups team = group(student, mentor);
        Removal removal = service.removeMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(RemovalStatus.REMOVED, removal.status());
        assertEquals(GROUP, removal.group());
        assertNull(removal.warning());
        assertFalse(team.getGroupMembers().contains(mentor));
        assertTrue(team.getGroupMembers().contains(student), "only the mentor leaves");
        assertFalse(mentor.getGroups().contains(team));
        verify(groups).save(team);
    }

    @Test
    void aMentorStillApprovedForAnotherProjectWithTheSameGroupStays() {
        approvedFor(SAME_GROUP_PROJECT);
        Groups team = group(person(2, "fake-test-student-1", "ROLE_STUDENT"), mentor);
        Removal removal = service.removeMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(RemovalStatus.KEPT, removal.status());
        assertEquals(GROUP, removal.group());
        assertTrue(team.getGroupMembers().contains(mentor));
        verify(groups, never()).save(any());
    }

    @Test
    void anApprovalForAProjectWithADifferentGroupDoesNotKeepThemHere() {
        approvedFor(OTHER_GROUP_PROJECT);
        Groups team = group(person(2, "fake-test-student-1", "ROLE_STUDENT"), mentor);
        assertEquals(RemovalStatus.REMOVED, service.removeMentor(10L, PROJECT, "fake-test-teacher").status());
        assertFalse(team.getGroupMembers().contains(mentor));
    }

    @Test
    void anApprovalThatIsNotApprovedAnymoreDoesNotKeepThemEither() {
        mentor.requestCapstone(SAME_GROUP_PROJECT);   // only pending for the twin project
        Groups team = group(mentor);
        assertEquals(RemovalStatus.REMOVED, service.removeMentor(10L, PROJECT, "fake-test-teacher").status());
        assertFalse(team.getGroupMembers().contains(mentor));
    }

    @Test
    void aMentorWhoIsNotInTheGroupIsLeftAlone() {
        group(person(2, "fake-test-student-1", "ROLE_STUDENT"));
        Removal removal = service.removeMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(RemovalStatus.NOT_IN, removal.status());
        assertNull(removal.warning());
        verify(groups, never()).save(any());
    }

    @Test
    void aGroupThatIsNotMadeYetHasNobodyToTakeThemOutOf() {
        when(groups.findByName(GROUP)).thenReturn(Optional.empty());
        assertEquals(RemovalStatus.NOT_IN, service.removeMentor(10L, PROJECT, "fake-test-teacher").status());
        verify(groups, never()).save(any());
    }

    @Test
    void aProjectWithNoGroupInTheFileHasNoChatToChange() {
        Removal removal = service.removeMentor(10L, "/capstone/fake-test-unlisted/", "fake-test-teacher");
        assertEquals(RemovalStatus.NOT_IN, removal.status());
        assertNull(removal.group());
        verify(groups, never()).findByName(any());
        verify(groups, never()).save(any());
    }

    @Test
    void aMentorWhoCannotBeFoundIsAWarning() {
        Removal removal = service.removeMentor(99L, PROJECT, "fake-test-teacher");
        assertEquals(RemovalStatus.NOT_REMOVED, removal.status());
        assertTrue(removal.warning().contains("could not be found"), removal.warning());
        verify(groups, never()).save(any());
    }

    @Test
    void severalGroupsWithTheSameNameIsAWarningAndChangesNothing() {
        when(groups.findByName(GROUP)).thenThrow(new IncorrectResultSizeDataAccessException(1, 2));
        Removal removal = service.removeMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(RemovalStatus.NOT_REMOVED, removal.status());
        assertTrue(removal.warning().contains("More than one group") && removal.warning().contains("Messages"), removal.warning());
        verify(groups, never()).save(any());
    }

    @Test
    void someoneWhoMayNotRemoveMentorsGetsAWarningAndTheMentorStays() {
        Person otherMentor = person(11, "fake-test-mentor-2", "ROLE_MENTOR");
        when(people.findByUid("fake-test-mentor-2")).thenReturn(otherMentor);
        Groups team = group(person(2, "fake-test-student-1", "ROLE_STUDENT"), mentor);
        Removal removal = service.removeMentor(10L, PROJECT, "fake-test-mentor-2");
        assertEquals(RemovalStatus.NOT_REMOVED, removal.status());
        assertTrue(removal.warning().contains("Remove them in Messages"), removal.warning());
        assertTrue(team.getGroupMembers().contains(mentor));
        verify(groups, never()).save(any());
    }

    @Test
    void aDeciderWhoCannotBeFoundIsRefusedWithoutAnError() {
        Groups team = group(person(2, "fake-test-student-1", "ROLE_STUDENT"), mentor);
        Removal removal = service.removeMentor(10L, PROJECT, "fake-test-nobody");
        assertEquals(RemovalStatus.NOT_REMOVED, removal.status());
        assertTrue(team.getGroupMembers().contains(mentor));
        verify(groups, never()).save(any());
    }
}
