package com.open.spring.mvc.calls;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;
import com.open.spring.mvc.person.Person;

import jakarta.servlet.http.HttpServletRequest;

/**
 * /api/calls/{id}/mesh/*: what a call page sends while the browsers carry the video themselves
 * (calls.media=mesh, MeshRelay). Each route checks the same things as /api/calls (the off switch,
 * the page origin, a signed-in person who may join the room) and then that the connection named is
 * the person's own. Refusals are {"reason": ...}.
 */
@RestController
@RequestMapping("/api/calls/{id:\\d+}/mesh")
@ConditionalOnProperty(prefix = "calls", name = "media", havingValue = "mesh", matchIfMissing = true)
public class CallMeshRestController {

    /** POST .../join body: the pass from POST /api/calls/{id}/token. */
    public record JoinRequest(String token) {}

    /** The body of every other route: the page's connection, and what it sends. */
    public record ConnectionRequest(String connection) {}

    public record SignalRequest(String connection, String to, JsonNode signal) {}

    public record StateRequest(String connection, Boolean muted, String camera, String screen, Boolean hand) {}

    public record ReactionRequest(String connection, String reaction) {}

    private final CallApiRestController calls;
    private final CallRoomService rooms;
    private final CallTokenService tokens;
    private final MeshRelay relay;

    public CallMeshRestController(CallApiRestController calls, CallRoomService rooms, CallTokenService tokens,
            MeshRelay relay) {
        this.calls = calls;
        this.rooms = rooms;
        this.tokens = tokens;
        this.relay = relay;
    }

    /** The person and the room's name, once they may join it. */
    private record Caller(String room, String identity) {}

    private Caller caller(long id, Authentication authentication, HttpServletRequest request) {
        Person person = calls.signedIn(authentication, request);
        CallRoomEntity room = rooms.find(person, id);
        return new Caller(room.getRoomName(), tokens.participant(person).identity());
    }

    /**
     * POST .../join {token} - 200 {connection, inbox, peers, people, heartbeatSeconds}; 403
     * PASS_REJECTED, ROOM_FULL, or the reason Spring sent the page straight back out with (REMOVED,
     * PAUSED, WAITING_FOR_SUPERVISOR...).
     */
    @PostMapping("/join")
    public MeshRelay.Joined join(@PathVariable long id, @RequestBody JoinRequest body, Authentication authentication,
            HttpServletRequest request) {
        Caller caller = caller(id, authentication, request);
        return relay.join(caller.room(), caller.identity(), body.token());
    }

    /** POST .../hello {connection} - 204; Spring sends {"type":"hello"} to the page's inbox. */
    @PostMapping("/hello")
    public ResponseEntity<Void> hello(@PathVariable long id, @RequestBody ConnectionRequest body,
            Authentication authentication, HttpServletRequest request) {
        Caller caller = caller(id, authentication, request);
        relay.hello(caller.room(), caller.identity(), body.connection());
        return ResponseEntity.noContent().build();
    }

    /** POST .../beat {connection} - 204 while the page is in the call; 404 NOT_IN_CALL once it isn't. */
    @PostMapping("/beat")
    public ResponseEntity<Void> beat(@PathVariable long id, @RequestBody ConnectionRequest body,
            Authentication authentication, HttpServletRequest request) {
        Caller caller = caller(id, authentication, request);
        relay.beat(caller.room(), caller.identity(), body.connection());
        return ResponseEntity.noContent().build();
    }

    /** POST .../signal {connection, to, signal} - 204; 404 NOT_IN_CALL or PEER_NOT_FOUND, 400 invalid_signal. */
    @PostMapping("/signal")
    public ResponseEntity<Void> signal(@PathVariable long id, @RequestBody SignalRequest body,
            Authentication authentication, HttpServletRequest request) {
        Caller caller = caller(id, authentication, request);
        JsonNode signal = body.signal();
        boolean valid = signal != null && signal.isObject() && (signal.has("description") || signal.has("candidate"));
        relay.signal(caller.room(), caller.identity(), body.connection(), body.to(), valid ? signal : null,
                valid ? signal.toString().length() : 0);
        return ResponseEntity.noContent().build();
    }

    /** POST .../state {connection, muted, camera, screen, hand} - 204; the others get it to draw this page's tile. */
    @PostMapping("/state")
    public ResponseEntity<Void> state(@PathVariable long id, @RequestBody StateRequest body,
            Authentication authentication, HttpServletRequest request) {
        Caller caller = caller(id, authentication, request);
        relay.state(caller.room(), caller.identity(), body.connection(), body.muted(), body.camera(), body.screen(),
                body.hand());
        return ResponseEntity.noContent().build();
    }

    /** POST .../react {connection, reaction} - 204; the others get {type: reaction}. 400 invalid_reaction. */
    @PostMapping("/react")
    public ResponseEntity<Void> react(@PathVariable long id, @RequestBody ReactionRequest body,
            Authentication authentication, HttpServletRequest request) {
        Caller caller = caller(id, authentication, request);
        relay.react(caller.room(), caller.identity(), body.connection(), body.reaction());
        return ResponseEntity.noContent().build();
    }

    /** POST .../leave {connection} - 204, also for a page already gone. */
    @PostMapping("/leave")
    public ResponseEntity<Void> leave(@PathVariable long id, @RequestBody ConnectionRequest body,
            Authentication authentication, HttpServletRequest request) {
        Caller caller = caller(id, authentication, request);
        relay.leave(caller.room(), caller.identity(), body.connection());
        return ResponseEntity.noContent().build();
    }
}
