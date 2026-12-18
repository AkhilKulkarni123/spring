package com.open.spring.mvc.assignments;

import java.text.SimpleDateFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.groups.Groups;
import com.open.spring.mvc.synergy.SynergyGrade;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Data
@Entity(name = "AssignmentEntity")
@Table(name = "assignment")
@Getter
@Setter
@NoArgsConstructor
public class Assignment {
    public static final String DEFAULT_AI_RUBRIC = """
Score 0.90 — High Quality / Exemplar
All weighted work meaningfully attempted; exceptional understanding and substantially correct execution without meaningful mistakes. Optional extensions are not required.

Score 0.88 — Complete / Strong Understanding
At least 95% attempted; required understanding demonstrated with small imperfections allowed.

Score 0.85 — Mostly Complete / Developing Understanding
At least 90% attempted; meaningful errors or omissions remain.

Score 0.77 — Limited / Partial Understanding
At least 70% attempted; substantial work is missing, incomplete, or incorrect.

Score 0.66 — Insufficient / Minimal Understanding
At least 50% attempted; significant gaps in understanding or execution.

Score 0.55 — No Meaningful Attempt
Less than 50% meaningfully attempted, unchanged starter code, irrelevant work, or entirely incorrect work.

Attempt thresholds limit eligibility; they do not guarantee a band. Use correctness and understanding to select a lower band when warranted. Evaluate the current supplied work, respect assignment weights, encourage retries, and never infer motivation from length or style.
            """;

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private Long id;

    @Column(unique=false)
    @NotEmpty
    private String name;

    @NotEmpty
    private String type;

    private String assignmentType;

    private String description;

    /**
     * The lesson page this assignment was auto-created for, canonicalized via
     * {@link AssignmentContentUrls#canonicalize(String)}. Indexed (see
     * AssignmentContentUrlMigration) so /api/assignments/auto-create can look an
     * existing assignment up directly instead of scanning every row's description.
     */
    @Column(name = "content_url", unique = true)
    private String contentUrl;

    @Column(columnDefinition = "TEXT")
    private String aiRubric;

    /**
     * JSON list of the page's weighted hacks ("Hack #1 (Weight: 60%)" headings), parsed from
     * the page content on auto-create by {@link AssignmentRubricService#hackWeightsJson}.
     * When set, AI grading scores each hack separately and weights the grade by them.
     */
    @Column(columnDefinition = "TEXT")
    private String hackWeights;

    @NotEmpty
    private String dueDate;

    @NotEmpty
    private String timestamp;

    @OneToMany(mappedBy="assignment", cascade=CascadeType.ALL, orphanRemoval=true)
    @JsonIgnore
    private List<AssignmentSubmission> submissions;

    @ManyToMany
    @JoinTable(
        name = "assignment_person",
        joinColumns = @JoinColumn(name = "assignment_id"),
        inverseJoinColumns = @JoinColumn(name = "person_id")
    )
    private List<Person> assignedGraders;

    /**
     * People who own this assignment and may manage its submissions.
     *
     * Deliberately separate from assignedGraders: a grader is assigned work on an
     * assignment, a creator owns it. The list is synchronized from Pages frontmatter
     * (assignment_creator_uids) and is never cascaded to Person, so removing a creator
     * only drops the join row. Excluded from equals/hashCode because Person inherits
     * identity equality from Submitter, which makes whole-entity comparison unreliable
     * and would force the lazy collection to load.
     */
    @ManyToMany
    @JoinTable(
        name = "assignment_creators",
        joinColumns = @JoinColumn(name = "assignment_id"),
        inverseJoinColumns = @JoinColumn(name = "person_id")
    )
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    private List<Person> creators = new ArrayList<>();

    /** Canonical course groups declared by the page's existing courses frontmatter. */
    @ManyToMany
    @JoinTable(
        name = "assignment_course_groups",
        joinColumns = @JoinColumn(name = "assignment_id"),
        inverseJoinColumns = @JoinColumn(name = "group_id")
    )
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    private List<Groups> courseGroups = new ArrayList<>();

    @OneToMany(mappedBy="assignment", cascade=CascadeType.ALL, orphanRemoval=true)
    @JsonIgnore
    private List<SynergyGrade> grades;

    @NotNull
    private Double points;

    // Set by AssignmentClosureService when a teacher closes the assignment; grades are final from
    // then on. Not updatable through save(), so a stale copy can't reopen it.
    @Column(updatable = false)
    private LocalDateTime closedAt;

    @Column(updatable = false)
    private Long closedById;

    // The page's `team_teach: true`, set only by the Pages sync bot. Its homework waits for
    // the submitter's complete lesson feedback (mvc/lessonfeedback). Null means false.
    @Column(name = "team_teach")
    private Boolean teamTeach;

    // The lesson's unit key, such as "java:2" (primary topic and the unit number in its title), set
    // only by the Pages sync bot; null when the title names no unit. Lesson requirements
    // (mvc/lessonrequirements) count lessons by unit.
    @Column(name = "unit")
    private String unit;

    // Optional assignment resource metadata linked to this assignment ID.
    private String resourceType;
    private String resourceUrl;
    private String resourceFilename;
    private String resourceStoragePath;

    private Long presentationLength;

    @Convert(converter = AssignmentQueueConverter.class)
    private AssignmentQueue assignmentQueue;

    private static DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public void resetQueue() {
        assignmentQueue.reset();
    }

    // Initialize working list with all provided people
    public void initQueue(List<String> people, Long duration) {
        assignmentQueue.getWorking().addAll(people);
        presentationLength = duration;
    }

    // Add person to waiting and remove from working
    public void addQueue(String person) {
        assignmentQueue.getWorking().remove(person);
        assignmentQueue.getWaiting().add(person);
    }

    // Remove person from waiting and add to working
    public void removeQueue(String person) {
        assignmentQueue.getWaiting().remove(person);
        assignmentQueue.getWorking().add(person);
    }

    // Remove person from waiting and add to completed
    public void doneQueue(String person) {
        assignmentQueue.getWaiting().remove(person);
        assignmentQueue.getCompleted().add(person);
    }

    public boolean isClosed() {
        return closedAt != null;
    }

    // Constructor.
    public Assignment(String name, String type, String description, Double points, String dueDate, String assignmentType) {
        this.name = name;
        this.type = type;
        this.assignmentType = (assignmentType == null || assignmentType.isBlank()) ? "File" : assignmentType;
        this.description = description;
        this.aiRubric = DEFAULT_AI_RUBRIC;
        this.points = points;
        this.dueDate = dueDate; 
        this.timestamp = LocalDateTime.now().format(formatter); // fixed formatting ahhh
        this.resourceType = "none";
        this.resourceUrl = null;
        this.resourceFilename = null;
        this.resourceStoragePath = null;
        // This line is not needed as converter will reset to null after it takes in an empty queue
        // this.assignmentQueue = new AssignmentQueue();
    }

    public Assignment(String name, String type, String description, Double points, String dueDate) {
        this(name, type, description, points, dueDate, "File");
    }

    public void setUrlResource(String url) {
        this.resourceType = "url";
        this.resourceUrl = url;
        this.resourceFilename = null;
        this.resourceStoragePath = null;
    }

    public void setUrlResource(String url, String uploaderUid) {
        this.resourceType = "url";
        this.resourceUrl = url;
        this.resourceFilename = null;
        this.resourceStoragePath =
            (uploaderUid == null || uploaderUid.isBlank()) ? null : uploaderUid + "/url-resource";
    }

    public void setFileResource(String originalFilename, String storagePath) {
        this.resourceType = "file";
        this.resourceFilename = originalFilename;
        this.resourceStoragePath = storagePath;
        this.resourceUrl = null;
    }

    public static Assignment[] init() {
        return new Assignment[] {
            new Assignment("Assignment 1", "Class Homework", "Unit 1 Homework", 1.0, "10/25/2024", "File"),
            new Assignment("Sprint 1 Live Review", "Live Review", "The final review for sprint 1", 1.0, "11/2/2024", "File"),
            new Assignment("Seed", "Seed", "The student's seed grade", 1.0, "11/2/2080", "File"),
        };
    }

    public List<Person> getAssignedGraders() {
        return assignedGraders;
    }

    /**
     * Never returns null: assignments created before the creators join table existed
     * load with no collection at all, and callers treat "no creators" as legacy/unassigned.
     */
    public List<Person> getCreators() {
        if (creators == null) {
            creators = new ArrayList<>();
        }
        return creators;
    }

    public void setAssignedGraders(List<com.open.spring.mvc.person.Person> persons) {
        this.assignedGraders = persons;
    }

    @Override
    public String toString(){
        return this.name;
    }

    public Long getId() {
        return id;
    }

    
    public String getName() {
        return name;
    }
    
    public String getType() {
        return type;
    }

    public String getAssignmentType(){
        return assignmentType;
    }
    
    public String getDescription() {
        return description;
    }
    
    public String getDueDate() {
        return dueDate;
    }
    
    public String getTimestamp() {
        return timestamp;
    }
    
    public List<AssignmentSubmission> getSubmissions() {
        return submissions;
    }
    
    public List<SynergyGrade> getGrades() {
        return grades;
    }
    
    public Double getPoints() {
        return points;
    }
    
    public Long getPresentationLength() {
        return presentationLength;
    }
    
    public AssignmentQueue getAssignmentQueue() {
        return assignmentQueue;
    }

    public String formatTimestamp(Date date) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        return sdf.format(date);
    }
    
}
