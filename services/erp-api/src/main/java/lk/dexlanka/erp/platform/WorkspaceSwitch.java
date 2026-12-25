package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * MB-2a/2c (V129): the signed-in person's own workspaces and sessions.
 *
 * <ul>
 *   <li>{@code GET /api/auth/workspaces} and {@code POST /api/auth/workspace}: the workspace switcher. A person with
 *       memberships in several workspaces signs in once and moves the session to another active membership: a new
 *       session id, the membership's principal (its home company, role and session version), the register row moves
 *       with it, and the switch is recorded in the workspace entered. A workspace the person is not an active member of
 *       answers 404, like a record of another workspace. It complements the MB-28a company switcher, which moves within
 *       one workspace.
 *   <li>{@code GET /api/auth/sessions}, {@code POST /api/auth/sessions/{id}/revoke} and {@code POST
 *       /api/auth/sessions/revoke-others}: the device list ({@link SignInSessions}).
 * </ul>
 */
@RestController
class WorkspaceSwitch {
    private final Persons persons;
    private final SignInSessions sessions;
    private final SecurityEvents events;

    WorkspaceSwitch(Persons persons, SignInSessions sessions, SecurityEvents events) {
        this.persons = persons;
        this.sessions = sessions;
        this.events = events;
    }

    @WarehouseScopedRoute
    @GetMapping("/api/auth/workspaces")
    List<Map<String, Object>> workspaces(Authentication auth) {
        var a = Actor.of(auth);
        return persons.workspaces(persons.personOf(a), a.tenant());
    }

    @WarehouseScopedRoute
    @PostMapping("/api/auth/workspace")
    Map<String, Object> switchWorkspace(
            Authentication auth,
            @Valid @RequestBody AccountCommands.SwitchWorkspace c,
            HttpServletRequest req,
            HttpServletResponse res) {
        var a = Actor.of(auth);
        if (a.tenant().equals(c.workspace()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You are already working in this workspace");
        String person = persons.personOf(a);
        var target = persons.memberships(person).stream()
                .filter(m -> m.active() && m.workspace().equals(c.workspace()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace not found"));
        var listed = persons.workspaces(person, a.tenant()).stream()
                .filter(w -> target.workspace().equals(w.get("id")))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace not found"));
        var next = persons.principal(target.workspace(), target.userId(), persons.person(person));
        if (next == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace not found");
        String from = persons.workspaces(person, a.tenant()).stream()
                .filter(w -> Boolean.TRUE.equals(w.get("current")))
                .map(w -> String.valueOf(w.get("name")))
                .findFirst()
                .orElse("another workspace");
        // A new session id at a privilege change (session fixation); the register row follows the session.
        AuthController.signIn(next, req, res);
        sessions.moved(req.getSession(), next);
        persons.used(person, next.actor().tenant(), false);
        events.record(SecurityEvents.WORKSPACE_SWITCHED, next.actor(), "Switched from " + from, req);
        var out = new LinkedHashMap<String, Object>();
        out.put("workspace", next.actor().tenant());
        out.put("name", listed.get("name"));
        out.put("role", next.actor().role());
        out.put("company", next.actor().company());
        return out;
    }

    @WarehouseScopedRoute
    @GetMapping("/api/auth/sessions")
    Map<String, Object> sessions(Authentication auth, HttpServletRequest req) {
        var a = Actor.of(auth);
        var out = new LinkedHashMap<String, Object>();
        out.put("sessions", sessions.list(persons.personOf(a), req.getSession(false)));
        out.put("idleMinutes", sessions.idle().toMinutes());
        out.put("absoluteHours", sessions.absolute().toHours());
        return out;
    }

    @WarehouseScopedRoute
    @PostMapping("/api/auth/sessions/{id}/revoke")
    Map<String, Object> revoke(Authentication auth, @PathVariable String id, HttpServletRequest req) {
        var a = Actor.of(auth);
        if (id.equals(sessions.id(req.getSession(false))))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Use Sign out to end this session");
        if (!sessions.revoke(persons.personOf(a), id))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found");
        events.record(SecurityEvents.SESSION_REVOKED, a, "Signed out one other session", req);
        return Map.of("status", "REVOKED");
    }

    @WarehouseScopedRoute
    @PostMapping("/api/auth/sessions/revoke-others")
    Map<String, Object> revokeOthers(Authentication auth, HttpServletRequest req) {
        var a = Actor.of(auth);
        int ended = sessions.revokeOthers(persons.personOf(a), req.getSession(false), "REVOKED_OTHERS");
        events.record(SecurityEvents.SESSION_REVOKED, a, "Signed out every other session (" + ended + ")", req);
        return Map.of("status", "REVOKED", "ended", ended);
    }
}
