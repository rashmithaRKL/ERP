package lk.dexlanka.erp.notifications;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The account e-mails of MB-2b (V129: invitation, password reset, e-mail verification; activation): templates in three
 * languages and this Java entry point; {@code platform.Invitations} and {@code platform.PasswordRecovery} send them. The messages are sensitive: the delivery log never shows their
 * text, and the link leaves the database as soon as the message is final. The caller's transaction and workspace
 * context apply; {@code dedupe} names the link (for example its id), so a retried request sends once.
 */
@Service
public class AccountMail {
    private static final DateTimeFormatter EXPIRES =
            DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH).withZone(Store.BUSINESS_ZONE);

    private final NotificationQueue queue;

    AccountMail(NotificationQueue queue) {
        this.queue = queue;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Object> activation(
            String tenant, String email, String name, String workspace, String link, Instant expires, String dedupe) {
        return send(tenant, NotificationEvent.ACCOUNT_ACTIVATION, email, name, null, workspace, link, expires, dedupe);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Object> invitation(
            String tenant,
            String email,
            String name,
            String inviter,
            String workspace,
            String link,
            Instant expires,
            String dedupe) {
        return send(tenant, NotificationEvent.USER_INVITATION, email, name, inviter, workspace, link, expires, dedupe);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Object> passwordReset(
            String tenant, String email, String name, String workspace, String link, Instant expires, String dedupe) {
        return send(tenant, NotificationEvent.PASSWORD_RESET, email, name, null, workspace, link, expires, dedupe);
    }

    /** V129: a link that confirms the person's e-mail address. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Object> emailVerification(
            String tenant, String email, String name, String workspace, String link, Instant expires, String dedupe) {
        return send(tenant, NotificationEvent.EMAIL_VERIFICATION, email, name, null, workspace, link, expires, dedupe);
    }

    private Map<String, Object> send(
            String tenant,
            NotificationEvent event,
            String email,
            String name,
            String inviter,
            String workspace,
            String link,
            Instant expires,
            String dedupe) {
        Store.require(
                link != null && (link.startsWith("https://") || link.startsWith("http://localhost")),
                "Account links must be https");
        var values = new LinkedHashMap<String, String>();
        values.put("name", name == null ? "" : name);
        values.put("workspace", workspace == null ? "" : workspace);
        values.put("link", link);
        values.put("expires", EXPIRES.format(expires == null ? Instant.now() : expires));
        if (inviter != null) values.put("inviter", inviter);
        return queue.enqueue(
                tenant,
                new NotificationQueue.Request(
                        event, Channel.EMAIL, email, null, null, values, "ACCOUNT", null, null, dedupe, null));
    }
}
