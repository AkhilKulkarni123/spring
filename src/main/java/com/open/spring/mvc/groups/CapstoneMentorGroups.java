package com.open.spring.mvc.groups;

import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * Puts a mentor in the group chat of a Capstone project once a teacher or admin has approved them for it.
 *
 * <p>The group is the one {@link CapstoneGroupMap} names for the project. The same rules apply as when a person adds
 * a mentor in Messages ({@link MentorRules#addMember}), with one difference: a group is not refused for having fewer
 * than {@link MentorRules#MIN_TEAM_SIZE} members who aren't mentors. The mentor is added then, and
 * {@link MentorRules#useGroup} still keeps the chat closed to them until the team has that many.
 *
 * <p>Nothing here can undo an approval. When the mentor can't be put in a chat (the project has no group in the file,
 * the group isn't made yet, it is a class group, or the mentor isn't a verified mentor) the answer is a warning, which
 * is also logged, and the approval stands.
 */
@Service
public class CapstoneMentorGroups {

    private static final Logger log = LoggerFactory.getLogger(CapstoneMentorGroups.class);

    /** What happened: the mentor is now in the group, was already, or wasn't put in one (see {@link Outcome#warning}). */
    public enum Status {
        ADDED, ALREADY_IN, NOT_ADDED
    }

    /** The result of one approval: the group's name when there is one, and a sentence for a person when not added. */
    public record Outcome(Status status, String group, String warning) {
    }

    /**
     * What happened to the mentor's place in the chat after their approval was taken back: they were taken out,
     * were not in it, or stay because another project they are approved for uses the same group. NOT_REMOVED means
     * they may still be in it, and the warning says why.
     */
    public enum RemovalStatus {
        REMOVED, NOT_IN, KEPT, NOT_REMOVED
    }

    /** The result of taking one approval back: the group's name when there is one, and a sentence when not removed. */
    public record Removal(RemovalStatus status, String group, String warning) {
    }

    private final CapstoneGroupMap groupMap;
    private final GroupsJpaRepository groupsRepository;
    private final PersonJpaRepository personRepository;
    private final ClassGroupMembershipService classGroups;

    public CapstoneMentorGroups(CapstoneGroupMap groupMap, GroupsJpaRepository groupsRepository,
            PersonJpaRepository personRepository, ClassGroupMembershipService classGroups) {
        this.groupMap = groupMap;
        this.groupsRepository = groupsRepository;
        this.personRepository = personRepository;
        this.classGroups = classGroups;
    }

    /**
     * Call after the approval is saved.
     *
     * @param mentorId the approved mentor
     * @param project the project's permalink
     * @param deciderUid the teacher or admin who approved, who is the one adding the mentor
     */
    @Transactional
    public Outcome addApprovedMentor(Long mentorId, String project, String deciderUid) {
        Person mentor = mentorId == null ? null : personRepository.findById(mentorId).orElse(null);
        if (mentor == null) {
            return notAdded(null, "The mentor could not be found, so no chat group was changed.", project);
        }
        String who = mentor.getName() == null ? "The mentor" : mentor.getName();

        Optional<String> groupName = groupMap.groupFor(project);
        if (groupName.isEmpty()) {
            return notAdded(null, "No chat group is set for " + project + ", so " + who + " was not added to one. "
                    + "Add the project to " + CapstoneGroupMap.RESOURCE + ".", project);
        }
        String name = groupName.get();
        if (!MentorRules.isMentor(mentor)) {
            return notAdded(name, who + " is not a verified mentor, so they were not added to " + name + ".", project);
        }

        Groups group;
        try {
            group = groupsRepository.findByName(name).orElse(null);
        } catch (IncorrectResultSizeDataAccessException several) {
            return notAdded(name, "More than one group is named \"" + name + "\", so " + who + " was not added to one.", project);
        }
        if (group == null) {
            return notAdded(name, "There is no group named \"" + name + "\" in Messages yet, so " + who
                    + " was not added. Make the group, then add them.", project);
        }

        List<Person> members = group.getGroupMembers();
        if (MentorRules.isMember(mentor, members)) {
            return new Outcome(Status.ALREADY_IN, name, null);
        }
        Person decider = deciderUid == null ? null : personRepository.findByUid(deciderUid);
        Optional<MentorRules.Refusal> refusal = MentorRules.addMember(decider, mentor, classGroups.isClassGroup(name), members)
                .filter(why -> why != MentorRules.Refusal.TEAM_TOO_SMALL);
        if (refusal.isPresent()) {
            return notAdded(name, who + " was not added to \"" + name + "\": " + refusal.get().message(), project);
        }

        group.addPerson(mentor);
        groupsRepository.save(group);
        log.info("Capstone mentor added to the team chat: project={} group={}", project, name);
        return new Outcome(Status.ADDED, name, null);
    }

    /**
     * Call after the approval has been taken back. Takes the mentor out of the project's group chat, so they stop
     * reading it. They stay when they are still approved for another project that uses the same group.
     *
     * <p>Like {@link #addApprovedMentor}, nothing here undoes the change that was saved: a problem is a warning.
     *
     * @param mentorId the mentor whose approval was taken back
     * @param project the project's permalink
     * @param deciderUid the teacher or admin who took it back, who is the one removing the mentor
     */
    @Transactional
    public Removal removeMentor(Long mentorId, String project, String deciderUid) {
        Person mentor = mentorId == null ? null : personRepository.findById(mentorId).orElse(null);
        if (mentor == null) {
            return notRemoved(null, "The mentor could not be found, so no chat group was changed.", project);
        }
        String who = mentor.getName() == null ? "The mentor" : mentor.getName();

        Optional<String> groupName = groupMap.groupFor(project);
        if (groupName.isEmpty()) {
            return new Removal(RemovalStatus.NOT_IN, null, null);
        }
        String name = groupName.get();
        if (approvedForAnotherProjectIn(mentor, project, name)) {
            return new Removal(RemovalStatus.KEPT, name, null);
        }

        Groups group;
        try {
            group = groupsRepository.findByName(name).orElse(null);
        } catch (IncorrectResultSizeDataAccessException several) {
            return notRemoved(name, "More than one group is named \"" + name + "\", so " + who
                    + " was not taken out of one. Remove them in Messages.", project);
        }
        if (group == null) {
            return new Removal(RemovalStatus.NOT_IN, name, null);
        }

        List<Person> members = group.getGroupMembers();
        Optional<Person> inGroup = members.stream()
                .filter(member -> java.util.Objects.equals(member.getId(), mentor.getId())).findFirst();
        if (inGroup.isEmpty()) {
            return new Removal(RemovalStatus.NOT_IN, name, null);
        }
        Person decider = deciderUid == null ? null : personRepository.findByUid(deciderUid);
        Optional<MentorRules.Refusal> refusal = MentorRules.removeMember(decider, mentor, members);
        if (refusal.isPresent()) {
            return notRemoved(name, who + " was not taken out of \"" + name + "\": " + refusal.get().message()
                    + " Remove them in Messages.", project);
        }

        group.removePerson(inGroup.get());
        groupsRepository.save(group);
        log.info("Capstone mentor taken out of the team chat: project={} group={}", project, name);
        return new Removal(RemovalStatus.REMOVED, name, null);
    }

    /** Whether the mentor is approved for a project other than this one whose chat is the same group. */
    private boolean approvedForAnotherProjectIn(Person mentor, String project, String groupName) {
        if (mentor.getCapstoneMentoring() == null) {
            return false;
        }
        return mentor.getCapstoneMentoring().entrySet().stream()
                .filter(entry -> !entry.getKey().equals(project))
                .filter(entry -> Person.CAPSTONE_APPROVED.equals(entry.getValue().get("status")))
                .anyMatch(entry -> groupMap.groupFor(entry.getKey()).filter(groupName::equals).isPresent());
    }

    private static Removal notRemoved(String group, String warning, String project) {
        log.warn("Capstone mentor not taken out of a chat group (project={}): {}", project, warning);
        return new Removal(RemovalStatus.NOT_REMOVED, group, warning);
    }

    private static Outcome notAdded(String group, String warning, String project) {
        log.warn("Capstone mentor not added to a chat group (project={}): {}", project, warning);
        return new Outcome(Status.NOT_ADDED, group, warning);
    }
}
