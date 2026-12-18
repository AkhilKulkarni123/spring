package com.open.spring.mvc.person;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.open.spring.mvc.groups.CapstoneMentorGroups;
import com.open.spring.mvc.groups.CapstoneMentorGroups.Removal;
import com.open.spring.mvc.groups.CapstoneMentorGroups.RemovalStatus;

/**
 * What the remove route does once a teacher takes a mentor's approval back: take the mentor out of the project's chat
 * and say so, or warn. FAKE TEST DATA: the project, group and accounts are made up.
 */
class CapstoneRemovalChatHookTest {

    private static final String PROJECT = "/capstone/fake-test-project/";

    private final PersonDetailsService details = mock(PersonDetailsService.class);
    private final CapstoneMentorGroups chats = mock(CapstoneMentorGroups.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<CapstoneMentorGroups> provider = mock(ObjectProvider.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        PersonViewController controller = new PersonViewController();
        ReflectionTestUtils.setField(controller, "repository", details);
        ReflectionTestUtils.setField(controller, "capstoneMentorGroups", provider);
        when(provider.getIfAvailable()).thenReturn(chats);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private MockHttpServletResponse remove(String role) throws Exception {
        var who = UsernamePasswordAuthenticationToken.authenticated("fake-test-teacher", null, List.of(new SimpleGrantedAuthority(role)));
        return mvc.perform(post("/mvc/person/capstones/10/remove").header("X-Origin", "client")
                .contentType(MediaType.APPLICATION_JSON).content("{\"project\":\"" + PROJECT + "\"}").principal(who)).andReturn().getResponse();
    }

    @Test
    void aRemovalTakesTheMentorOutOfTheChatAndSaysSo() throws Exception {
        when(chats.removeMentor(10L, PROJECT, "fake-test-teacher")).thenReturn(new Removal(RemovalStatus.REMOVED, "fake-test-team", null));
        MockHttpServletResponse response = remove("ROLE_TEACHER");
        assertEquals(200, response.getStatus());
        assertTrue(response.getContentAsString().contains("\"groupChat\":\"removed\"") && response.getContentAsString().contains("fake-test-team"));
        assertFalse(response.getContentAsString().contains("warning"));
        verify(details).removeCapstoneMentor(10L, PROJECT, "fake-test-teacher");
    }

    @Test
    void aMentorWhoStaysInTheChatBecauseOfAnotherProjectIsSaidSo() throws Exception {
        when(chats.removeMentor(10L, PROJECT, "fake-test-teacher")).thenReturn(new Removal(RemovalStatus.KEPT, "fake-test-team", null));
        MockHttpServletResponse response = remove("ROLE_ADMIN");
        assertEquals(200, response.getStatus());
        assertTrue(response.getContentAsString().contains("\"groupChat\":\"kept\""), response.getContentAsString());
        assertFalse(response.getContentAsString().contains("warning"));
    }

    @Test
    void whenTheMentorCouldNotBeTakenOutTheRemovalStandsAndTheAnswerCarriesAWarning() throws Exception {
        when(chats.removeMentor(10L, PROJECT, "fake-test-teacher"))
                .thenReturn(new Removal(RemovalStatus.NOT_REMOVED, "fake-test-team", "Fake Test was not taken out of \"fake-test-team\"."));
        MockHttpServletResponse response = remove("ROLE_TEACHER");
        assertEquals(200, response.getStatus());
        assertTrue(response.getContentAsString().contains("\"warning\":\"Removed from the project. Fake Test was not taken out"), response.getContentAsString());
        verify(details).removeCapstoneMentor(10L, PROJECT, "fake-test-teacher");
    }

    @Test
    void aFailureTakingTheMentorOutIsAWarningAndNeverUndoesTheRemoval() throws Exception {
        when(chats.removeMentor(10L, PROJECT, "fake-test-teacher")).thenThrow(new IllegalStateException("fake-test boom"));
        MockHttpServletResponse response = remove("ROLE_TEACHER");
        assertEquals(200, response.getStatus());
        assertTrue(response.getContentAsString().contains("\"groupChat\":\"not_removed\"") && response.getContentAsString().contains("Remove them in Messages"),
                response.getContentAsString());
        verify(details).removeCapstoneMentor(10L, PROJECT, "fake-test-teacher");
    }

    @Test
    void withNoChatServiceTheRemovalStillWorks() throws Exception {
        when(provider.getIfAvailable()).thenReturn(null);
        assertEquals(200, remove("ROLE_TEACHER").getStatus());
        verify(details).removeCapstoneMentor(10L, PROJECT, "fake-test-teacher");
    }

    @Test
    void aRefusedRemovalNeverTouchesTheChat() throws Exception {
        doThrow(new IllegalStateException("This mentor is not approved for that project."))
                .when(details).removeCapstoneMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(409, remove("ROLE_TEACHER").getStatus());
        verify(chats, never()).removeMentor(any(), anyString(), anyString());
    }

    @Test
    void someoneWhoIsNotAStaffMemberChangesNothing() throws Exception {
        assertEquals(403, remove("ROLE_MENTOR").getStatus());
        verify(details, never()).removeCapstoneMentor(any(), anyString(), anyString());
        verify(chats, never()).removeMentor(any(), anyString(), anyString());
    }
}
