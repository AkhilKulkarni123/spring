package com.open.spring.mvc.lessonrequirements;

import java.util.Map;
import java.util.function.Function;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.lessonrequirements.LessonRequirementService.RequirementInput;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * REST API for lesson requirements under /api/lesson-requirements, for teachers and admins only:
 * SecurityConfig refuses everyone else, and so does this controller, in case a rule there changes.
 *
 * Refusals come back with their status and {"error": "..."}, which the Grades page shows as it is.
 * The global CORS configuration already allows credentialed calls from pages.opencodingsociety.com.
 */
@RestController
@RequestMapping("/api/lesson-requirements")
public class LessonRequirementApiRestController {

    static final String UNREADABLE_BODY =
            "Send unit as text, requiredCount as a whole number, dueDate as yyyy-MM-dd and studentIds as a list of ids.";

    private final LessonRequirementService requirementService;
    private final PersonJpaRepository personRepo;

    public LessonRequirementApiRestController(LessonRequirementService requirementService,
            PersonJpaRepository personRepo) {
        this.requirementService = requirementService;
        this.personRepo = personRepo;
    }

    /** GET /api/lesson-requirements - every requirement, newest first, with its students. */
    @GetMapping
    public ResponseEntity<?> list(@AuthenticationPrincipal UserDetails userDetails) {
        return asTeacher(userDetails, teacher -> ResponseEntity.ok(requirementService.list()));
    }

    /** POST /api/lesson-requirements - body {unit, requiredCount, dueDate, studentIds}. */
    @PostMapping
    public ResponseEntity<?> create(@RequestBody(required = false) RequirementInput input,
            @AuthenticationPrincipal UserDetails userDetails) {
        return asTeacher(userDetails,
                teacher -> ResponseEntity.status(HttpStatus.CREATED).body(requirementService.create(teacher, input)));
    }

    /** PUT /api/lesson-requirements/{id} - replaces every field, with the same body as POST. */
    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable String id, @RequestBody(required = false) RequirementInput input,
            @AuthenticationPrincipal UserDetails userDetails) {
        return asTeacher(userDetails, teacher -> ResponseEntity.ok(requirementService.update(id, input)));
    }

    /** DELETE /api/lesson-requirements/{id} - 204 when it is gone. */
    @DeleteMapping("/{id}")
    public ResponseEntity<?> delete(@PathVariable String id, @AuthenticationPrincipal UserDetails userDetails) {
        return asTeacher(userDetails, teacher -> {
            requirementService.delete(id);
            return ResponseEntity.noContent().build();
        });
    }

    /** GET /api/lesson-requirements/{id}/progress - each assigned student's standing, by name. */
    @GetMapping("/{id}/progress")
    public ResponseEntity<?> progress(@PathVariable String id, @AuthenticationPrincipal UserDetails userDetails) {
        return asTeacher(userDetails, teacher -> ResponseEntity.ok(requirementService.progress(id)));
    }

    /** GET /api/lesson-requirements/units - the units that have lessons ("java:2"), with counts. */
    @GetMapping("/units")
    public ResponseEntity<?> units(@AuthenticationPrincipal UserDetails userDetails) {
        return asTeacher(userDetails, teacher -> ResponseEntity.ok(requirementService.units()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadableBody(HttpMessageNotReadableException error) {
        return ResponseEntity.badRequest().body(Map.of("error", UNREADABLE_BODY));
    }

    private ResponseEntity<?> asTeacher(UserDetails userDetails, Function<Person, ResponseEntity<?>> action) {
        Person person = userDetails == null ? null : personRepo.findByUid(userDetails.getUsername());
        if (person == null) {
            return error(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (!(person.hasRole("ROLE_TEACHER") || person.hasRole("ROLE_ADMIN"))) {
            return error(HttpStatus.FORBIDDEN, "Teacher or admin role required");
        }
        try {
            return action.apply(person);
        } catch (ResponseStatusException e) {
            return error(HttpStatus.valueOf(e.getStatusCode().value()),
                    e.getReason() == null ? e.getStatusCode().toString() : e.getReason());
        }
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
