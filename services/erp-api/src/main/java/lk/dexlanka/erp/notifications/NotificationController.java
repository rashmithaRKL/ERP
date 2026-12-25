package lk.dexlanka.erp.notifications;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * V124 notifications centre: {@code /api/admin/notifications/**} (ADMIN) and a customer's message settings at
 * {@code /api/partners/{id}/messaging} (SALES, ADMIN).
 */
@RestController
class NotificationController {
    private final NotificationService service;
    private final NotificationQuery query;

    NotificationController(NotificationService service, NotificationQuery query) {
        this.service = service;
        this.query = query;
    }

    @GetMapping("/api/admin/notifications")
    Map<String, Object> overview(Authentication a) {
        return query.overview(Actor.of(a));
    }

    @PostMapping("/api/admin/notifications/settings")
    Map<String, Object> settings(
            Authentication a,
            @Valid @RequestBody NotificationCommands.SaveSettings c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.saveSettings(Actor.of(a), c, k);
    }

    @PostMapping("/api/admin/notifications/events/{event}")
    Map<String, Object> event(
            Authentication a,
            @PathVariable String event,
            @Valid @RequestBody NotificationCommands.SaveEvent c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.saveEvent(Actor.of(a), event, c, k);
    }

    @GetMapping("/api/admin/notifications/templates")
    Map<String, Object> templates(Authentication a) {
        return query.templates(Actor.of(a));
    }

    @PostMapping("/api/admin/notifications/templates/{event}/{format}/{language}")
    Map<String, Object> template(
            Authentication a,
            @PathVariable String event,
            @PathVariable String format,
            @PathVariable String language,
            @Valid @RequestBody NotificationCommands.SaveTemplate c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.saveTemplate(Actor.of(a), event, format, language, c, k);
    }

    @PostMapping("/api/admin/notifications/templates/{event}/{format}/{language}/reset")
    Map<String, Object> resetTemplate(
            Authentication a,
            @PathVariable String event,
            @PathVariable String format,
            @PathVariable String language,
            @RequestHeader("Idempotency-Key") String k) {
        return service.resetTemplate(Actor.of(a), event, format, language, k);
    }

    /** Read-only: renders a draft with sample values; nothing is saved or sent. */
    @PostMapping("/api/admin/notifications/preview")
    Map<String, Object> preview(Authentication a, @Valid @RequestBody NotificationCommands.Preview c) {
        return query.preview(Actor.of(a), c);
    }

    @GetMapping("/api/admin/notifications/messages")
    Map<String, Object> messages(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) String event,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.messages(Actor.of(a), status, channel, event, q, from, to, limit, before);
    }

    @GetMapping("/api/admin/notifications/inbox")
    Map<String, Object> inbox(
            Authentication a,
            @RequestParam(required = false) String channel,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.inbox(Actor.of(a), channel, limit, before);
    }

    @PostMapping("/api/admin/notifications/test")
    Map<String, Object> test(
            Authentication a,
            @Valid @RequestBody NotificationCommands.TestSend c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.test(Actor.of(a), c, k);
    }

    @GetMapping("/api/admin/notifications/opt-outs")
    Map<String, Object> optOuts(
            Authentication a,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.optOuts(Actor.of(a), limit, before);
    }

    @PostMapping("/api/admin/notifications/opt-outs")
    Map<String, Object> addOptOut(
            Authentication a,
            @Valid @RequestBody NotificationCommands.OptOut c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.addOptOut(Actor.of(a), c, k);
    }

    @PostMapping("/api/admin/notifications/opt-outs/{id}/remove")
    Map<String, Object> removeOptOut(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return service.removeOptOut(Actor.of(a), id, k);
    }

    @PostMapping("/api/admin/notifications/summary")
    Map<String, Object> summary(Authentication a, @RequestHeader("Idempotency-Key") String k) {
        return service.runSummary(Actor.of(a), k);
    }

    @GetMapping("/api/partners/{id}/messaging")
    Map<String, Object> customer(Authentication a, @PathVariable String id) {
        return query.customer(Actor.of(a), id);
    }

    @PostMapping("/api/partners/{id}/messaging")
    Map<String, Object> saveCustomer(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody NotificationCommands.CustomerMessaging c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.saveCustomer(Actor.of(a), id, c, k);
    }
}
