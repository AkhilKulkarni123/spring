package com.open.spring.mvc.person;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.open.spring.security.ActiveSessions;
import com.open.spring.security.CookieFactory;
import com.open.spring.security.JwtAuthenticationEntryPoint;
import com.open.spring.security.JwtRequestFilter;
import com.open.spring.security.JwtTokenUtil;
import com.open.spring.security.MvcSecurityConfig;
import com.open.spring.security.RateLimitFilter;
import com.open.spring.security.SecurityConfig;

/** The remove route behind the real security filter chain. FAKE TEST DATA: the accounts and projects are made up. */
@WebMvcTest(controllers = PersonViewController.class)
@Import({SecurityConfig.class, MvcSecurityConfig.class, CookieFactory.class, JwtAuthenticationEntryPoint.class,
        JwtRequestFilter.class, RateLimitFilter.class, ActiveSessions.class})
@TestPropertySource(properties = "person.default-password=not-used")
class CapstoneRemoveMentorRouteTest {

    private static final String PROJECT = "/capstone/fake-test-example/";
    private static final String OTHER_PROJECT = "/capstone/fake-test-other/";
    private static final long MENTOR_ID = 7L;
    private static final long OTHER_MENTOR_ID = 8L;
    private static final long TEACHER_MENTOR_ID = 9L;

    @Autowired private MockMvc mvc;
    @MockitoBean private PersonDetailsService personDetailsService;
    @MockitoBean private JwtTokenUtil jwtTokenUtil;
    @MockitoBean private PasswordEncoder passwordEncoder;

    private final Map<Long, Person> people = new HashMap<>();

    @BeforeEach
    void setup() {
        people.put(MENTOR_ID, approvedMentor("fake-test-mentor1"));
        people.put(OTHER_MENTOR_ID, approvedMentor("fake-test-mentor2"));
        people.put(TEACHER_MENTOR_ID, approvedMentor("fake-test-teacher1"));
        // Applies the removal to a real Person, so the state rules under test are the real ones.
        doAnswer(call -> {
            Person person = people.get(call.getArgument(0, Long.class));
            if (person == null) {
                throw new IllegalArgumentException("Person not found.");
            }
            person.removeApprovedCapstone(call.getArgument(1), call.getArgument(2));
            return null;
        }).when(personDetailsService).removeCapstoneMentor(anyLong(), any(), anyString());
    }

    private Person approvedMentor(String uid) {
        Person person = new Person();
        person.setUid(uid);
        person.requestCapstone(PROJECT);
        person.approveCapstone(PROJECT, "fake-test-someone");
        person.requestCapstone(OTHER_PROJECT);      // still pending
        return person;
    }

    private MockHttpSession signedIn(String uid, String... roles) {
        List<GrantedAuthority> authorities = Arrays.stream(roles)
                .map(role -> (GrantedAuthority) new SimpleGrantedAuthority(role)).toList();
        User user = new User(uid, "not-used", authorities);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(new UsernamePasswordAuthenticationToken(user, null, authorities)));
        return session;
    }

    private MockHttpSession teacher() {
        return signedIn("fake-test-teacher-9", "ROLE_USER", "ROLE_TEACHER");
    }

    private MockHttpServletRequestBuilder removal(long personId, String project) {
        return post("/mvc/person/capstones/" + personId + "/remove")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Origin", "client")
                .content("{\"project\":\"" + project + "\"}");
    }

    private void assertNobodyRemoved() {
        for (long id : List.of(MENTOR_ID, OTHER_MENTOR_ID, TEACHER_MENTOR_ID)) {
            assertEquals("approved", people.get(id).capstoneStatus(PROJECT));
        }
    }

    @Test
    void aTeacherCanRemoveAnApprovedMentor() throws Exception {
        mvc.perform(removal(MENTOR_ID, PROJECT).session(teacher())).andExpect(status().isOk());
        assertEquals("denied", people.get(MENTOR_ID).capstoneStatus(PROJECT));
        assertEquals("fake-test-teacher-9", people.get(MENTOR_ID).getCapstoneMentoring().get(PROJECT).get("decidedBy"));
        assertEquals("approved", people.get(OTHER_MENTOR_ID).capstoneStatus(PROJECT));
    }

    @Test
    void anAdminCanRemoveAnApprovedMentor() throws Exception {
        mvc.perform(removal(MENTOR_ID, PROJECT).session(signedIn("fake-test-admin", "ROLE_USER", "ROLE_ADMIN")))
                .andExpect(status().isOk());
        assertEquals("denied", people.get(MENTOR_ID).capstoneStatus(PROJECT));
    }

    @Test
    void mentorsAndStudentsAreRejected() throws Exception {
        MockHttpSession mentor = signedIn("fake-test-mentor2", "ROLE_USER", "ROLE_MENTOR");
        MockHttpSession student = signedIn("fake-test-student", "ROLE_USER", "ROLE_STUDENT");
        for (MockHttpSession caller : List.of(mentor, student)) {
            mvc.perform(removal(MENTOR_ID, PROJECT).session(caller)).andExpect(status().isForbidden());
        }
        assertNobodyRemoved();
    }

    @Test
    void aRequestWithoutTheClientHeaderIsNotAccepted() throws Exception {
        mvc.perform(post("/mvc/person/capstones/" + MENTOR_ID + "/remove").session(teacher())
                .contentType(MediaType.APPLICATION_JSON).content("{\"project\":\"" + PROJECT + "\"}"))
                .andExpect(status().is4xxClientError());
        assertNobodyRemoved();
    }

    @Test
    void signedOutRequestsAreSentToLogin() throws Exception {
        mvc.perform(removal(MENTOR_ID, PROJECT)).andExpect(status().is3xxRedirection());
        assertNobodyRemoved();
    }

    @Test
    void aTeacherWhoIsAlsoAMentorCannotRemoveTheirOwnApproval() throws Exception {
        MockHttpSession teacherMentor = signedIn("fake-test-teacher1", "ROLE_USER", "ROLE_TEACHER", "ROLE_MENTOR");
        mvc.perform(removal(TEACHER_MENTOR_ID, PROJECT).session(teacherMentor)).andExpect(status().isConflict());
        assertNobodyRemoved();
    }

    @Test
    void aProjectTheMentorIsNotApprovedForIsRejected() throws Exception {
        mvc.perform(removal(MENTOR_ID, OTHER_PROJECT).session(teacher())).andExpect(status().isConflict());
        mvc.perform(removal(MENTOR_ID, "/capstone/fake-test-never/").session(teacher())).andExpect(status().isConflict());
        assertEquals("pending", people.get(MENTOR_ID).capstoneStatus(OTHER_PROJECT));
        assertNobodyRemoved();
    }

    @Test
    void aMissingPersonOrABadProjectIsRejected() throws Exception {
        mvc.perform(removal(999L, PROJECT).session(teacher())).andExpect(status().isBadRequest());
        for (String project : List.of("/other/page/", "https://evil.test/capstone/a/", "/capstone/UPPER/", "")) {
            mvc.perform(removal(MENTOR_ID, project).session(teacher())).andExpect(status().isBadRequest());
        }
        assertNobodyRemoved();
    }

    @Test
    void aMentorRemovedTwiceIsRejectedTheSecondTime() throws Exception {
        mvc.perform(removal(MENTOR_ID, PROJECT).session(teacher())).andExpect(status().isOk());
        mvc.perform(removal(MENTOR_ID, PROJECT).session(teacher())).andExpect(status().isConflict());
        assertEquals("denied", people.get(MENTOR_ID).capstoneStatus(PROJECT));
    }
}
