package com.open.spring.mvc.lessonrequirements;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.lessonrequirements.LessonRequirementService.RequirementInput;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

class LessonRequirementApiRestControllerTest {

    private final LessonRequirementService service = mock(LessonRequirementService.class);
    private final PersonJpaRepository personRepo = mock(PersonJpaRepository.class);
    private final LessonRequirementApiRestController controller =
            new LessonRequirementApiRestController(service, personRepo);

    private static final RequirementInput INPUT = new RequirementInput("java:1", 1, null, List.of(1L));

    @BeforeEach
    void setUp() {
        when(personRepo.findByUid("sam")).thenReturn(person(1L, "sam", "ROLE_STUDENT"));
        when(personRepo.findByUid("mort")).thenReturn(person(2L, "mort", "ROLE_TEACHER"));
        when(personRepo.findByUid("toby")).thenReturn(person(3L, "toby", "ROLE_ADMIN"));
    }

    private static Person person(Long id, String uid, String role) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(uid);
        person.setRoles(new ArrayList<>(List.of("ROLE_USER", role)));
        return person;
    }

    private static UserDetails caller(String uid) {
        return User.withUsername(uid).password("ignored").authorities("ROLE_USER").build();
    }

    @SuppressWarnings("unchecked")
    private static String errorOf(ResponseEntity<?> response) {
        return ((Map<String, String>) response.getBody()).get("error");
    }

    @Test
    void aStudentIsRefusedEveryEndpoint() {
        UserDetails student = caller("sam");

        List<ResponseEntity<?>> responses = List.of(
                controller.list(student),
                controller.create(INPUT, student),
                controller.update("r1", INPUT, student),
                controller.delete("r1", student),
                controller.progress("r1", student),
                controller.units(student));

        responses.forEach(response -> assertEquals(403, response.getStatusCode().value()));
        assertEquals("Teacher or admin role required", errorOf(responses.get(0)));
        verifyNoInteractions(service);
    }

    @Test
    void noLoginIs401() {
        assertEquals(401, controller.list(null).getStatusCode().value());
        verifyNoInteractions(service);
    }

    @Test
    void aTeacherCreatesARequirement() {
        when(service.create(any(), any())).thenReturn(null);

        assertEquals(201, controller.create(INPUT, caller("mort")).getStatusCode().value());
    }

    @Test
    void anAdminReadsProgress() {
        when(service.progress("r1")).thenReturn(List.of());

        assertEquals(200, controller.progress("r1", caller("toby")).getStatusCode().value());
    }

    @Test
    void deletingAnswers204() {
        assertEquals(204, controller.delete("r1", caller("mort")).getStatusCode().value());
    }

    @Test
    void aRefusalFromTheServiceKeepsItsStatusAndMessage() {
        when(service.create(any(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unit java:9 has no lessons"));

        ResponseEntity<?> response = controller.create(INPUT, caller("mort"));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("Unit java:9 has no lessons", errorOf(response));
    }
}
