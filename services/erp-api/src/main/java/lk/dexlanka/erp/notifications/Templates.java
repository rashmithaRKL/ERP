package lk.dexlanka.erp.notifications;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lk.dexlanka.erp.platform.Store;
import org.springframework.core.io.ClassPathResource;

/**
 * Template text with {@code {{variable}}} placeholders, and the built-in templates in English, Sinhala and Tamil
 * ({@code resources/notifications/templates.json}, checked complete when the class loads). Rendering is a single pass:
 * a value that itself contains {@code {{…}}} is never expanded again.
 */
public final class Templates {
    private Templates() {}

    public static final List<String> LANGUAGES = List.of("en", "si", "ta");
    public static final Map<String, String> LANGUAGE_LABELS = Map.of("en", "English", "si", "Sinhala", "ta", "Tamil");
    static final int TEXT_MAX = 1000;
    static final int EMAIL_MAX = 5000;
    static final int SUBJECT_MAX = 200;

    private static final Pattern VARIABLE = Pattern.compile("\\{\\{\\s*([a-z_]+)\\s*}}");

    /** One template: the subject (e-mail only) and the body. */
    public record Template(String subject, String body) {}

    private static final Map<String, Template> DEFAULTS = load();

    static String key(NotificationEvent event, String format, String language) {
        return event.name() + "|" + format + "|" + language;
    }

    /** The built-in template of an event, format and language. */
    public static Template builtIn(NotificationEvent event, String format, String language) {
        var t = DEFAULTS.get(key(event, format, language));
        if (t == null) throw new IllegalStateException("No built-in template " + key(event, format, language));
        return t;
    }

    /** The variables a text uses, in order of first use. */
    public static List<String> variables(String text) {
        var used = new LinkedHashSet<String>();
        if (text != null) {
            Matcher m = VARIABLE.matcher(text);
            while (m.find()) used.add(m.group(1));
        }
        return List.copyOf(used);
    }

    /** The values of the variables a text uses, in order of first use (WhatsApp template body parameters). */
    public static List<String> parameters(String text, Map<String, String> values) {
        var out = new ArrayList<String>();
        for (String name : variables(text)) out.add(values.getOrDefault(name, ""));
        return out;
    }

    public static String render(String text, Map<String, String> values) {
        if (text == null) return null;
        Matcher m = VARIABLE.matcher(text);
        var out = new StringBuilder();
        while (m.find()) m.appendReplacement(out, Matcher.quoteReplacement(values.getOrDefault(m.group(1), "")));
        m.appendTail(out);
        return out.toString();
    }

    /** 409 unless the template uses only the event's variables and fits its format. */
    static void validate(NotificationEvent event, String format, String subject, String body) {
        Store.require(
                event.formats().contains(format), event.label() + " has no " + format.toLowerCase() + " template");
        Store.require(body != null && !body.isBlank(), "Write the message text");
        if ("EMAIL".equals(format)) {
            Store.require(subject != null && !subject.isBlank(), "Write the e-mail subject");
            Store.require(subject.length() <= SUBJECT_MAX, "Keep the subject to " + SUBJECT_MAX + " characters");
            Store.require(!subject.contains("\n") && !subject.contains("\r"), "Keep the subject on one line");
            Store.require(body.length() <= EMAIL_MAX, "Keep the e-mail to " + EMAIL_MAX + " characters");
        } else {
            Store.require(subject == null || subject.isBlank(), "Text messages have no subject");
            Store.require(body.length() <= TEXT_MAX, "Keep the text to " + TEXT_MAX + " characters");
        }
        var allowed = Set.copyOf(event.variables());
        var unknown = new ArrayList<String>();
        for (String name : variables(subject)) if (!allowed.contains(name)) unknown.add(name);
        for (String name : variables(body)) if (!allowed.contains(name)) unknown.add(name);
        Store.require(
                unknown.isEmpty(),
                "Unknown variable "
                        + String.join(
                                ", ", unknown.stream().map(v -> "{{" + v + "}}").toList()) + ". Use "
                        + String.join(
                                ", ",
                                event.variables().stream()
                                        .map(v -> "{{" + v + "}}")
                                        .toList()));
        if (event.sensitive()) Store.require(body.contains("{{link}}") || body.contains("{{ link }}"), "Keep {{link}}");
    }

    /**
     * SMS segments of a text: GSM-7 160 characters (153 per part when split), Unicode (Sinhala, Tamil, emoji) 70 (67).
     */
    public static Map<String, Object> segments(String text) {
        boolean unicode = text.codePoints().anyMatch(c -> c > 0x7e || (c < 0x20 && c != '\n' && c != '\r'));
        int length = text.codePointCount(0, text.length());
        int single = unicode ? 70 : 160;
        int part = unicode ? 67 : 153;
        int parts = length == 0 ? 0 : length <= single ? 1 : (length + part - 1) / part;
        var out = new LinkedHashMap<String, Object>();
        out.put("characters", length);
        out.put("unicode", unicode);
        out.put("segments", parts);
        return out;
    }

    private static Map<String, Template> load() {
        try (InputStream in = new ClassPathResource("notifications/templates.json").getInputStream()) {
            JsonNode root = new ObjectMapper().readTree(in);
            var out = new LinkedHashMap<String, Template>();
            for (NotificationEvent event : NotificationEvent.values()) {
                JsonNode node = root.path(event.name());
                for (String format : event.formats())
                    for (String language : LANGUAGES) {
                        JsonNode t = node.path(format).path(language);
                        String body = t.path("body").asText(null);
                        String subject =
                                "EMAIL".equals(format) ? t.path("subject").asText(null) : null;
                        if (body == null || ("EMAIL".equals(format) && subject == null))
                            throw new IllegalStateException("templates.json lacks " + key(event, format, language));
                        validate(event, format, subject, body);
                        out.put(key(event, format, language), new Template(subject, body));
                    }
            }
            return Map.copyOf(out);
        } catch (IOException e) {
            throw new UncheckedIOException("notifications/templates.json could not be read", e);
        }
    }
}
