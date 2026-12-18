package com.open.spring.mvc.assignments;

import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.S3uploads.FileHandler;
import com.open.spring.mvc.assignments.AssignmentCourseSyncService.UnknownCourseException;
import com.open.spring.mvc.assignments.AssignmentCreatorSyncService.UnknownCreatorException;
import com.open.spring.mvc.groups.GroupsJpaRepository;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

import jakarta.transaction.Transactional;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@RestController
@RequestMapping("/api/assignments")
public class AssignmentsApiController {

    private Logger logger = LoggerFactory.getLogger(getClass());

    @Autowired
    private GroupsJpaRepository groupRepo;

    @Autowired
    private AssignmentJpaRepository assignmentRepo;

    @Autowired
    private AssignmentSubmissionJPA submissionRepo;

    @Autowired
    private PersonJpaRepository personRepo;

    @Autowired
    private FileHandler fileHandler;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AssignmentRubricService rubricService;

    @Autowired
    private AssignmentAiRegradeService aiRegradeService;

    @Autowired
    private AssignmentAuthorizationService assignmentAuthorizationService;

    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Autowired
    private AssignmentCreatorSyncService assignmentCreatorSyncService;

    @Autowired
    private AssignmentCourseSyncService assignmentCourseSyncService;

    @Getter
    @Setter
    @NoArgsConstructor // lets Jackson read the bulk/create request body
    public static class AssignmentDto {
        public Long id;
        public String name;
        public String type;
        public String assignmentType;
        public String description;
        public String aiRubric;
        public Double points;
        public String dueDate;
        public String timestamp;
        public String resourceType;
        public String resourceUrl;
        public String resourceFilename;
        public String resourceStoragePath;
        public String resourceUploadedBy;
        public String contentUrl;
        public List<String> courseCodes;
        /** Owner uids; null on endpoints that do not load the creator relationship. */
        public List<String> creatorUids;
        /** Weighted hacks parsed from the page; empty when the assignment is not hack-weighted. */
        public List<AssignmentRubricService.HackWeight> hackWeights;
        /** A team-taught lesson: students give lesson feedback, and teachers see its Lesson Summary. */
        public boolean teamTeach;
        /** The lesson's unit key, such as "java:2", or null when it has no unit. */
        public String unit;

        public AssignmentDto(
                Assignment assignment,
                List<String> creatorUids,
                List<String> courseCodes) {
            this(assignment);
            this.creatorUids = creatorUids;
            this.courseCodes = courseCodes;
        }

        public AssignmentDto(Assignment assignment) {
            this.id = assignment.getId();
            this.name = assignment.getName();
            this.type = assignment.getType();
            this.assignmentType = assignment.getAssignmentType();
            this.description = assignment.getDescription();
            this.aiRubric = assignment.getAiRubric();
            this.points = assignment.getPoints();
            this.dueDate = assignment.getDueDate();
            this.timestamp = assignment.getTimestamp();
            this.resourceType = assignment.getResourceType();
            this.resourceUrl = assignment.getResourceUrl();
            this.resourceFilename = assignment.getResourceFilename();
            this.resourceStoragePath = assignment.getResourceStoragePath();
            this.resourceUploadedBy = extractResourceUploader(assignment);
            this.contentUrl = assignment.getContentUrl();
            this.hackWeights = AssignmentRubricService.readHackWeights(assignment.getHackWeights());
            this.teamTeach = Boolean.TRUE.equals(assignment.getTeamTeach());
            this.unit = assignment.getUnit();
        }

        private static String extractResourceUploader(Assignment assignment) {
            String path = assignment.getResourceStoragePath();
            if (path == null || path.isBlank()) {
                return "unknown";
            }
            int slash = path.indexOf('/');
            if (slash <= 0) {
                return "unknown";
            }
            return path.substring(0, slash);
        }
    }

    
    @Getter
    @Setter
    public static class PersonSubmissionDto {
        public Long id;
        public String name;
        public String email;
        public String uid;

        public PersonSubmissionDto(Person person) {
            this.id = person.getId();
            this.name = person.getName();
            this.email = person.getEmail();
            this.uid = person.getUid();
        }
    }

    /**
     * A POST endpoint to create an assignment, accepts parametes as FormData.
     * @param name The name of the assignment.
     * @param type The type of assignment.
     * @param description The description of the assignment.
     * @param points The amount of points the assignment is worth.
     * @param dueDate The due date of the assignment, in MM/DD/YYYY format.
     * @return The saved assignment.
     */
    @PostMapping("/create") 
    public ResponseEntity<?> createAssignment(
            @RequestParam String name,
            @RequestParam String type,
            @RequestParam String description,
            @RequestParam(required = false) String aiRubric,
            @RequestParam(required = false) String pageContent,
            @RequestParam Double points,
            @RequestParam String dueDate,
            @RequestParam(required = false, defaultValue = "file") String assignmentType,
            @AuthenticationPrincipal UserDetails userDetails
    ) {
        Person requester = requireTeacherOrAdmin(userDetails);
        logger.debug("createAssignment called with name='{}' type='{}' points={} dueDate='{}' by user={}", name, type, assignmentType, points, dueDate, userDetails==null?"<anon>":userDetails.getUsername());
        Assignment newAssignment = new Assignment(name, type, description, points, dueDate, assignmentType);
        if (aiRubric != null && !aiRubric.isBlank()) {
            newAssignment.setAiRubric(aiRubric.trim());
        } else {
            applyGeneratedRubric(newAssignment, name, description, pageContent, requester);
        }
        newAssignment.setHackWeights(AssignmentRubricService.hackWeightsJson(pageContent));
        normalizeAssignmentSequenceForSqlite();
        Assignment savedAssignment = assignmentRepo.save(newAssignment);
        return new ResponseEntity<>(new AssignmentDto(savedAssignment), HttpStatus.CREATED);
    }

    @PutMapping("/{id}/ai-rubric")
    public ResponseEntity<?> updateAiRubric(
            @PathVariable Long id,
            @RequestBody Map<String, String> request,
            @AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        Assignment assignment = assignmentRepo.findById(id).orElse(null);
        if (assignment == null) {
            return ResponseEntity.notFound().build();
        }
        String rubric = request == null ? null : request.get("rubric");
        if (rubric == null || rubric.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "rubric is required"));
        }
        assignment.setAiRubric(rubric.trim());
        return ResponseEntity.ok(new AssignmentDto(assignmentRepo.save(assignment)));
    }

    @PutMapping("/{id}/details")
    public ResponseEntity<?> updateAssignmentDetails(
            @PathVariable Long id,
            @RequestBody AssignmentUpdateRequest request,
            @AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        Assignment assignment = assignmentRepo.findById(id).orElse(null);
        if (assignment == null) {
            return ResponseEntity.notFound().build();
        }
        if (request == null || request.name == null || request.name.isBlank()
                || request.type == null || request.type.isBlank()
                || request.points == null || request.points < 0
                || request.dueDate == null || request.dueDate.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Name, type, points, and due date are required"));
        }

        assignment.setName(request.name.trim());
        assignment.setType(request.type.trim());
        assignment.setDescription(request.description == null ? "" : request.description.trim());
        assignment.setPoints(request.points);
        assignment.setDueDate(request.dueDate.trim());
        if (request.assignmentType != null && !request.assignmentType.isBlank()) {
            assignment.setAssignmentType(request.assignmentType.trim());
        }
        // Optional, so an omitted URL never clears it. Canonical like auto-create, and unique, since
        // auto-create finds the assignment by this URL.
        if (request.contentUrl != null && !request.contentUrl.isBlank()) {
            String canonicalUrl = AssignmentContentUrls.canonicalize(request.contentUrl);
            Assignment existing = canonicalUrl == null ? null : assignmentRepo.findFirstByContentUrlOrderByIdAsc(canonicalUrl);
            if (canonicalUrl == null || (existing != null && !existing.getId().equals(id))) {
                return ResponseEntity.badRequest().body(Map.of("error", canonicalUrl == null
                        ? "Content URL is not a page URL" : "Another assignment (#" + existing.getId() + ") already uses that content URL"));
            }
            assignment.setContentUrl(canonicalUrl);
        }
        return ResponseEntity.ok(new AssignmentDto(assignmentRepo.save(assignment)));
    }

    @Getter
    @Setter
    public static class AssignmentUpdateRequest {
        public String name;
        public String type;
        public String description;
        public Double points;
        public String dueDate;
        public String assignmentType;
        public String contentUrl;
    }

    /**
     * A GET endpoint to retrieve all the assignments.
     * @return A list of all the assignments.
     */
    @Transactional
    @GetMapping("/")
    public ResponseEntity<?> getAllAssignments() {
        List<Assignment> assignments = assignmentRepo.findAll();
        List<Map<String, String>> simple = new ArrayList<>();
        for (Assignment a : assignments) {
            Map<String, String> map = new HashMap<>();
            map.put("id", String.valueOf(a.getId()));
            map.put("name", a.getName());
            map.put("description", a.getDescription());
            map.put("dueDate", a.getDueDate());
            map.put("points", String.valueOf(a.getPoints()));
            map.put("type", a.getType());
            map.put("assignmentType", a.getAssignmentType());
            map.put("resourceType", String.valueOf(a.getResourceType()));
            map.put("resourceUrl", String.valueOf(a.getResourceUrl()));
            map.put("resourceFilename", String.valueOf(a.getResourceFilename()));
            map.put("resourceStoragePath", String.valueOf(a.getResourceStoragePath()));
            map.put("resourceUploadedBy", extractResourceUploader(a));
            simple.add(map);
        }
        return new ResponseEntity<>(simple, HttpStatus.OK);
    }

    /**
     * Auto-create an assignment from frontmatter.
     * This endpoint is called when assignment: true is set in Jekyll frontmatter.
     * Any authenticated user (student, person, teacher, admin) can create assignments.
     * If an assignment with the same contentUrl already exists, it returns that instead of creating a duplicate.
     *
     * Metadata synchronization is separate from creation: creatorUids, courseCodes, teamTeach and unit are
     * only honored for the trusted Pages bot (ROLE_ASSIGNMENT_SYNC). Browser calls omit the parameter entirely
     * and keep their existing behavior.
     *
     * @param name The name of the assignment (required)
     * @param contentUrl The URL to the lesson page (required)
     * @param description The description of the assignment (optional)
     * @param creatorUids Repeated form fields naming the assignment owners by Person.uid (optional, sync bot only)
     * @param courseCodes Repeated canonical course group names (optional, sync bot only)
     * @param teamTeach The page's team_teach flag: homework waits for lesson feedback (optional, sync bot only)
     * @param unit The page's unit (optional, sync bot only): absent leaves it as it is, blank clears it
     * @param userDetails The authenticated user making the request
     * @return The created or existing assignment with auto-generated ID
     */
    @PostMapping("/auto-create")
    @Transactional
    public ResponseEntity<?> autoCreateAssignment(
            @RequestParam String name,
            @RequestParam String contentUrl,
            @RequestParam(required = false, defaultValue = "") String description,
            @RequestParam(required = false) Double points,
            @RequestParam(required = false) String dueDate,
            @RequestParam(required = false) String assignmentType,
            @RequestParam(required = false) String pageContent,
            @RequestParam(required = false) List<String> creatorUids,
            @RequestParam(required = false) List<String> courseCodes,
            @RequestParam(required = false) Boolean teamTeach,
            @RequestParam(required = false) String unit,
            @AuthenticationPrincipal UserDetails userDetails
    ) {
        // Debug log input
        logger.debug("autoCreateAssignment called with name='{}' contentUrl='{}' description='{}' points={} dueDate='{}' assignmentType='{}' creatorUids={} courseCodes={} userDetails={}", name, contentUrl, description, points, dueDate, assignmentType, creatorUids, courseCodes, userDetails==null?"<anon>":userDetails.getUsername());

        // Check authentication - any authenticated user can create assignments from frontmatter
        if (userDetails == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Authentication required"));
        }
        
        // Validate required parameters
        if (name == null || name.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Assignment name is required"));
        }
        if (contentUrl == null || contentUrl.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Content URL is required"));
        }

        // An omitted type must not reset an existing assignment's configured submission type.
        String requestedAssignmentType = assignmentType == null || assignmentType.isBlank()
            ? null : assignmentType.trim();

        // The browser sends Jekyll's page.url ("/csa/lesson") and the Pages sync script
        // sends the same URL derived from the source file; canonicalizing here is what
        // makes both spellings resolve to one assignment instead of two.
        final String canonicalUrl = AssignmentContentUrls.canonicalize(contentUrl);
        if (canonicalUrl == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Content URL is required"));
        }

        // Ownership is only synchronized when the caller actually sent creatorUids.
        // Absent parameter == legacy behavior, which is what the browser flow relies on.
        boolean synchronizeCreators = creatorUids != null;
        boolean synchronizeCourses = courseCodes != null;
        boolean synchronizeTeamTeach = teamTeach != null;
        // The sync script always sends unit, blank for a page without one, so dropping it clears it.
        boolean synchronizeUnit = unit != null;
        List<Person> resolvedCreators = List.of();
        List<com.open.spring.mvc.groups.Groups> resolvedCourseGroups = List.of();
        if (synchronizeCreators || synchronizeCourses || synchronizeTeamTeach || synchronizeUnit) {
            Person requester = personRepo.findByUid(userDetails.getUsername());
            if (!assignmentAuthorizationService.canSynchronizeAssignmentMetadata(requester)) {
                logger.warn("Rejected assignment metadata synchronization from non-sync user '{}' for contentUrl {}",
                    userDetails.getUsername(), contentUrl);
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Assignment sync role required to set assignment metadata"));
            }
        }
        if (synchronizeCreators) {
            try {
                // Resolve every uid up front so a bad list never creates an assignment
                // and never leaves a partially written creator relationship behind.
                resolvedCreators = assignmentCreatorSyncService.resolveCreators(
                    assignmentCreatorSyncService.normalizeUids(creatorUids));
            } catch (UnknownCreatorException e) {
                logger.warn("Rejected creator synchronization for contentUrl {}: {}", contentUrl, e.getMessage());
                return ResponseEntity.badRequest().body(Map.of(
                    "error", "Unknown creator uid(s)",
                    "unknownCreatorUids", e.getUnknownUids()));
            }
        }
        if (synchronizeCourses) {
            try {
                resolvedCourseGroups = assignmentCourseSyncService.resolveCourseGroups(
                    assignmentCourseSyncService.normalizeCourseCodes(courseCodes));
            } catch (UnknownCourseException e) {
                logger.warn("Rejected course synchronization for contentUrl {}: {}", contentUrl, e.getMessage());
                return ResponseEntity.badRequest().body(Map.of(
                    "error", "Unknown course code(s)",
                    "unknownCourseCodes", e.getUnknownCourseCodes()));
            } catch (IllegalArgumentException e) {
                return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
            }
        }
        String resolvedUnit;
        try {
            resolvedUnit = AssignmentUnits.normalize(unit);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }

        double resolvedPoints = points != null ? points : 1.0;
        String resolvedDueDate = (dueDate != null && !dueDate.trim().isEmpty())
            ? dueDate.trim()
            : LocalDate.now().plusDays(3).format(DateTimeFormatter.ofPattern("MM/dd/yyyy"));
        
        // Check if an assignment already exists for this content URL. This is a single
        // indexed lookup on content_url; it used to be a findAll() scan filtering on a
        // "[CONTENT_URL: <url>]" prefix written into the description, which read the whole
        // assignment table on every lesson page load. AssignmentContentUrlMigration adds
        // the column and backfills it from that legacy marker.
        Assignment existing = assignmentRepo.findFirstByContentUrlOrderByIdAsc(canonicalUrl);

        if (existing != null) {
            // Return existing assignment (already has auto-generated ID) — avoids duplicate
            // assignments for the same page. Ownership/course metadata still has to be
            // resynchronized here, otherwise frontmatter edits would only ever reach
            // assignments on their very first deploy.
            Assignment assignment = existing;
            boolean assignmentWasResaved = false;
            if (requestedAssignmentType != null
                    && !requestedAssignmentType.equalsIgnoreCase(assignment.getAssignmentType())) {
                assignment.setAssignmentType(requestedAssignmentType);
                assignment = saveAssignmentWithRetry(assignment);
                assignmentWasResaved = true;
            }
            // Keep hack weights in step with the page, so editing a "(Weight: N%)" heading
            // changes how new submissions are graded.
            String hackWeights = pageContent == null || pageContent.isBlank()
                ? assignment.getHackWeights() : AssignmentRubricService.hackWeightsJson(pageContent);
            if (!Objects.equals(hackWeights, assignment.getHackWeights())) {
                assignment.setHackWeights(hackWeights);
                assignment = saveAssignmentWithRetry(assignment);
                assignmentWasResaved = true;
                logger.info("Updated hack weights for assignment ID {}: {}", assignment.getId(), hackWeights);
            }
            if (pageContent != null && !pageContent.isBlank()
                    && !AssignmentRubricService.isAiRubricReady(assignment.getAiRubric(), assignment.getPoints())) {
                aiRegradeService.requestRubric(assignment.getId(), name, description, pageContent);
            }
            boolean metadataChanged = synchronizeCreators
                && assignmentCreatorSyncService.applyCreators(assignment, resolvedCreators);
            metadataChanged = (synchronizeCourses
                && assignmentCourseSyncService.applyCourseGroups(assignment, resolvedCourseGroups))
                || metadataChanged;
            if (synchronizeTeamTeach && teamTeach != Boolean.TRUE.equals(assignment.getTeamTeach())) {
                assignment.setTeamTeach(teamTeach);
                metadataChanged = true;
            }
            if (synchronizeUnit && !Objects.equals(resolvedUnit, assignment.getUnit())) {
                assignment.setUnit(resolvedUnit);
                metadataChanged = true;
            }
            if (metadataChanged) {
                assignment = saveAssignmentWithRetry(assignment);
                assignmentWasResaved = true;
                logger.info("Synchronized metadata for existing assignment ID {} (contentUrl: {})",
                    assignment.getId(), canonicalUrl);
            }
            if (assignmentWasResaved) {
                // saveAssignmentWithRetry runs each attempt in its own REQUIRES_NEW
                // transaction (see its own Javadoc), so the entity it returns is bound to
                // that transaction's now-closed session, not this method's still-open outer
                // one. Re-fetching through the outer session is what makes the lazy
                // creators/courseGroups collections toDto() reads below actually loadable -
                // without it, the response 500s with LazyInitializationException even though
                // the save itself already committed successfully, making a real metadata
                // sync look like it failed to whoever (or whatever CI run) called this.
                assignment = assignmentRepo.findById(assignment.getId()).orElse(assignment);
            }
            logger.info("Assignment already exists for contentUrl: " + canonicalUrl + ", ID: " + assignment.getId());
            return ResponseEntity.ok(toDto(assignment, synchronizeCreators || synchronizeCourses));
        }

        try {
            // Create new assignment with dynamic ID (auto-generated by database)
            // The content URL lives in its own column now, so the description is only ever
            // the human-readable text.
            // Null, not "", when the page declares no description. GeminiFeedbackService
            // builds its rubric as `description == null ? name : description`, so an empty
            // string would slip past that fallback and send the model an empty rubric.
            String trimmedDescription = (description == null) ? "" : description.trim();
            String finalDescription = trimmedDescription.isEmpty() ? null : trimmedDescription;

            Assignment newAssignment = new Assignment(
                name.trim(),
                "auto-created",  // type - identifies this as auto-created from frontmatter
                finalDescription,
                resolvedPoints,
                resolvedDueDate,
                requestedAssignmentType == null ? "file" : requestedAssignmentType
            );

            newAssignment.setContentUrl(canonicalUrl);
            newAssignment.setHackWeights(AssignmentRubricService.hackWeightsJson(pageContent));
            if (synchronizeCreators) {
                assignmentCreatorSyncService.applyCreators(newAssignment, resolvedCreators);
            }
            if (synchronizeCourses) {
                assignmentCourseSyncService.applyCourseGroups(newAssignment, resolvedCourseGroups);
            }
            if (synchronizeTeamTeach) {
                newAssignment.setTeamTeach(teamTeach);
            }
            if (synchronizeUnit) {
                newAssignment.setUnit(resolvedUnit);
            }

            normalizeAssignmentSequenceForSqlite();
            Assignment savedAssignment = saveAssignmentWithRetry(newAssignment);
            aiRegradeService.requestRubric(savedAssignment.getId(), name, description, pageContent);
            logger.info("Auto-created assignment with ID: " + savedAssignment.getId() + " for contentUrl: " + canonicalUrl);
            return new ResponseEntity<>(
                toDto(savedAssignment, synchronizeCreators || synchronizeCourses),
                HttpStatus.CREATED);
        } catch (DataIntegrityViolationException e) {
            // Another request can pass the lookup above before inserting the same URL.
            // The unique index is the final arbiter; return that request's assignment
            // instead of turning an idempotent operation into a 500.
            Assignment concurrent = assignmentRepo.findFirstByContentUrlOrderByIdAsc(canonicalUrl);
            if (concurrent != null) {
                logger.info("Assignment was created concurrently for contentUrl: {}, ID: {}",
                    canonicalUrl, concurrent.getId());
                return ResponseEntity.ok(toDto(concurrent, synchronizeCreators || synchronizeCourses));
            }
            logger.error("Assignment uniqueness violation for contentUrl {} with no existing row", canonicalUrl, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Assignment could not be created because its content URL is already in use"));
        } catch (Exception e) {
            logger.error("Error auto-creating assignment for contentUrl: " + contentUrl, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Failed to create assignment: " + e.getMessage()));
        }
    }

    public ResponseEntity<?> autoCreateAssignment(
            String name,
            String contentUrl,
            String description,
            Double points,
            String dueDate,
            List<String> creatorUids,
            UserDetails userDetails) {
        return autoCreateAssignment(
            name, contentUrl, description, points, dueDate, null, null, creatorUids, null, null, null, userDetails);
    }

    /**
     * Assignments the caller is allowed to manage.
     *
     * Teachers and admins see every assignment; a creator sees only the assignments they
     * own; everyone else gets an empty list. Used by the Pages creator notice and by the
     * creator-facing submission views.
     *
     * @return assignment DTOs including their creator uids
     */
    @GetMapping("/managed")
    @Transactional
    public ResponseEntity<?> getManagedAssignments(@AuthenticationPrincipal UserDetails userDetails) {
        if (userDetails == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", "Authentication required"));
        }
        Person user = personRepo.findByUid(userDetails.getUsername());
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", "Authentication required"));
        }

        List<Assignment> managed;
        if (assignmentAuthorizationService.isTeacherOrAdmin(user)) {
            managed = assignmentRepo.findAllWithCreators();
        } else {
            // Owning an assignment and being assigned to grade it are separate grants (see
            // AssignmentAuthorizationService.canManage) - a grader who owns nothing here
            // would otherwise see an empty dashboard despite being able to actually grade.
            // Deduplicated by id, not entity equality: Assignment's generated equals/hashCode
            // isn't safe to run across two separately-loaded lists of lazy collections.
            Map<Long, Assignment> byId = new LinkedHashMap<>();
            for (Assignment assignment : assignmentRepo.findByCreatorId(user.getId())) {
                byId.put(assignment.getId(), assignment);
            }
            for (Assignment assignment : assignmentRepo.findByAssignedGraders(user)) {
                byId.putIfAbsent(assignment.getId(), assignment);
            }
            managed = new ArrayList<>(byId.values());
        }

        List<AssignmentDto> dtos = managed.stream()
            .map(assignment -> toDto(assignment, true))
            .collect(Collectors.toList());
        return ResponseEntity.ok(dtos);
    }

    /**
     * @param includeCreators only read the creator relationship when the caller is entitled
     *        to see it and the collection is loadable in the current transaction.
     */
    private AssignmentDto toDto(Assignment assignment, boolean includeCreators) {
        return includeCreators
            ? new AssignmentDto(
                assignment,
                assignmentCreatorSyncService.creatorUidsOf(assignment),
                assignmentCourseSyncService.courseCodesOf(assignment))
            : new AssignmentDto(assignment);
    }

    @Getter
    @Setter
    public static class AssignmentResourceUrlDto {
        public String url;
    }

    /**
     * Generates a thorough, page-grounded AI rubric for a brand-new assignment when the
     * caller supplied the assignment page's content and didn't already set an explicit
     * rubric. Best-effort: any failure (no API key, bad response) leaves the assignment's
     * constructor-assigned {@link Assignment#DEFAULT_AI_RUBRIC} in place.
     */
    private void applyGeneratedRubric(Assignment assignment, String name, String description, String pageContent,
            Person requester) {
        try {
            logger.info("Generating AI rubric for assignment '{}' (pageContentChars={}, descriptionPresent={})",
                name,
                pageContent == null ? 0 : pageContent.length(),
                description != null && !description.isBlank());
            String generated = rubricService.generateRubric(name, description, pageContent, assignment.getPoints(), requester);
            if (generated != null && !generated.isBlank()) {
                assignment.setAiRubric(generated);
                logger.info("Generated AI rubric for assignment '{}' ({} characters)", name, generated.length());
            } else {
                logger.warn("AI rubric generation returned no rubric for assignment '{}'", name);
            }
        } catch (Exception e) {
            logger.warn("Rubric generation failed failureType={}", e.getClass().getSimpleName());
        }
    }

    /**
     * Saves an assignment in its own independent transaction, retrying a few times on a
     * transient SQLite write-lock conflict.
     *
     * SQLite's WAL mode serializes writers: a concurrent auto-create request (or one of the
     * app's own @Scheduled jobs, e.g. MiningService) can transiently fail an insert with
     * SQLITE_BUSY_SNAPSHOT ("database is locked"). Two problems compound here: Hibernate
     * normally defers the actual INSERT until this class's @Transactional method returns and
     * the interceptor commits, so by the time a lock conflict surfaces, the caller's own
     * try/catch can no longer catch anything - it reaches the servlet as an unhandled
     * exception (an HTML error page instead of the JSON this endpoint always returns).
     * And once a flush fails inside a Spring-managed transaction, Spring marks that whole
     * transaction rollback-only, so simply retrying the same save again in the same
     * transaction only trades SQLITE_BUSY for UnexpectedRollbackException. Running each
     * attempt in its own REQUIRES_NEW transaction - independent of whatever transaction the
     * caller is in - is what actually lets a retry succeed.
     */
    private Assignment saveAssignmentWithRetry(Assignment assignment) {
        // Plain unit tests build this controller with `new` and mock only the repositories
        // they care about (see AssignmentsApiControllerCreatorTest) - there is no real
        // transaction manager in that context, and a mocked repo never actually contends for
        // a database lock, so a single plain save is exactly equivalent for them.
        if (transactionManager == null) {
            return assignmentRepo.save(assignment);
        }

        org.springframework.transaction.support.TransactionTemplate retryTemplate =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        retryTemplate.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        final int maxAttempts = 3;
        DataAccessException lastFailure = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return retryTemplate.execute(status -> assignmentRepo.save(assignment));
            } catch (DataIntegrityViolationException e) {
                throw e;
            } catch (DataAccessException e) {
                lastFailure = e;
                logger.warn("Transient error saving assignment (attempt {}/{}): {}", attempt, maxAttempts, e.getMessage());
                try {
                    Thread.sleep(50L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw lastFailure;
    }

    /**
     * Repairs SQLite sequence drift/corruption for assignment IDs before inserts.
     * Some deployed databases keep assignment_seq behind the current max(id), which causes
     * duplicate primary key inserts when Hibernate asks SQLite for the next value.
     */
    private void normalizeAssignmentSequenceForSqlite() {
        try {
            Long maxId = jdbcTemplate.queryForObject("SELECT COALESCE(MAX(\"id\"), 0) FROM \"assignment\"", Long.class);
            Integer seqRows = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM \"assignment_seq\"", Integer.class);
            Long nextVal = jdbcTemplate.queryForObject("SELECT MIN(\"next_val\") FROM \"assignment_seq\"", Long.class);

            long max = maxId == null ? 0L : maxId;
            long targetNext = Math.max(max + 1L, nextVal == null ? 1L : nextVal);

            if (seqRows == null || seqRows != 1 || nextVal == null || nextVal <= max) {
                jdbcTemplate.update("DELETE FROM \"assignment_seq\"");
                jdbcTemplate.update("INSERT INTO \"assignment_seq\"(\"next_val\") VALUES (?)", targetNext);
                logger.info("Normalized assignment_seq to next_val={} (max assignment id={})", targetNext, max);
            }
        } catch (DataAccessException ignored) {
            // Non-SQLite environments or DBs without assignment_seq can skip this silently.
        }
    }

    /**
     * Attach or update a URL resource on an existing assignment by ID.
     */
    @PostMapping("/{id}/resource/url")
    public ResponseEntity<?> attachUrlResource(
            @PathVariable Long id,
            @RequestBody AssignmentResourceUrlDto request,
            @AuthenticationPrincipal UserDetails userDetails
    ) {
        Person user = requireTeacherOrAdmin(userDetails);

        if (request == null || request.url == null || request.url.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "url is required"));
        }

        Assignment assignment = assignmentRepo.findById(id).orElse(null);
        if (assignment == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Assignment not found"));
        }

        assignment.setUrlResource(request.url.trim(), user.getUid());
        Assignment saved = assignmentRepo.save(assignment);
        return ResponseEntity.ok(new AssignmentDto(saved));
    }

    /**
     * Attach or update a file resource on an existing assignment by ID.
     */
    @PostMapping(value = "/{id}/resource/file", consumes = "multipart/form-data")
    public ResponseEntity<?> attachFileResource(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal UserDetails userDetails
    ) {
        Person user = requireTeacherOrAdmin(userDetails);

        Assignment assignment = assignmentRepo.findById(id).orElse(null);
        if (assignment == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Assignment not found"));
        }

        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "file is required"));
        }

        try {
            String incomingName = file.getOriginalFilename() == null ? "resource.bin" : file.getOriginalFilename();
            String originalFilename = Paths.get(incomingName).getFileName().toString();
            String s3Key = "assignment-resources/"
                    + id
                    + "/"
                    + Instant.now().toEpochMilli()
                    + "_"
                    + UUID.randomUUID()
                    + "_"
                    + originalFilename;
            String base64Data = Base64.getEncoder().encodeToString(file.getBytes());

            String storedFilename = fileHandler.uploadFile(base64Data, s3Key, user.getUid());
            if (storedFilename == null) {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(Map.of("error", "Failed to upload file resource"));
            }

            assignment.setFileResource(originalFilename, user.getUid() + "/" + s3Key);
            Assignment saved = assignmentRepo.save(assignment);
            return ResponseEntity.ok(new AssignmentDto(saved));
        } catch (Exception e) {
            logger.error("Error uploading assignment resource file", e);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("error", "Invalid file upload: " + e.getMessage()));
        }
    }

    /**
     * A GET endpoint to retrieve assignments by type.
     * @param type The type of assignment (e.g., "sprints", "all_assignments")
     * @return A list of assignments of the specified type.
     */
    @GetMapping("/type/{type}")
    public ResponseEntity<?> getAssignmentsByType(@PathVariable String type) {
        List<Assignment> assignments = assignmentRepo.findByAssignmentType(type);
        List<AssignmentDto> dtos = assignments.stream()
            .map(AssignmentDto::new)
            .collect(Collectors.toList());
        return ResponseEntity.ok(dtos);
    }

    /**
     * Read back file resource payload for an assignment by ID.
     */
    @GetMapping("/{id}/resource/file-content")
    public ResponseEntity<?> getFileResourceContent(
            @PathVariable Long id,
            @AuthenticationPrincipal UserDetails userDetails
    ) {
        requireTeacherOrAdmin(userDetails);

        Assignment assignment = assignmentRepo.findById(id).orElse(null);
        if (assignment == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Assignment not found"));
        }

        if (!"file".equalsIgnoreCase(defaultString(assignment.getResourceType(), ""))) {
            return ResponseEntity.badRequest().body(Map.of("error", "Assignment does not have a file resource"));
        }

        String storagePath = assignment.getResourceStoragePath();
        if (storagePath == null || storagePath.isBlank()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No file storage path set"));
        }

        int slash = storagePath.indexOf('/');
        if (slash <= 0 || slash >= storagePath.length() - 1) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Invalid file storage path format"));
        }

        String uid = storagePath.substring(0, slash);
        String key = storagePath.substring(slash + 1);
        String base64Data = fileHandler.decodeFile(uid, key);
        if (base64Data == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "File content not found"));
        }

        return ResponseEntity.ok(Map.of(
                "assignmentId", assignment.getId(),
                "filename", defaultString(assignment.getResourceFilename(), "resource.bin"),
                "storagePath", storagePath,
                "base64Data", base64Data
        ));
    }

    /**
     * Provide a frontmatter YAML snippet for frontend content linked by assignment ID.
     */
    @GetMapping("/{id}/frontmatter")
    public ResponseEntity<?> assignmentFrontmatterSnippet(@PathVariable Long id) {
        Assignment assignment = assignmentRepo.findById(id).orElse(null);
        if (assignment == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Assignment not found"));
        }

        StringBuilder snippet = new StringBuilder();
        snippet.append("assignment_id: ").append(assignment.getId()).append("\n");
        snippet.append("assignment_name: \"").append(escapeYaml(assignment.getName())).append("\"\n");
        snippet.append("assignment_type: \"").append(escapeYaml(assignment.getType())).append("\"\n");
        snippet.append("assignment_submission_type: \"").append(escapeYaml(assignment.getAssignmentType())).append("\"\n");
        snippet.append("assignment_due_date: \"").append(escapeYaml(assignment.getDueDate())).append("\"\n");
        snippet.append("assignment_resource_type: \"").append(escapeYaml(defaultString(assignment.getResourceType(), "none"))).append("\"\n");
        snippet.append("assignment_resource_url: \"").append(escapeYaml(defaultString(assignment.getResourceUrl(), ""))).append("\"\n");
        snippet.append("assignment_resource_file: \"").append(escapeYaml(defaultString(assignment.getResourceStoragePath(), ""))).append("\"\n");

        return ResponseEntity.ok(Map.of(
                "assignmentId", assignment.getId(),
                "frontmatter", snippet.toString(),
                "resourceType", defaultString(assignment.getResourceType(), "none")
        ));
    }

    /**
     * A GET endpoint to retrieve all submissions for a student.
     * @param studentId The ID of the student.
     * @return A list of all submissions for the student.
     * If the student is not found, returns a 404 error.
     * If the student has no submissions, returns an empty list.
     * If the student has submissions, returns a list of AssignmentSubmissionReturnDto objects.
     * Access is restricted to the student requesting their own submissions, or a teacher/admin.
     */
    @Transactional
    @GetMapping("/submissions/student/{studentId}")
    public ResponseEntity<?> getStudentSubmissions(@PathVariable Long studentId, @AuthenticationPrincipal UserDetails userDetails) {
	// check if requested studentId exists
	Person p = personRepo.findById(studentId)
		.orElseThrow(() -> new ResponseStatusException(
			HttpStatus.NOT_FOUND, "Student not found"
		));

	// fetch credentials of the requester
	String requesterUid = userDetails.getUsername();
	Person requester = Optional.ofNullable(personRepo.findByUid(requesterUid))
		.orElseThrow(() -> new ResponseStatusException(
			HttpStatus.NOT_FOUND, "User not found with uid: " + requesterUid
		));
	// if the uid from the AuthenticationPrincipal does not match the requested studentId,
	// reject the request; EXCEPTION: admins/teachers are allowed
	if (!p.getUid().equals(requesterUid) && !(requester.hasRole("ROLE_TEACHER") || requester.hasRole("ROLE_ADMIN"))) {
		throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User does not have access to this resource");
	}

        List<AssignmentSubmissionReturnDto> dtos = Stream.concat(
            submissionRepo.findBySubmitterId(studentId).stream(),
            groupRepo.findGroupsByPersonId(studentId).stream()
                .flatMap(group -> submissionRepo.findBySubmitterId(group.getId()).stream())
        )
        .map(AssignmentSubmissionReturnDto::new)
        .toList();

        return ResponseEntity.ok(dtos);
    }

    /**
     * A GET endpoint to retrieve an assignment by its ID.
     * @param id The ID of the assignment.
     * @return The name of the assignment if found, or an error message if not found.
     */
    @GetMapping("/{id}")
    public ResponseEntity<?> getById(@PathVariable Long id) {
        Optional<Assignment> assignment = assignmentRepo.findById(id);

        if (assignment.isPresent()) {
            return ResponseEntity.ok(assignment.get().getName());
        } else {
            Map<String, String> error = new HashMap<>();
            error.put("error", "Assignment not found with ID: " + id);
            return new ResponseEntity<>(error, HttpStatus.NOT_FOUND);
        }
    }


    /**
     * A POST endpoint to delete an assignment.
     * @param id The ID of the assignment to delete.
     * @return A JSON object indicating that the assignment was deleted.
     */
    @PostMapping("/delete/{id}")
    public ResponseEntity<?> deleteAssignment(@PathVariable Long id, @AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        Assignment assignment = assignmentRepo.findById(id).orElse(null);
        if (assignment != null) {
            assignmentRepo.delete(assignment);
            Map<String, String> response = new HashMap<>();
            response.put("message", "Assignment deleted successfully");
            return new ResponseEntity<>(response, HttpStatus.OK);
        }
        Map<String, String> error = new HashMap<>();
        error.put("error", "Assignment not found");
        return new ResponseEntity<>(error, HttpStatus.NOT_FOUND);
    }

    /** An assignment plus the submission counts and rubric state the tracker filters on. */
    @Getter
    @Setter
    public static class TrackerAssignmentDto extends AssignmentDto {
        public boolean rubricReady;
        public long submissionCount;
        public long ungradedCount;
        public long pendingAiCount;
        public Double averageGrade;
        // When a teacher closed it and its grades became final; null while open.
        public LocalDateTime closedAt;

        public TrackerAssignmentDto(Assignment assignment, List<String> courseCodes) {
            super(assignment, null, courseCodes);
            this.rubricReady = AssignmentRubricService.isAiRubricReady(assignment.getAiRubric(), assignment.getPoints());
            this.closedAt = assignment.getClosedAt();
        }
    }

    /**
     * Every assignment for the admin tracker, with submission stats from one grouped query
     * instead of loading each assignment's submissions.
     */
    @GetMapping("/tracker")
    @Transactional
    public ResponseEntity<?> trackerAssignments(@AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        Map<Long, Map<String, Object>> stats = new HashMap<>();
        jdbcTemplate.queryForList(
                "SELECT assignment_id, COUNT(*) AS total, "
                        + "SUM(CASE WHEN grade IS NULL THEN 1 ELSE 0 END) AS ungraded, "
                        + "SUM(CASE WHEN needs_ai_regrade = 1 THEN 1 ELSE 0 END) AS pending_ai, "
                        + "AVG(grade) AS average_grade "
                        + "FROM assignment_submission GROUP BY assignment_id")
            .forEach(row -> {
                Object id = row.get("assignment_id");
                if (id != null) {
                    stats.put(((Number) id).longValue(), row);
                }
            });
        List<TrackerAssignmentDto> dtos = new ArrayList<>();
        for (Assignment assignment : assignmentRepo.findAll()) {
            TrackerAssignmentDto dto = new TrackerAssignmentDto(
                    assignment, assignmentCourseSyncService.courseCodesOf(assignment));
            Map<String, Object> row = stats.get(assignment.getId());
            if (row != null) {
                dto.submissionCount = toLong(row.get("total"));
                dto.ungradedCount = toLong(row.get("ungraded"));
                dto.pendingAiCount = toLong(row.get("pending_ai"));
                dto.averageGrade = row.get("average_grade") == null ? null : ((Number) row.get("average_grade")).doubleValue();
            }
            dtos.add(dto);
        }
        return ResponseEntity.ok(dtos);
    }

    private static long toLong(Object value) {
        return value == null ? 0 : ((Number) value).longValue();
    }

    /** Regenerates the assignment's AI rubric now, then re-grades anything queued. */
    @PostMapping("/{id}/ai-rubric/regenerate")
    public ResponseEntity<?> regenerateAiRubric(@PathVariable Long id, @AuthenticationPrincipal UserDetails userDetails) {
        Person requester = requireTeacherOrAdmin(userDetails);
        Assignment assignment = assignmentRepo.findById(id).orElse(null);
        if (assignment == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Assignment not found"));
        }
        String generated = rubricService.generateRubric(
                assignment.getName(), assignment.getDescription(), null, assignment.getPoints(), requester);
        if (generated == null || generated.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", "The AI could not generate a rubric right now. Try again in a minute."));
        }
        // Update only the rubric column so concurrent edits to the assignment aren't overwritten.
        jdbcTemplate.update("UPDATE assignment SET ai_rubric = ? WHERE id = ?", generated, id);
        aiRegradeService.requestRubric(id, assignment.getName(), assignment.getDescription(), null);
        return ResponseEntity.ok(Map.of("aiRubric", generated,
                "rubricReady", AssignmentRubricService.isAiRubricReady(generated, assignment.getPoints())));
    }

    /**
     * Creates a throwaway "[TEST]" assignment with valid values (text submissions, 1 point, due in
     * a week, no course) for checking the submit and grading flow without touching a real assignment.
     */
    @PostMapping("/test")
    @Transactional
    public ResponseEntity<?> createTestAssignment(@AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String dueDate = java.time.LocalDate.now().plusWeeks(1).format(java.time.format.DateTimeFormatter.ofPattern("MM/dd/yyyy"));
        Assignment assignment = new Assignment("[TEST] " + stamp, "test",
                "Test assignment created from the tracker. Write a short paragraph about what you learned today.",
                1.0, dueDate, "text");
        assignment.setContentUrl("/test-assignments/" + stamp);
        normalizeAssignmentSequenceForSqlite();
        Assignment saved = saveAssignmentWithRetry(assignment);
        aiRegradeService.requestRubric(saved.getId(), saved.getName(), saved.getDescription(), null);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new AssignmentDto(saved, null, assignmentCourseSyncService.courseCodesOf(saved)));
    }

    /** Health checks for one assignment; see {@link AssignmentRubricService#runChecks}. */
    @GetMapping("/{id}/checks")
    @Transactional
    public ResponseEntity<?> checkAssignment(@PathVariable Long id, @AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        Assignment assignment = assignmentRepo.findById(id).orElse(null);
        if (assignment == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Assignment not found"));
        }
        return ResponseEntity.ok(AssignmentRubricService.runChecks(assignment, submissionRepo.findByAssignmentId(id)));
    }

    /**
     * A GET endpoint used for debugging which returns information about every assignment.
     * @return Information about all the assignments.
     */
    @GetMapping("/debug")
    public ResponseEntity<?> debugAssignments() {
        List<Assignment> assignments = assignmentRepo.findAll();
        List<AssignmentDto> simple = new ArrayList<>();
        for (Assignment a : assignments) {
            simple.add(new AssignmentDto(a));
        }
        return new ResponseEntity<>(simple, HttpStatus.OK);
    }

    /**
     * A GET endpoint to retrieve all submissions for the assignment.
     * @param assignmentId The ID of the assignment.
     * @return All submissions for the assignment.
     */
    @Transactional
    @GetMapping("/{assignmentId}/submissions")
    public ResponseEntity<?> getSubmissions(@PathVariable Long assignmentId, @AuthenticationPrincipal UserDetails userDetails) {
        String uid = userDetails.getUsername();
        Person user = personRepo.findByUid(uid);

        if (user == null) {
            logger.error("User not found with email: {}", uid);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found with uid: " + uid);
        }

        Stream<AssignmentSubmission> submissions = submissionRepo.findByAssignmentId(assignmentId).stream();

        if (!(user.hasRole("ROLE_TEACHER") || user.hasRole("ROLE_ADMIN"))) {
            // if they aren't a teacher or admin, only let them see submissions they are assigned to grade
            submissions = submissions
                .filter(submission -> submission.getAssignedGraders().contains(user));
        }

        List<AssignmentSubmissionReturnDto> returnValue = submissions
            .map(AssignmentSubmissionReturnDto::new)
            .toList();

        return new ResponseEntity<>(returnValue, HttpStatus.OK);
    }

    /**
     * A GET endpoint to retrieve the queue for an assignment.
     * @param id The ID of the assignment.
     * @return Queue for assignment, formatted in JSON
     */
    @GetMapping("/getQueue/{id}")
    public ResponseEntity<AssignmentQueue> getQueue(@PathVariable long id) {
        Optional<Assignment> optional = assignmentRepo.findById(id);
        if (optional.isPresent()) {
            Assignment assignment = optional.get();
            
            return new ResponseEntity<>(assignment.getAssignmentQueue(), HttpStatus.OK);
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }

    /**
     * A GET endpoint to retrieve the presentation length for an assignment.
     * @param id The ID of the assignment.
     * @return Presentation length for assignment, formatted in JSON
     */
    @GetMapping("/getPresentationLength/{id}")
    public ResponseEntity<Long> getPresentationLength(@PathVariable long id) {
        Optional<Assignment> optional = assignmentRepo.findById(id);
        if (optional.isPresent()) {
            Assignment assignment = optional.get();
            
            return new ResponseEntity<>(assignment.getPresentationLength(), HttpStatus.OK);
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }

    /**
     * A PUT endpoint to initialize an empty queue for an assignment.
     * @param id The ID of the assignment.
     * @return Queue for assignment, formatted in JSON
     */
    @PutMapping("/initQueue/{id}")
    public ResponseEntity<Assignment> initQueue(@PathVariable long id, @RequestBody List<List<String>> people) {
        Optional<Assignment> optional = assignmentRepo.findById(id);
        if (optional.isPresent()) {
            Assignment assignment = optional.get();
            assignment.initQueue(people.get(0), Long.parseLong(people.get(1).get(0)));
            assignmentRepo.save(assignment);
            return new ResponseEntity<>(assignment, HttpStatus.OK);
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }

    /**
     * A PUT endpoint to add a user to the waiting list
     * @param id The ID of the assignment.
     * @param person Name of person to be added to waiting list in one element array.
     * @return Updated queue for assignment, formatted in JSON
     */
    @PutMapping("/addToWaiting/{id}")
    public ResponseEntity<Assignment> addQueue(@PathVariable long id, @RequestBody List<String> person) {
        Optional<Assignment> optional = assignmentRepo.findById(id);
        if (optional.isPresent()) {
            Assignment assignment = optional.get();
            assignment.addQueue(person.get(0));
            assignmentRepo.save(assignment);
            return new ResponseEntity<>(assignment, HttpStatus.OK);
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }

    /**
     * A PUT endpoint to return a user to the working list
     * @param id The ID of the assignment.
     * @param person Name of person to be returned to the working list in one element array.
     * @return Updated queue for assignment, formatted in JSON
     */
    @PutMapping("/removeToWorking/{id}")
    public ResponseEntity<Assignment> removeQueue(@PathVariable long id, @RequestBody List<String> person) {
        Optional<Assignment> optional = assignmentRepo.findById(id);
        if (optional.isPresent()) {
            Assignment assignment = optional.get();
            assignment.removeQueue(person.get(0));
            assignmentRepo.save(assignment);
            return new ResponseEntity<>(assignment, HttpStatus.OK);
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }

    /**
     * A PUT endpoint to move a user to the completed list
     * @param id The ID of the assignment.
     * @param person Name of person to be moved to the completed list in one element array.
     * @return Updated queue for assignment, formatted in JSON
     */
    @PutMapping("/doneToCompleted/{id}")
    public ResponseEntity<Assignment> doneQueue(@PathVariable long id, @RequestBody List<String> person) {
        Optional<Assignment> optional = assignmentRepo.findById(id);
        if (optional.isPresent()) {
            Assignment assignment = optional.get();
            assignment.doneQueue(person.get(0));
            assignmentRepo.save(assignment);
            return new ResponseEntity<>(assignment, HttpStatus.OK);
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }

    /**
     * A PUT endpoint to reset a queue to its empty form.
     * @param id The ID of the assignment.
     * @return Updated queue for assignment, formatted in JSON
     */
    @PutMapping("/resetQueue/{id}")
    public ResponseEntity<Assignment> resetQueue(@PathVariable long id) {
        Optional<Assignment> optional = assignmentRepo.findById(id);
        if (optional.isPresent()) {
            Assignment assignment = optional.get();
            assignment.resetQueue();
            assignmentRepo.save(assignment);
            return new ResponseEntity<>(assignment, HttpStatus.OK);
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }

    /**
     * A POST endpoint to assign graders to an assignment
     * @param id The ID of the assignment.
     * @param personIds A list of person IDs to be assigned as graders.
     * @return A response indicating success or failure.
     */
    @PostMapping("/assignGraders/{id}")
    public ResponseEntity<?> assignGradersToAssignment(@PathVariable Long id, @RequestBody List<Long> personIds,
            @AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        Optional<Assignment> assignmentOptional = assignmentRepo.findById(id);
        if (!assignmentOptional.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Assignment not found");
        }

        Assignment assignment = assignmentOptional.get();
        List<Person> persons = personRepo.findAllById(personIds);

        assignment.setAssignedGraders(persons);

        assignmentRepo.save(assignment);

        return ResponseEntity.ok("Persons assigned successfully");
    }
    
    /**
     * A POST endpoint to sign up for a team teach assignment.
     * @param userDetails The authenticated user details.
     * @param id The ID of the assignment.
     * @return A response indicating success or failure.
     */
    @PostMapping("/teamteach/signup/{id}")
    @Transactional
    public ResponseEntity<?> signupForTeamteach(@AuthenticationPrincipal UserDetails userDetails, @PathVariable Long id) {
        if (userDetails == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("You must be a logged in user to do this");
        }
        String uid = userDetails.getUsername();
        Person user = personRepo.findByUid(uid);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("You must be a logged in user to do this");
        }
        
        Optional<Assignment> assignmentOptional = assignmentRepo.findById(id);
        if (!assignmentOptional.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Assignment not found");
        }

        Assignment assignment = assignmentOptional.get();
        if (!assignment.getType().equals("teamteach")) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("This assignment is not a team teach assignment");
        }

        // Check if user is already assigned to the assignment
        if (assignment.getAssignedGraders().stream().anyMatch(assignedGrader -> assignedGrader.getId().equals(user.getId()))) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("You are already signed up for this team teach");
        }

        List<Person> assignedGraders = assignment.getAssignedGraders();
        if (assignedGraders == null) {
            assignedGraders = new ArrayList<>();
        }
        assignedGraders.add(user);
        assignment.setAssignedGraders(assignedGraders);
        assignmentRepo.save(assignment);

        return ResponseEntity.ok("You have successfully signed up for the team teach assignment");        
    }

    /**
     * A GET endpoint to retrieve the assigned graders for an assignment.
     * @param id The ID of the assignment.
     * @return A list of assigned graders for the assignment.
     */
    @GetMapping("/assignedGraders/{id}")
    @Transactional
    public ResponseEntity<?> getAssignedGraders(@PathVariable Long id) {
        Optional<Assignment> assignmentOptional = assignmentRepo.findById(id);
        if (!assignmentOptional.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Assignment not found");
        }

        Assignment assignment = assignmentOptional.get();
        List<Person> assignedGraders = assignment.getAssignedGraders();
        
        // Return just the IDs of assigned persons
        List<PersonSubmissionDto> assignedGraderIds = assignedGraders.stream()
            .map(PersonSubmissionDto::new)
            .collect(Collectors.toList());
        
        return ResponseEntity.ok(assignedGraderIds);
    }
    
    /**
     * A GET endpoint to retrieve all assignments that the logged-in user is assigned to grade.
     * @param userDetails The authenticated user details.
     * @return A list of AssignmentDto objects representing the assignments assigned to the user.
     * If the user is not logged in, returns a 404 error.
     */
    @Transactional
    @GetMapping("/assigned")
    public ResponseEntity<?> getAssignedAssignments(@AuthenticationPrincipal UserDetails userDetails) {
        if (userDetails == null) {
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }

        String uid = userDetails.getUsername();
        Person user = personRepo.findByUid(uid);
        if (user == null) {
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN, "You must be a logged in user to do this"
            );
        }

        List<Assignment> assignments = assignmentRepo.findByAssignedGraders(user);
        List<AssignmentSubmission> submissions = submissionRepo.findByAssignedGraders(user);

        List<AssignmentDto> formattedAssignments = new ArrayList<>();
        for (Assignment a : assignments) {
            formattedAssignments.add(new AssignmentDto(a));
        }
        for (AssignmentSubmission s: submissions) {
            formattedAssignments.add(new AssignmentDto(s.getAssignment()));
        }

        return ResponseEntity.ok(formattedAssignments);
    }

    /**
     * A GET endpoint to bulk extract all assignments for backups.
     * @return A list of AssignmentDto objects representing all assignments.
     */
    @GetMapping("/bulk/extract")
    public ResponseEntity<List<AssignmentDto>> bulkExtractAssignments(@AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        // Fetch all Assignment entities from the database
        List<Assignment> assignment = assignmentRepo.findAll();

        // Map Assignment entities to Assignment objects
        List<AssignmentDto> assignmentDtos = new ArrayList<>();
        for (Assignment assignment2 : assignment) {
            AssignmentDto assignmentDto = new AssignmentDto(assignment2);
            
            assignmentDtos.add(assignmentDto);
        }
        // Return the list of Assignment objects
        return new ResponseEntity<>(assignmentDtos, HttpStatus.OK);
    }

    /**
     * Bulk create Assignment entities from a list of AssignmentDto objects.
     * 
     * @param assignmentDtos A list of AssignmentDto objects to be created.
     * @return A ResponseEntity containing the result of the bulk creation.
     */
    @PostMapping("/bulk/create")
    public ResponseEntity<Object> bulkCreateAssignments(@RequestBody List<AssignmentDto> assignmentDtos) {
        List<String> createdAssignments = new ArrayList<>();
        List<String> duplicateAssignments = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        
        for (AssignmentDto assignmentDto : assignmentDtos) {
            try {
                // Check if assignment with the same name already exists
                Assignment existingAssignment = assignmentRepo.findByName(assignmentDto.name);
                if (existingAssignment != null) {
                    duplicateAssignments.add(assignmentDto.name);
                    continue;
                }
                
                // Create a new Assignment entity from the DTO
                Assignment newAssignment = new Assignment(
                    assignmentDto.name, 
                    assignmentDto.type, 
                    assignmentDto.description, 
                    assignmentDto.points, 
                    assignmentDto.dueDate,
                    assignmentDto.assignmentType
                );
                
                // Save the new assignment
                Assignment savedAssignment = assignmentRepo.save(newAssignment);
                createdAssignments.add(savedAssignment.getName());
                
            } catch (Exception e) {
                // Handle exceptions
                errors.add("Exception occurred for assignment: " + assignmentDto.name + " - " + e.getMessage());
            }
        }
        
        // Prepare the response
        Map<String, Object> response = new HashMap<>();
        response.put("created", createdAssignments);
        response.put("duplicates", duplicateAssignments);
        response.put("errors", errors);
        
        return new ResponseEntity<>(response, HttpStatus.OK);
    }
    
    /**
     * A POST endpoint to randomize peer graders for an assignment.
     * This method shuffles the submissions and assigns each submission a random grader from the pool of submissions.
     * @param id The ID of the assignment for which to randomize peer graders.
     * @return A response indicating success or failure.
     * If the assignment is not found, returns a 404 error.
     */
    @PostMapping("/randomizeGraders/{id}")
    @Transactional
    public ResponseEntity<?> randomizePeerGraders(@PathVariable Long id, @AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        Optional<Assignment> assignmentOptional = assignmentRepo.findById(id);
        if (!assignmentOptional.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Assignment not found");
        }

        List<AssignmentSubmission> submissions = submissionRepo.findByAssignmentId(id);
    
        if (submissions.isEmpty()) {
            return ResponseEntity.badRequest().body("No submissions found for this assignment");
        }
        
        if (submissions.size() == 1) {
            return ResponseEntity.badRequest().body("Only one submission found for this assignment, can't really do peer grading");
        }

        Collections.shuffle(submissions);

        for (int i = 0; i < submissions.size(); i++) {
            AssignmentSubmission currentSubmission = submissions.get(i);
            
            // grader whos not the asme persoon
            List<AssignmentSubmission> possibleGraders = submissions.stream()
                .filter(submission -> Collections.disjoint(
                    submission.getSubmitter().getMembers(), 
                    currentSubmission.getSubmitter().getMembers()
                )) // ensure no overlap between the members of the two groups
                .collect(Collectors.toList());
    
            if (possibleGraders.isEmpty()) {
                System.out.println("FATAL: No possible graders found for submission by: " + 
                    currentSubmission.getSubmitter().getMembers().stream()
                        .map(Person::getName)
                        .collect(Collectors.joining(", ")));

                // TODO: implement a better randomization strategy. In theory, it is possible that all submissions are from various groups which all include one same person, therefore causing this issue.
                continue; 
            }
    
            // Randomly select
            AssignmentSubmission graderSubmission = possibleGraders.get(
                (int)(Math.random() * possibleGraders.size())
            );
    
            // Assign graders to the current submission
            // Create a new list instead of sharing the existing one
            currentSubmission.setAssignedGraders(graderSubmission.getSubmitter().getMembers());
        }

    
        submissionRepo.saveAll(submissions);
        // test debug
        // for (AssignmentSubmission sub : uniqueSubmissions) {
        //     System.out.println("Submission by: " + sub.getStudents().get(0).getName() + 
        //                     " is graded by: " + 
        //                     sub.getAssignedGraders().stream()
        //                         .map(Person::getName)
        //                         .collect(Collectors.joining(", ")));
        // }
    
        return ResponseEntity.ok("Graders randomized successfully!");
    }


    /**
     * A GET endpoint to extract an assignment by its ID.
     * This endpoint retrieves the assignment details and returns them as an AssignmentDto object.
     * If the assignment is not found, it returns a 404 error.
     * @param id The ID of the assignment to extract.
     * @return A ResponseEntity containing the AssignmentDto object if found, or a 404 error if not found.
     */
    @GetMapping("/extract/{id}")
    public ResponseEntity<AssignmentDto> extractAssignment(@PathVariable Long id, @AuthenticationPrincipal UserDetails userDetails) {
        requireTeacherOrAdmin(userDetails);
        Optional<Assignment> curAssignment = assignmentRepo.findById(id);
        if (curAssignment.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        AssignmentDto assignmentDto = new AssignmentDto(curAssignment.get());
        return new ResponseEntity<>(assignmentDto, HttpStatus.OK);
    }

    private Person requireTeacherOrAdmin(UserDetails userDetails) {
        if (userDetails == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Authentication required");
        }
        Person user = personRepo.findByUid(userDetails.getUsername());
        if (user == null || !(user.hasRole("ROLE_TEACHER") || user.hasRole("ROLE_ADMIN"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Teacher or admin role required");
        }
        return user;
    }

    private String defaultString(String value, String fallback) {
        return value == null ? fallback : value;
    }

    private String escapeYaml(String value) {
        return value == null ? "" : value.replace("\"", "\\\"");
    }

    private String extractResourceUploader(Assignment assignment) {
        String path = assignment.getResourceStoragePath();
        if (path == null || path.isBlank()) {
            return "unknown";
        }
        int slash = path.indexOf('/');
        if (slash <= 0) {
            return "unknown";
        }
        return path.substring(0, slash);
    }
}
