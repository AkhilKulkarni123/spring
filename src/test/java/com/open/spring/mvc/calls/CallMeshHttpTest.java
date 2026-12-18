package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.person.Person;

/**
 * Calls the browsers carry themselves (calls.media=mesh): the pass, joining, passing offers and
 * candidates between pages, what each page tells the others, leaving and going silent, and Spring
 * sending pages out (a removal, the safety rules, the end of the call) through MeshRelay, over the
 * real call services and the in-memory store.
 */
class CallMeshHttpTest {

    private static final String ORIGIN = "http://localhost:4500";

    private final ObjectMapper json = Jackson2ObjectMapperBuilder.json().build();
    private CallTestStore store;
    private MockMvc mvc;
    private UsernamePasswordAuthenticationToken ada;
    private UsernamePasswordAuthenticationToken niko;
    private UsernamePasswordAuthenticationToken mentor;
    private UsernamePasswordAuthenticationToken teacher;
    private UsernamePasswordAuthenticationToken stranger;
    private int id;

    /** One page in the call: its connection and inbox. */
    private record Page(String connection, String inbox) {}

    @BeforeEach
    void setUp() throws Exception {
        store = CallTestStore.mesh();
        Person adaPerson = store.person(1, "ada", "ROLE_USER", "ROLE_STUDENT");
        Person nikoPerson = store.person(2, "niko", "ROLE_USER", "ROLE_STUDENT");
        Person mentorPerson = store.person(3, "grace", "ROLE_USER", "ROLE_STUDENT", "ROLE_MENTOR");
        ada = CallTestStore.login(adaPerson);
        niko = CallTestStore.login(nikoPerson);
        mentor = CallTestStore.login(mentorPerson);
        teacher = CallTestStore.login(store.person(4, "mort", "ROLE_USER", "ROLE_TEACHER"));
        stranger = CallTestStore.login(store.person(5, "eve", "ROLE_USER", "ROLE_STUDENT"));
        store.group(12, "Binary Beasts", adaPerson, nikoPerson, mentorPerson);
        CallApiRestController calls = store.controller();
        mvc = MockMvcBuilders.standaloneSetup(calls, store.meshController(calls))
                .setControllerAdvice(store.exceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
                .build();
        String room = mvc.perform(fromPages(post("/api/calls")).principal(ada)
                        .content("{\"contextType\":\"GROUP\",\"contextKey\":\"12\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.media").value("mesh"))
                .andReturn().getResponse().getContentAsString();
        id = json.readTree(room).get("id").asInt();
    }

    private static MockHttpServletRequestBuilder fromPages(MockHttpServletRequestBuilder request) {
        return request.header("Origin", ORIGIN).header("X-Origin", "client").contentType(MediaType.APPLICATION_JSON);
    }

    private ResultActions mesh(String route, UsernamePasswordAuthenticationToken who, String body) throws Exception {
        return mvc.perform(fromPages(post("/api/calls/" + id + "/mesh/" + route)).principal(who).content(body));
    }

    private String token(UsernamePasswordAuthenticationToken who) throws Exception {
        String response = mvc.perform(fromPages(post("/api/calls/" + id + "/token")).principal(who))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("token").asText();
    }

    private Page join(UsernamePasswordAuthenticationToken who) throws Exception {
        String response = mesh("join", who, "{\"token\":\"" + token(who) + "\"}")
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode joined = json.readTree(response);
        store.scheduler.runDue();
        return new Page(joined.get("connection").asText(), joined.get("inbox").asText());
    }

    private String connectionBody(Page page) {
        return "{\"connection\":\"" + page.connection() + "\"}";
    }

    /** The frames sent to this page's inbox so far, as JSON. */
    private List<JsonNode> framesTo(Page page) {
        return store.meshFrames.stream()
                .filter(frame -> frame.getKey().equals(MeshRelay.TOPIC + page.inbox()))
                .map(frame -> json.<JsonNode>valueToTree(frame.getValue()))
                .toList();
    }

    private List<String> typesTo(Page page) {
        return framesTo(page).stream().map(frame -> frame.get("type").asText()).toList();
    }

    private String room() {
        return store.room(id).getRoomName();
    }

    // ---- the pass ----

    @Test
    void passIsForTheMeshWithTheBrowsersStunServers() throws Exception {
        mvc.perform(fromPages(post("/api/calls/" + id + "/token")).principal(ada))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.media").value("mesh"))
                .andExpect(jsonPath("$.url").value("mesh"))
                .andExpect(jsonPath("$.group").value(String.valueOf(id)))
                .andExpect(jsonPath("$.iceServers[0].urls").value("stun:stun.l.google.com:19302"))
                .andExpect(jsonPath("$.canModerate").value(false));
    }

    @Test
    void turnServersCarryTheirUsernameAndCredential() {
        store.properties.getMesh().setIceUrls(List.of("stun:stun.example.test", "turn:turn.example.test:3478"));
        store.properties.getMesh().setTurnUsername("ocs");
        store.properties.getMesh().setTurnCredential("secret");

        List<Map<String, Object>> servers = store.properties.getMesh().iceServers();

        assertEquals(Map.of("urls", "stun:stun.example.test"), servers.get(0));
        assertEquals(Map.of("urls", "turn:turn.example.test:3478", "username", "ocs", "credential", "secret"), servers.get(1));
    }

    @Test
    void aPassWorksOnceAndOnlyForWhoItWasMadeFor() throws Exception {
        String pass = token(ada);

        mesh("join", niko, "{\"token\":\"" + pass + "\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("PASS_REJECTED"));
        // Refused for niko, the pass is used up for ada too.
        mesh("join", ada, "{\"token\":\"" + pass + "\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("PASS_REJECTED"));
        mesh("join", ada, "{\"token\":\"made-up\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("PASS_REJECTED"));
    }

    @Test
    void anOutOfDatePassIsRefused() throws Exception {
        String pass = token(ada);
        store.scheduler.clock.advance(Duration.ofSeconds(61));

        mesh("join", ada, "{\"token\":\"" + pass + "\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("PASS_REJECTED"));
    }

    @Test
    void someoneWhoMayNotJoinTheRoomCannotUseTheMesh() throws Exception {
        mesh("join", stranger, "{\"token\":\"x\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("NOT_A_MEMBER"));
    }

    @Test
    void aFullCallRefusesOneMoreButNotAnotherTabOfSomeoneIn() throws Exception {
        store.properties.getMesh().setMaxPeople(2);
        join(ada);
        join(niko);

        mvc.perform(fromPages(post("/api/calls/" + id + "/token")).principal(teacher))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("ROOM_FULL"));
        join(ada); // a second tab
    }

    @Test
    void aRoomDisplayNeedsGalene() throws Exception {
        mvc.perform(fromPages(post("/api/calls/" + id + "/display")).principal(teacher))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.reason").value("MEDIA_UNAVAILABLE"));
    }

    // ---- joining ----

    @Test
    void joiningPutsThePersonInTheCallAndTellsThoseAlreadyThere() throws Exception {
        Page first = join(ada);

        assertEquals(CallState.LIVE, store.room(id).getState());
        assertTrue(store.presence.isPresent(room(), CallTestStore.identityOf("ada")));
        assertEquals(List.of("people"), typesTo(first));

        String response = mesh("join", niko, "{\"token\":\"" + token(niko) + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.peers[0].connection").value(first.connection()))
                .andExpect(jsonPath("$.peers[0].identity").value(CallTestStore.identityOf("ada")))
                .andExpect(jsonPath("$.people." + CallTestStore.identityOf("niko") + ".name").value("niko"))
                .andExpect(jsonPath("$.heartbeatSeconds").value(10))
                .andExpect(jsonPath("$.identity").value(CallTestStore.identityOf("niko")))
                .andReturn().getResponse().getContentAsString();
        String second = json.readTree(response).get("connection").asText();

        List<JsonNode> toFirst = framesTo(first);
        JsonNode arrived = toFirst.get(toFirst.size() - 1);
        assertEquals("peer-joined", arrived.get("type").asText());
        assertEquals(second, arrived.get("connection").asText());
        assertEquals(CallTestStore.identityOf("niko"), arrived.get("identity").asText());
        // The room's people reached the first page with both of them in it.
        JsonNode people = toFirst.get(toFirst.size() - 2);
        assertEquals("people", people.get("type").asText());
        assertTrue(people.get("people").has(CallTestStore.identityOf("niko")));
        mvc.perform(fromPages(get("/api/calls/" + id)).principal(ada))
                .andExpect(jsonPath("$.participantCount").value(2));
    }

    @Test
    void helloAnswersOnThePagesOwnInbox() throws Exception {
        Page page = join(ada);

        mesh("hello", ada, connectionBody(page)).andExpect(status().isNoContent());

        assertEquals("hello", typesTo(page).get(typesTo(page).size() - 1));
    }

    // ---- passing messages ----

    @Test
    void anOfferGoesToTheOtherPageMarkedWithWhoSentIt() throws Exception {
        Page first = join(ada);
        Page second = join(niko);

        mesh("signal", niko, "{\"connection\":\"" + second.connection() + "\",\"to\":\"" + first.connection()
                + "\",\"signal\":{\"description\":{\"type\":\"offer\",\"sdp\":\"v=0\"}}}")
                .andExpect(status().isNoContent());

        List<JsonNode> toFirst = framesTo(first);
        JsonNode signal = toFirst.get(toFirst.size() - 1);
        assertEquals("signal", signal.get("type").asText());
        assertEquals(second.connection(), signal.get("from").asText());
        assertEquals(CallTestStore.identityOf("niko"), signal.get("identity").asText());
        assertEquals("offer", signal.get("signal").get("description").get("type").asText());
    }

    @Test
    void aMessageMustBeAnOfferAnswerOrCandidateToSomeoneInTheCall() throws Exception {
        Page first = join(ada);
        Page second = join(niko);
        String from = "{\"connection\":\"" + second.connection() + "\",";

        mesh("signal", niko, from + "\"to\":\"" + first.connection() + "\",\"signal\":{\"hack\":1}}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("invalid_signal"));
        mesh("signal", niko, from + "\"to\":\"nobody\",\"signal\":{\"candidate\":{}}}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.reason").value("PEER_NOT_FOUND"));
        mesh("signal", niko, from + "\"to\":\"" + first.connection() + "\",\"signal\":{\"candidate\":\""
                + "x".repeat(MeshRelay.MAX_SIGNAL_CHARS) + "\"}}")
                .andExpect(status().isBadRequest());
    }

    @Test
    void nobodyCanSpeakForSomeoneElsesPage() throws Exception {
        Page first = join(ada);
        join(niko);

        mesh("beat", niko, connectionBody(first))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.reason").value("NOT_IN_CALL"));
        mesh("leave", niko, connectionBody(first)).andExpect(status().isNoContent());
        mesh("beat", ada, connectionBody(first)).andExpect(status().isNoContent());
    }

    @Test
    void whatAPageSendsReachesTheOthersWithOnlyTheKnownKeys() throws Exception {
        Page first = join(ada);
        Page second = join(niko);

        mesh("state", niko, "{\"connection\":\"" + second.connection()
                + "\",\"muted\":true,\"camera\":\"{abc-123}\",\"screen\":\"<script>\",\"hand\":true,\"extra\":1}")
                .andExpect(status().isNoContent());

        List<JsonNode> toFirst = framesTo(first);
        JsonNode state = toFirst.get(toFirst.size() - 1);
        assertEquals("state", state.get("type").asText());
        assertEquals(second.connection(), state.get("connection").asText());
        assertTrue(state.get("state").get("muted").asBoolean());
        assertEquals("{abc-123}", state.get("state").get("camera").asText());
        assertTrue(state.get("state").get("screen").isNull());
        assertTrue(state.get("state").get("hand").asBoolean());
        assertEquals(4, state.get("state").size());
        // A page joining later gets it with the peers.
        mesh("join", teacher, "{\"token\":\"" + token(teacher) + "\"}")
                .andExpect(jsonPath("$.peers[1].state.muted").value(true));
    }

    @Test
    void aReactionReachesTheOthersButNotTooOftenAndOnlyKnownOnes() throws Exception {
        Page first = join(ada);
        Page second = join(niko);
        String from = "{\"connection\":\"" + second.connection() + "\",\"reaction\":";

        mesh("react", niko, from + "\"clap\"}").andExpect(status().isNoContent());
        JsonNode reaction = framesTo(first).get(framesTo(first).size() - 1);
        assertEquals("reaction", reaction.get("type").asText());
        assertEquals(second.connection(), reaction.get("connection").asText());
        assertEquals(CallTestStore.identityOf("niko"), reaction.get("identity").asText());
        assertEquals("clap", reaction.get("reaction").asText());
        assertFalse(typesTo(second).contains("reaction"));

        // Too soon after the last one: dropped, quietly.
        mesh("react", niko, from + "\"heart\"}").andExpect(status().isNoContent());
        assertEquals(1, typesTo(first).stream().filter("reaction"::equals).count());
        store.scheduler.advance(MeshRelay.REACTION_GAP);
        mesh("react", niko, from + "\"heart\"}").andExpect(status().isNoContent());
        assertEquals(2, typesTo(first).stream().filter("reaction"::equals).count());

        mesh("react", niko, from + "\"<img>\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("invalid_reaction"));
        mesh("react", ada, from + "\"clap\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.reason").value("NOT_IN_CALL"));
    }

    // ---- leaving ----

    @Test
    void leavingTellsTheOthersAndTheCallEndsOnceEmpty() throws Exception {
        Page first = join(ada);
        Page second = join(niko);

        mesh("leave", niko, connectionBody(second)).andExpect(status().isNoContent());
        store.scheduler.runDue();

        assertEquals("peer-left", typesTo(first).get(typesTo(first).size() - 2));
        assertFalse(store.presence.isPresent(room(), CallTestStore.identityOf("niko")));
        mesh("leave", ada, connectionBody(first)).andExpect(status().isNoContent());
        store.scheduler.runDue();
        store.scheduler.advance(CallConnectionService.FINISH_AFTER);
        assertEquals(CallState.IDLE, store.room(id).getState());
    }

    @Test
    void aSilentPageHasLeft() throws Exception {
        Page first = join(ada);
        Page second = join(niko);

        for (int i = 0; i < 4; i++) {
            store.scheduler.advance(Duration.ofSeconds(10));
            mesh("beat", ada, connectionBody(first)).andExpect(status().isNoContent());
        }
        store.scheduler.runDue();

        assertEquals("kicked", typesTo(second).get(typesTo(second).size() - 1));
        assertTrue(typesTo(first).contains("peer-left"));
        assertFalse(store.presence.isPresent(room(), CallTestStore.identityOf("niko")));
        mesh("beat", niko, connectionBody(second)).andExpect(status().isNotFound());
    }

    // ---- Spring sending pages out ----

    @Test
    void aRemovedPersonHearsWhyAndGetsNoNewPass() throws Exception {
        Page first = join(ada);
        Page removed = join(niko);

        mvc.perform(fromPages(post("/api/calls/" + id + "/participants/" + CallTestStore.identityOf("niko") + "/remove"))
                        .principal(teacher))
                .andExpect(status().isNoContent());
        store.scheduler.runDue();

        JsonNode kicked = framesTo(removed).get(framesTo(removed).size() - 1);
        assertEquals("kicked", kicked.get("type").asText());
        assertEquals("REMOVED", kicked.get("reason").asText());
        assertTrue(typesTo(first).contains("peer-left"));
        mvc.perform(fromPages(post("/api/calls/" + id + "/token")).principal(niko))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("REMOVED"));
    }

    @Test
    void aMentorLeftWithStudentsGoesBackToWaitForATeacher() throws Exception {
        Page teacherPage = join(teacher);
        join(ada);
        Page mentorPage = join(mentor);

        mesh("leave", teacher, connectionBody(teacherPage)).andExpect(status().isNoContent());
        store.scheduler.runDue();

        JsonNode kicked = framesTo(mentorPage).get(framesTo(mentorPage).size() - 1);
        assertEquals("WAITING_FOR_SUPERVISOR", kicked.get("reason").asText());
        mvc.perform(fromPages(post("/api/calls/" + id + "/token")).principal(mentor))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("WAITING_FOR_SUPERVISOR"));
    }

    @Test
    void aJoinTheRulesRefuseIsAnsweredWithTheReasonAndNobodySeesIt() throws Exception {
        Page first = join(ada);
        String pass = token(niko);
        int before = framesTo(first).size();
        // A teacher's pause holds niko after the pass was given and before the join arrives.
        store.supervisor.hold(room(), store.tokens.participant(store.people.findByUid("niko")));

        mesh("join", niko, "{\"token\":\"" + pass + "\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("PAUSED"));
        store.scheduler.runDue();

        assertEquals(before, framesTo(first).size());
        assertEquals(1, store.mesh.peopleIn(room()));
    }

    @Test
    void endingTheCallSendsEveryoneOut() throws Exception {
        Page first = join(ada);
        Page second = join(niko);

        mvc.perform(fromPages(post("/api/calls/" + id + "/end")).principal(teacher)).andExpect(status().isNoContent());
        store.scheduler.runDue();

        for (Page page : List.of(first, second)) {
            JsonNode kicked = framesTo(page).get(framesTo(page).size() - 1);
            assertEquals("ENDED", kicked.get("reason").asText());
        }
        assertEquals(CallState.IDLE, store.room(id).getState());
        assertEquals(0, store.mesh.peopleIn(room()));
    }

    @Test
    void afterARestartALiveRoomEmpties() {
        CallRoomEntity live = store.room(id);
        live.setState(CallState.LIVE);

        store.connections.watchLiveRooms();
        store.scheduler.runDue();
        store.scheduler.advance(CallConnectionService.FINISH_AFTER);

        assertEquals(CallState.IDLE, store.room(id).getState());
    }
}
