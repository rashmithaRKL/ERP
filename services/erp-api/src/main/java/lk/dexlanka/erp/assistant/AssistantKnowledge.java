package lk.dexlanka.erp.assistant;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lk.dexlanka.erp.assistant.AssistantEvidence.Fact;
import lk.dexlanka.erp.assistant.AssistantEvidence.Source;
import lk.dexlanka.erp.platform.ReadAccess;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/**
 * The product help corpus: {@code classpath:assistant/knowledge/*.md}, one file per module, each a sequence of entries
 * with a header (id, title, module, page, roles, keywords) between {@code ---} lines and a body (a direct answer,
 * numbered steps, then optional notes and {@code - NAME: meaning} bullets). How-to, explain and navigation questions are
 * answered only from these entries, ranked by a small keyword index with inverse document frequency.
 */
@Component
class AssistantKnowledge {
    static final String LOCATION = "classpath*:assistant/knowledge/*.md";
    private static final Pattern PHRASES = Pattern.compile(
            "\\b(?:back(?:ed|ing)? up|log(?:ging)? in|sign(?:ing)? in|trail balance)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern STEP = Pattern.compile("^\\d{1,2}\\.\\s+(.+)$");
    private static final Pattern BULLET = Pattern.compile("^-\\s+([^:]{1,80}):\\s+(.+)$");
    private static final Set<String> STOP = Set.of(
            "a",
            "an",
            "the",
            "and",
            "or",
            "to",
            "of",
            "in",
            "on",
            "for",
            "with",
            "at",
            "by",
            "from",
            "is",
            "are",
            "was",
            "were",
            "be",
            "been",
            "do",
            "does",
            "did",
            "i",
            "we",
            "you",
            "my",
            "our",
            "your",
            "me",
            "it",
            "its",
            "this",
            "that",
            "these",
            "those",
            "how",
            "what",
            "where",
            "when",
            "which",
            "who",
            "why",
            "can",
            "could",
            "should",
            "would",
            "will",
            "please",
            "pls",
            "there",
            "here",
            "about",
            "into",
            "as",
            "if",
            "so",
            "any",
            "some",
            "all",
            "get",
            "need",
            "want",
            "know",
            "tell",
            "show",
            "explain",
            "mean",
            "means",
            "meaning",
            "page",
            "screen",
            "tab",
            "menu",
            "find",
            "see",
            "use",
            "using",
            "erp",
            "dexlanka",
            "system",
            "ask",
            "help",
            "way",
            "steps",
            "step",
            "guide",
            "possible",
            "able",
            "then",
            "now",
            "it's",
            "i'm",
            "whats",
            "what's",
            "hows",
            "doing",
            "there's",
            "go",
            "open",
            "manage",
            "managing",
            "handle",
            "up");
    private static final Map<String, String> SYNONYMS = Map.ofEntries(
            Map.entry("stocktake", "count"),
            Map.entry("stocktaking", "count"),
            Map.entry("grn", "receipt"),
            Map.entry("imei", "serial"),
            Map.entry("imeis", "serial"),
            Map.entry("till", "pos"),
            Map.entry("tills", "pos"),
            Map.entry("bill", "invoice"),
            Map.entry("bills", "invoice"),
            Map.entry("vendor", "supplier"),
            Map.entry("vendors", "supplier"),
            Map.entry("debtor", "receivable"),
            Map.entry("debtors", "receivable"),
            Map.entry("creditor", "payable"),
            Map.entry("creditors", "payable"),
            Map.entry("godown", "warehouse"),
            Map.entry("store", "warehouse"),
            Map.entry("stores", "warehouse"),
            Map.entry("move", "transfer"),
            Map.entry("staff", "user"),
            Map.entry("employee", "employee"),
            Map.entry("login", "sign"),
            Map.entry("logon", "sign"),
            Map.entry("2fa", "two-step"),
            Map.entry("mfa", "two-step"),
            Map.entry("cheque", "payment"),
            Map.entry("refund", "return"),
            Map.entry("refunds", "return"),
            Map.entry("re-order", "reorder"),
            Map.entry("expiry", "expir"),
            Map.entry("expiring", "expir"),
            Map.entry("expired", "expir"),
            Map.entry("expires", "expir"),
            Map.entry("mo", "manufacturing"),
            Map.entry("po", "purchase"),
            Map.entry("so", "sales"));

    /** Page labels as the web app's navigation shows them (routes.tsx). */
    static final Map<String, String> PAGES = Map.ofEntries(
            Map.entry("/", "Overview"),
            Map.entry("/sales", "Sales orders"),
            Map.entry("/inventory", "Inventory"),
            Map.entry("/purchasing", "Purchasing"),
            Map.entry("/manufacturing", "Manufacturing orders"),
            Map.entry("/planning", "Material planning"),
            Map.entry("/boms", "Bills of materials"),
            Map.entry("/routings", "Routings & shifts"),
            Map.entry("/schedule", "Production schedule"),
            Map.entry("/shopfloor", "Shop floor"),
            Map.entry("/quality", "Quality control"),
            Map.entry("/traceability", "Traceability & recalls"),
            Map.entry("/machines", "Work centers"),
            Map.entry("/maintenance", "Maintenance"),
            Map.entry("/performance", "Performance (OEE)"),
            Map.entry("/products", "Products & materials"),
            Map.entry("/reports", "Costs & reports"),
            Map.entry("/costing", "Standard costs & variances"),
            Map.entry("/analytics", "Operations analytics"),
            Map.entry("/forecasts", "Demand forecasts"),
            Map.entry("/accounting", "Accounting"),
            Map.entry("/receivables", "Receivables"),
            Map.entry("/pos", "Point of sale"),
            Map.entry("/payables", "Payables"),
            Map.entry("/workforce", "Workforce"),
            Map.entry("/settings", "Administration"));

    record Entry(
            String id,
            String title,
            String module,
            String page,
            Set<String> roles,
            List<String> keywords,
            String answer,
            List<String> steps,
            List<Fact> terms,
            String notes,
            String file) {
        /** Whether {@code role} may do what the entry describes (ALL: every back-office role). */
        boolean allows(String role) {
            return "ADMIN".equals(role)
                    || roles.contains(role)
                    || (roles.contains("ALL") && ReadAccess.EVERY_ROLE.contains(role));
        }

        Source source() {
            return new Source(pageLabel(page), page, null);
        }

        /** Every word of the entry, for the number check of a rephrasing. */
        String text() {
            return title + "\n" + answer + "\n" + String.join("\n", steps) + "\n"
                    + terms.stream().map(f -> f.label() + ": " + f.value()).reduce("", (x, y) -> x + "\n" + y)
                    + "\n" + notes;
        }
    }

    record Hit(Entry entry, double score) {}

    private final List<Entry> entries;
    private final List<Map<String, Double>> weights = new ArrayList<>();
    private final Map<String, Double> idf = new HashMap<>();
    private final String version;

    AssistantKnowledge() {
        this(load());
    }

    AssistantKnowledge(List<Entry> entries) {
        this.entries = List.copyOf(entries);
        var documentFrequency = new HashMap<String, Integer>();
        for (var e : this.entries) {
            var w = new HashMap<String, Double>();
            for (String t : terms(e.title())) w.merge(t, 4.0, Math::max);
            for (String k : e.keywords()) for (String t : terms(k)) w.merge(t, 3.0, Math::max);
            // Status and field names ("PARTIAL", "QUARANTINE") are what "what does X mean" asks about.
            for (var f : e.terms()) for (String t : terms(f.label())) w.merge(t, 3.0, Math::max);
            for (String t : terms(e.answer() + " " + String.join(" ", e.steps()) + " " + e.notes() + " "
                    + e.terms().stream().map(Fact::label).reduce("", (x, y) -> x + " " + y)))
                w.merge(t, 1.0, Math::max);
            weights.add(w);
            for (String t : w.keySet()) documentFrequency.merge(t, 1, Integer::sum);
        }
        int n = Math.max(1, this.entries.size());
        documentFrequency.forEach((t, df) -> idf.put(t, Math.log(1 + (double) n / df)));
        this.version = this.entries.size() + " entries";
    }

    List<Entry> entries() {
        return entries;
    }

    String version() {
        return version;
    }

    /** The entry with this id, as a certain hit. */
    Optional<Hit> hit(String id) {
        return entries.stream().filter(e -> e.id().equals(id)).findFirst().map(e -> new Hit(e, 100));
    }

    /** The best entries for a (normalized) question, best first, above a relevance floor. */
    List<Hit> search(String question, int limit) {
        question = PHRASES.matcher(question).replaceAll(m -> switch (m.group().toLowerCase(Locale.ROOT)) {
            case "back up", "backed up", "backing up" -> "backup";
            case "log in", "logging in", "sign in", "signing in" -> "sign-in";
            case "trail balance" -> "trial balance";
            default -> m.group();
        });
        var query = new LinkedHashSet<>(terms(question));
        if (query.isEmpty()) return List.of();
        var hits = new ArrayList<Hit>();
        for (int i = 0; i < entries.size(); i++) {
            var e = entries.get(i);
            var w = weights.get(i);
            double score = 0;
            boolean strong = false;
            boolean phrase = false;
            int matched = 0;
            for (String t : query) {
                Double weight = w.get(t);
                if (weight == null) continue;
                matched++;
                score += weight * idf.getOrDefault(t, 0.0);
                if (weight >= 3.0) strong = true;
            }
            for (String keyword : e.keywords()) {
                String p = keyword.toLowerCase(Locale.ROOT).strip();
                if (p.length() > 3
                        && Pattern.compile("\\b" + Pattern.quote(p) + "\\b")
                                .matcher(question)
                                .find()) {
                    score += 4 + p.split(" ").length;
                    strong = true;
                    phrase |= p.contains(" ") || p.length() >= 6;
                }
            }
            if (question.contains(e.title().toLowerCase(Locale.ROOT))) score += 6;
            // One shared word in a long question is chance ("the quick brown fox" and "quick search").
            boolean covered = phrase || matched >= 2 || matched * 2 >= query.size();
            // An entry that covers more of the question ranks above one that matches a single rare word.
            score *= 0.5 + 0.5 * matched / query.size();
            if (strong && covered && score >= 3.0) hits.add(new Hit(e, score));
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return hits.stream().limit(limit).toList();
    }

    static List<String> terms(String text) {
        var out = new ArrayList<String>();
        for (String raw : text.toLowerCase(Locale.ROOT).split("[^a-z0-9'-]+")) {
            String w = raw.replaceAll("^[-']+|[-']+$", "");
            if (w.isEmpty() || STOP.contains(w)) continue;
            w = SYNONYMS.getOrDefault(w, w);
            out.add(stem(w));
        }
        return out;
    }

    static String stem(String w) {
        if (w.length() > 5 && w.endsWith("ies")) return w.substring(0, w.length() - 3) + "y";
        if (w.length() > 5 && w.endsWith("ing")) return w.substring(0, w.length() - 3);
        if (w.length() > 4 && w.endsWith("ed") && !w.endsWith("eed")) return w.substring(0, w.length() - 2);
        if (w.length() > 4 && w.endsWith("es") && (w.endsWith("sses") || w.endsWith("ches") || w.endsWith("xes")))
            return w.substring(0, w.length() - 2);
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss")) return w.substring(0, w.length() - 1);
        return w;
    }

    static String pageLabel(String page) {
        String path = page.contains("?") ? page.substring(0, page.indexOf('?')) : page;
        String label = PAGES.getOrDefault(path, path);
        var tab = Pattern.compile("[?&]tab=([a-z-]+)").matcher(page);
        if (!tab.find()) return label;
        String name = tab.group(1).replace('-', ' ');
        return label + " → " + Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    // ------------------------------------------------------------------ loading

    private static List<Entry> load() {
        try {
            var resources = new PathMatchingResourcePatternResolver().getResources(LOCATION);
            Arrays.sort(resources, Comparator.comparing(r -> String.valueOf(r.getFilename())));
            var out = new ArrayList<Entry>();
            for (Resource r : resources) {
                try (var in = r.getInputStream()) {
                    out.addAll(parse(new String(in.readAllBytes(), StandardCharsets.UTF_8), r.getFilename()));
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The entries of one corpus file; a malformed entry fails startup, so a broken corpus never ships. */
    static List<Entry> parse(String text, String file) {
        var parts = text.replace("\r\n", "\n").split("(?m)^---\\s*$");
        var out = new ArrayList<Entry>();
        for (int i = 1; i + 1 < parts.length; i += 2) {
            var header = new HashMap<String, String>();
            for (String line : parts[i].strip().split("\n")) {
                int colon = line.indexOf(':');
                if (colon > 0)
                    header.put(
                            line.substring(0, colon).strip(),
                            line.substring(colon + 1).strip());
            }
            for (String key : List.of("id", "title", "module", "page", "roles", "keywords"))
                if (!header.containsKey(key) || header.get(key).isBlank())
                    throw new IllegalStateException(file + ": entry " + (i / 2 + 1) + " has no " + key);
            out.add(entry(header, parts[i + 1], file));
        }
        return out;
    }

    private static Entry entry(Map<String, String> h, String body, String file) {
        var answer = new StringBuilder();
        var steps = new ArrayList<String>();
        var terms = new ArrayList<Fact>();
        var notes = new StringBuilder();
        for (String raw : body.strip().split("\n")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                if (!steps.isEmpty() || !terms.isEmpty()) notes.append("\n\n");
                else if (!answer.isEmpty()) answer.append("\n\n");
                continue;
            }
            var step = STEP.matcher(line);
            var bullet = BULLET.matcher(line);
            if (step.matches()) steps.add(step.group(1));
            else if (bullet.matches())
                terms.add(new Fact(bullet.group(1).strip(), bullet.group(2).strip()));
            else if (line.matches("^(?:Statuses|Fields|Status|Types):?$")) continue;
            else if (steps.isEmpty() && terms.isEmpty() && notes.isEmpty()) append(answer, line);
            else append(notes, line);
        }
        var roles = new LinkedHashSet<String>();
        for (String r : h.get("roles").split(",")) roles.add(r.strip().toUpperCase(Locale.ROOT));
        var keywords = Arrays.stream(h.get("keywords").split(","))
                .map(String::strip)
                .filter(k -> !k.isEmpty())
                .toList();
        return new Entry(
                h.get("id"),
                h.get("title"),
                h.get("module").toUpperCase(Locale.ROOT),
                h.get("page"),
                Set.copyOf(roles),
                keywords,
                answer.toString().strip().replaceAll("\n{2,}", "\n\n"),
                List.copyOf(steps),
                List.copyOf(terms),
                notes.toString().strip().replaceAll("\n{2,}", "\n\n"),
                file);
    }

    /** Prose lines join into a paragraph; a "- " bullet keeps its own line, so the chat renders it as a list. */
    private static void append(StringBuilder text, String line) {
        boolean bullet = line.startsWith("- ");
        boolean fresh = text.isEmpty() || text.charAt(text.length() - 1) == '\n';
        if (bullet && !fresh) text.append('\n');
        else if (!fresh) text.append(' ');
        text.append(line);
        if (bullet) text.append('\n');
    }
}
