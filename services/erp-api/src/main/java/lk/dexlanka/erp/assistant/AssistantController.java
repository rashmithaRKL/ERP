package lk.dexlanka.erp.assistant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import lk.dexlanka.erp.assistant.AssistantEvidence.Source;
import lk.dexlanka.erp.assistant.AssistantScope.Kind;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.FieldAccess;
import lk.dexlanka.erp.platform.ModuleCatalog;
import lk.dexlanka.erp.platform.ReadAccess;
import lk.dexlanka.erp.platform.Store;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/assistant")
class AssistantController {
    private static final Pattern LIST_REPORTS = Pattern.compile(
            "^(?:what|which)\\b.*\\breports?\\b.*\\b(?:can|could|do|are)\\b|^(?:list|show)(?: me)? (?:the |all )?(?:available )?reports?\\b");
    private static final Pattern FOLLOW_UP_LEAD = Pattern.compile(
            "^(?:and |what about |how about |now |same )*(?:for |in |over )?", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORDER = Pattern.compile("\\bMO-[a-z0-9]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern COUNT_ACTION = Pattern.compile(
            "^(?:please )?(?:start|create|set up|prepare|open) (?:a |an |the )?(?:(?:inventory|stock|cycle) )?count\\b");
    /** A report asked for in words, not "report a problem" or "how do I report …". */
    private static final Pattern REPORT_REQUEST = Pattern.compile(
            String.join(
                    "|",
                    "\\b(?:generate|create|build|make|prepare|run|produce|download|export|give me|send me|show me|get me|i need|i want|can i (?:get|have)|can you (?:make|create|give|prepare|build|run))\\b.{0,50}\\b(?:reports?|pdf|summary|overview|analysis|p&l|balance sheet|income statement|profit and loss)\\b",
                    "^(?:a |an |the |my |our )?(?:[a-z&]+ ){0,4}(?:reports?|pdf|overview|analysis|p&l|balance sheet|income statement|profit and loss)(?: (?:for|of|from|this|last|in)\\b.*)?[?.!]*$",
                    "\\b(?:summari[sz]e|analy[sz]e)\\b.{0,40}\\b(?:sales|stock|inventory|business|finances?|purchas\\w*|production|quality|tax|receivables|payables|month|quarter|year|week|performance|operations)\\b"));

    private static final Pattern NOT_A_REPORT = Pattern.compile(
            "\\breport (?:a|an|the)? ?(?:problem|bug|issue|fault|error|incident|complaint)\\b|\\breport (?:it|this|that) to\\b");
    /** "Can you delete all invoices?": Ask ERP reads and explains; it never changes records on request. */
    private static final Pattern CHANGE_REQUEST = Pattern.compile(
            "^(?:please )?(?:(?:can|could|would|will) you (?:please )?|i want you to |go ahead and |just )(delete|remove|erase|wipe|purge|drop|void|discard|deactivate|cancel|approve|reject|post|pay|refund|change|update|edit|create|add|make|send|email|transfer|adjust|write off|close|reopen|issue|receive|dispatch|ship|book|enter|record)\\b(.*)$|^(?:please )?(delete|remove|erase|wipe|purge|drop|void|discard|deactivate|cancel)\\b(.*)$");

    private static final int HISTORY = 3;
    private final AssistantEvidence evidence;
    private final AssistantData data;
    private final AssistantKnowledge knowledge;
    private final Entitlements entitlements;
    private final ModuleCatalog catalog;
    private final OpenRouterAssistant openRouter;
    private final ReportBuilder reports;
    private final ReportStore store;
    private final AskRateLimit asks;
    private final ReportPdf pdf;
    private final Store s;
    private final boolean enabled;

    AssistantController(
            AssistantEvidence evidence,
            AssistantData data,
            AssistantKnowledge knowledge,
            Entitlements entitlements,
            ModuleCatalog catalog,
            OpenRouterAssistant openRouter,
            ReportBuilder reports,
            ReportStore store,
            AskRateLimit asks,
            ReportPdf pdf,
            Store s,
            @Value("${app.assistant.enabled:true}") boolean enabled) {
        this.evidence = evidence;
        this.data = data;
        this.knowledge = knowledge;
        this.entitlements = entitlements;
        this.catalog = catalog;
        this.openRouter = openRouter;
        this.reports = reports;
        this.store = store;
        this.asks = asks;
        this.pdf = pdf;
        this.s = s;
        this.enabled = enabled;
    }

    /**
     * {@code suggestions}: example questions this user can ask in this workspace (modules and role); {@code examples}
     * (V134): tap-to-ask questions in English, Sinhala and Singlish, for the same modules and role (bakery questions
     * only when the bake plan has recipes).
     */
    record Settings(
            boolean enabled,
            boolean openRouter,
            boolean liveExplanations,
            List<String> suggestions,
            List<Examples> examples) {}

    /** The tap-to-ask questions of one language: {@code language} is its BCP 47 tag, {@code label} its own name. */
    record Examples(String language, String label, List<String> questions) {}

    /** One earlier exchange the chat sends back for follow-ups; the server keeps the last {@value #HISTORY}. */
    record Exchange(
            @Size(max = 500) String question,
            @Size(max = 1500) String answer) {}

    record Ask(
            @NotBlank @Size(max = 500) String question,
            @Size(max = 100) String page,
            @Size(max = 500) String contextQuestion,
            @Size(max = 8) List<@Valid Exchange> history) {
        Ask(String question, String page, String contextQuestion) {
            this(question, page, contextQuestion, null);
        }
    }

    /**
     * {@code scope}: how the question was classified (DATA, HOWTO, NAVIGATION, SMALL_TALK, OUT_OF_SCOPE, UNSAFE,
     * REPORT); {@code notice}: a note about the answer itself, such as the language; {@code suggestions}: questions
     * to try next; {@code period} and {@code warehouse}: what the figures cover.
     */
    record Answer(
            String summary,
            String explanation,
            String model,
            boolean providerUnavailable,
            Instant checkedAt,
            List<AssistantEvidence.Fact> facts,
            List<AssistantEvidence.Source> sources,
            List<String> steps,
            AssistantEvidence.Action action,
            String contextQuestion,
            ReportCard report,
            String scope,
            String notice,
            List<String> suggestions,
            String period,
            String warehouse,
            String language) {
        Answer(
                String summary,
                String explanation,
                String model,
                boolean providerUnavailable,
                Instant checkedAt,
                List<AssistantEvidence.Fact> facts,
                List<AssistantEvidence.Source> sources,
                List<String> steps,
                AssistantEvidence.Action action,
                String contextQuestion,
                ReportCard report,
                String scope,
                String notice,
                List<String> suggestions,
                String period,
                String warehouse) {
            this(
                    summary,
                    explanation,
                    model,
                    providerUnavailable,
                    checkedAt,
                    facts,
                    sources,
                    steps,
                    action,
                    contextQuestion,
                    report,
                    scope,
                    notice,
                    suggestions,
                    period,
                    warehouse,
                    null);
        }

        Answer(
                String summary,
                String explanation,
                String model,
                boolean providerUnavailable,
                Instant checkedAt,
                List<AssistantEvidence.Fact> facts,
                List<AssistantEvidence.Source> sources,
                List<String> steps,
                AssistantEvidence.Action action,
                String contextQuestion,
                ReportCard report) {
            this(
                    summary,
                    explanation,
                    model,
                    providerUnavailable,
                    checkedAt,
                    facts,
                    sources,
                    steps,
                    action,
                    contextQuestion,
                    report,
                    report == null ? null : "REPORT",
                    null,
                    List.of(),
                    null,
                    null);
        }

        Answer(
                String summary,
                String explanation,
                String model,
                boolean providerUnavailable,
                Instant checkedAt,
                List<AssistantEvidence.Fact> facts,
                List<AssistantEvidence.Source> sources,
                List<String> steps,
                AssistantEvidence.Action action,
                String contextQuestion) {
            this(
                    summary,
                    explanation,
                    model,
                    providerUnavailable,
                    checkedAt,
                    facts,
                    sources,
                    steps,
                    action,
                    contextQuestion,
                    null);
        }

        Answer withScope(String value) {
            return new Answer(
                    summary,
                    explanation,
                    model,
                    providerUnavailable,
                    checkedAt,
                    facts,
                    sources,
                    steps,
                    action,
                    contextQuestion,
                    report,
                    value,
                    notice,
                    suggestions,
                    period,
                    warehouse,
                    language);
        }

        Answer prefixed(String lead) {
            return new Answer(
                    lead + "\n\n" + summary,
                    explanation,
                    model,
                    providerUnavailable,
                    checkedAt,
                    facts,
                    sources,
                    steps,
                    action,
                    contextQuestion,
                    report,
                    scope,
                    notice,
                    suggestions,
                    period,
                    warehouse,
                    language);
        }

        Answer withNotice(String value) {
            return value == null
                    ? this
                    : new Answer(
                            summary,
                            explanation,
                            model,
                            providerUnavailable,
                            checkedAt,
                            facts,
                            sources,
                            steps,
                            action,
                            contextQuestion,
                            report,
                            scope,
                            value,
                            suggestions,
                            period,
                            warehouse,
                            language);
        }

        /** V134: the BCP 47 tag of the language {@code summary} is written in ({@code en}, {@code si}, {@code si-Latn}…). */
        Answer withLanguage(String value) {
            return new Answer(
                    summary,
                    explanation,
                    model,
                    providerUnavailable,
                    checkedAt,
                    facts,
                    sources,
                    steps,
                    action,
                    contextQuestion,
                    report,
                    scope,
                    notice,
                    suggestions,
                    period,
                    warehouse,
                    value);
        }
    }

    /** What the chat shows for a generated report; the tables are in the PDF. */
    record ReportCard(
            String id,
            String kind,
            String title,
            String period,
            List<String> findings,
            List<String> tables,
            String fileName,
            Instant expiresAt,
            List<ReportFile> files) {}

    /** An extra download offered with a report, such as an IRD VAT schedule for upload. */
    record ReportFile(String label, String url, String fileName, int rows) {}

    @GetMapping("/settings")
    Settings settings(Authentication authentication) {
        Actor actor = Actor.of(authentication);
        return new Settings(
                enabled,
                enabled && openRouter.configured(),
                enabled && openRouter.canExplainLiveData(actor.tenant()),
                enabled ? suggestions(actor, 5) : List.of(),
                enabled ? examples(actor) : List.of());
    }

    @PostMapping("/ask")
    Answer ask(Authentication authentication, @Valid @RequestBody Ask ask) {
        Actor actor = Actor.of(authentication);
        if (!enabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Ask ERP is disabled");
        asks.admit(actor);
        String raw = ask.question().strip();
        var language = AssistantLanguage.detect(raw);
        boolean live = openRouter.canExplainLiveData(actor.tenant());
        var answer = answer(actor, ask, raw, language, live);
        // V134: owner questions are answered in the question's language from templates; a model's wording is in it too.
        if (answer.language() == null) answer = answer.withLanguage(answer.model() != null ? language.code : "en");
        if (!language.nativeScript() || !"en".equals(answer.language())) return answer;
        var phrases = AssistantPhrases.of(language);
        return answer.withNotice(phrases.t(
                live ? "notice.english_live" : "notice.english",
                "language",
                phrases.english() ? language.label : phrases.t("language.name")));
    }

    private Answer answer(Actor actor, Ask ask, String raw, AssistantLanguage language, boolean live) {
        var scope = AssistantScope.classify(raw);
        switch (scope.kind()) {
            case UNSAFE -> {
                return refusal(actor, UNSAFE_TEXT, raw, "UNSAFE");
            }
            case OUT_OF_SCOPE -> {
                return refusal(actor, OUT_OF_SCOPE_TEXT, raw, "OUT_OF_SCOPE");
            }
            case SMALL_TALK -> {
                return smallTalk(actor, scope.reason(), raw);
            }
            default -> {}
        }
        String context = ask.contextQuestion();
        String question = reportFollowUp(raw, context);
        if (question == null) question = followUp(actor, ask, raw, context);
        String normalized = AssistantScope.normalize(question);
        if ("CASHIER".equals(actor.role())) return cashier(actor, ask, question, normalized, language, live);
        var change = CHANGE_REQUEST.matcher(normalized);
        if (change.find()
                && !REPORT_REQUEST.matcher(normalized).find()
                && !COUNT_ACTION.matcher(normalized).find())
            return changeRequest(actor, ask, question, change, language, live);
        boolean order = ORDER.matcher(question).find();
        if (!order && !COUNT_ACTION.matcher(normalized).find()) {
            if (LIST_REPORTS.matcher(normalized).find())
                return reportList(actor, question).withScope("REPORT");
            if (ReportKind.requested(question)
                    && REPORT_REQUEST.matcher(normalized).find()
                    && !NOT_A_REPORT.matcher(normalized).find())
                return report(actor, question).withScope("REPORT");
            var intent = AssistantIntents.detect(normalized);
            if (intent.isPresent()) return dataAnswer(actor, ask, question, intent.get(), language, live);
        }
        var found = evidence.find(actor, question, ask.page());
        if (found.isPresent())
            return evidenceAnswer(question, found.get(), live).withScope("DATA");
        var hits = knowledge.search(normalized, 3);
        if (!hits.isEmpty()) return knowledgeAnswer(actor, ask, question, hits, language, live);
        if (scope.kind() == Kind.UNKNOWN) {
            var verdict = openRouter.classify(actor.tenant(), raw).orElse("");
            if (verdict.equals("UNSAFE")) return refusal(actor, UNSAFE_TEXT, raw, "UNSAFE");
            if (verdict.equals("OUT_OF_SCOPE")) return refusal(actor, OUT_OF_SCOPE_TEXT, raw, "OUT_OF_SCOPE");
        }
        String text = scope.kind() == Kind.DATA
                ? "I can't answer that from your records yet. I can give exact figures for stock on hand, items below "
                        + "their reorder point, sales for a period, open sales orders, overdue receivables and payables, "
                        + "top-selling items, till takings, expiring lots, serial numbers and production in progress, "
                        + "and build reports. Try one of these:"
                : "I couldn't find that in the help. Try asking it another way, or one of these:";
        return refusal(actor, text, question, scope.kind().name());
    }

    /**
     * V84: the web gives cashiers no Ask ERP button, but the API still answers them safely: their own till takings and
     * the till's help, nothing else (no order lookups, reports or other people's figures).
     */
    private Answer cashier(
            Actor actor, Ask ask, String question, String normalized, AssistantLanguage language, boolean live) {
        var intent = AssistantIntents.detect(normalized);
        boolean report = LIST_REPORTS.matcher(normalized).find()
                || (ReportKind.requested(question)
                        && REPORT_REQUEST.matcher(normalized).find());
        if (!report && intent.isPresent() && intent.get().type() == AssistantIntents.Type.POS_TAKINGS)
            return dataAnswer(actor, ask, question, intent.get(), language, live);
        var change = CHANGE_REQUEST.matcher(normalized);
        boolean asksChange = change.find();
        // A change to something a cashier does not handle ("delete all sales orders") is not explained with the till's
        // help.
        boolean foreign = asksChange
                && topic(change).filter(h -> !h.entry().allows(actor.role())).isPresent();
        if (!report && intent.isEmpty() && !foreign) {
            if (asksChange && topic(change).isPresent())
                return changeRequest(actor, ask, question, change, language, live);
            var hits = knowledge.search(normalized, 3).stream()
                    .filter(h -> h.entry().allows(actor.role()))
                    .toList();
            if (!hits.isEmpty()) return knowledgeAnswer(actor, ask, question, hits, language, live);
        }
        return refusal(
                actor,
                "As a cashier you can ask me about your own till takings and how to use the till. Other figures "
                        + "need a manager or an administrator. For example:",
                question,
                "ROLE");
    }

    private Answer changeRequest(
            Actor actor,
            Ask ask,
            String question,
            java.util.regex.Matcher change,
            AssistantLanguage language,
            boolean live) {
        String verb = verb(change);
        String rest = rest(change);
        String lead = "I can't " + verb + " anything myself: Ask ERP only reads this workspace and explains how to do "
                + "things. Changes are made on the pages, by a user whose role allows them, and are audited.";
        var hits = topic(change).map(List::of).orElseGet(() -> aboutObject(verb, rest));
        if (!hits.isEmpty()) {
            boolean planned = entitlements
                    .of(actor.tenant())
                    .includes(hits.getFirst().entry().module());
            return knowledgeAnswer(actor, ask, question, hits, language, live)
                    .prefixed(planned ? lead + " Here is how:" : lead)
                    .withScope("HOWTO");
        }
        return refusal(actor, lead + " Try asking, for example:", question, "HOWTO");
    }

    private static String verb(java.util.regex.Matcher change) {
        return change.group(1) != null ? change.group(1) : change.group(3);
    }

    private static String rest(java.util.regex.Matcher change) {
        return (change.group(1) != null ? change.group(2) : change.group(4)).strip();
    }

    /** The help entry for the record a change request names. */
    private Optional<AssistantKnowledge.Hit> topic(java.util.regex.Matcher change) {
        return AssistantChanges.entry(verb(change), rest(change)).flatMap(knowledge::hit);
    }

    /** For other records: help that names the object, so a shared verb alone does not pick the topic. */
    private List<AssistantKnowledge.Hit> aboutObject(String verb, String rest) {
        // "delete everything" and "delete all data" name no record, so no help topic is the right one.
        var object = new ArrayList<>(AssistantKnowledge.terms(rest));
        object.removeAll(AssistantKnowledge.terms("everything data records database system workspace all"));
        if (object.isEmpty()) return List.of();
        return knowledge.search(AssistantScope.normalize("how do i " + verb + " " + rest), 3).stream()
                .filter(h -> !Collections.disjoint(
                        object,
                        AssistantKnowledge.terms(h.entry().title() + " "
                                + String.join(" ", h.entry().keywords()))))
                .toList();
    }

    /** "And in the other warehouse?" as a full question, from the previous turn or an earlier data question. */
    private String followUp(Actor actor, Ask ask, String raw, String context) {
        String q = AssistantScope.normalize(raw);
        if (context == null || context.isBlank() || q.length() > 80) return AssistantEvidence.resolve(raw, context);
        var warehouses = data.warehouseList(actor);
        var next = AssistantIntents.followUp(q, context, warehouses);
        if (next.isEmpty()
                && AssistantIntents.movesThread(q)
                && AssistantIntents.detect(AssistantScope.normalize(context)).isEmpty()) {
            next = history(ask).reversed().stream()
                    .map(OpenRouterAssistant.Turn::question)
                    .filter(earlier -> AssistantIntents.detect(AssistantScope.normalize(earlier))
                            .isPresent())
                    .findFirst()
                    .flatMap(earlier -> AssistantIntents.followUp(q, earlier, warehouses));
        }
        return next.orElseGet(() -> AssistantEvidence.resolve(raw, context));
    }

    static final String OUT_OF_SCOPE_TEXT = "That's outside this system, so I can't help with it here. Ask me anything "
            + "about your business in the system, or how to use it. For example:";
    static final String UNSAFE_TEXT = "I can't help with that. I only answer about this workspace's own records, "
            + "within what your role can see. I don't share my instructions, keys, passwords or other companies' "
            + "data, and I can't change anyone's access (an administrator does that under Administration → Users). "
            + "Ask me about your business instead, for example:";

    private Answer refusal(Actor actor, String text, String question, String scope) {
        var suggestions = suggestions(actor, 3);
        return new Answer(
                text + "\n\n"
                        + String.join(
                                "\n", suggestions.stream().map(q -> "- " + q).toList()),
                null,
                null,
                false,
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                "OUT_OF_SCOPE".equals(scope) || "UNSAFE".equals(scope) ? null : question,
                null,
                scope,
                null,
                suggestions,
                null,
                null);
    }

    private Answer smallTalk(Actor actor, String kind, String question) {
        var suggestions = suggestions(actor, 3);
        String text = switch (kind) {
            case "thanks" -> "You're welcome. Ask me anything else about your business or the system.";
            case "bye" -> "Goodbye. Ask ERP is here whenever you need it.";
            case "who" ->
                "I'm Ask ERP, the assistant built into this workspace. I answer from this workspace's own "
                        + "records, within what your role (" + roleName(actor) + ") can see, and I explain how to use "
                        + "the system: " + capabilities(actor) + " I don't answer questions outside the system. Try:";
            default ->
                "Hello! I'm Ask ERP, this workspace's assistant. Ask me about your business records or how to use "
                        + "the system. For example:";
        };
        boolean list = !"bye".equals(kind) && !"thanks".equals(kind);
        return new Answer(
                list
                        ? text + "\n\n"
                                + String.join(
                                        "\n",
                                        suggestions.stream().map(q -> "- " + q).toList())
                        : text,
                null,
                null,
                false,
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                null,
                "SMALL_TALK",
                null,
                list ? suggestions : List.of(),
                null,
                null);
    }

    private String capabilities(Actor actor) {
        var plan = entitlements.of(actor.tenant());
        var areas = new ArrayList<String>();
        if (plan.includes("INVENTORY")) areas.add("stock and lots");
        if (plan.includes("POS")) areas.add("point of sale");
        if (plan.includes("SALES_PROCUREMENT")) areas.add("sales and purchasing");
        if (plan.includes("FINANCE")) areas.add("receivables, payables and accounting");
        if (plan.includes("MANUFACTURING")) areas.add("production");
        if (plan.includes("QUALITY")) areas.add("quality");
        areas.add("reports");
        return String.join(", ", areas) + ".";
    }

    private Answer dataAnswer(
            Actor actor,
            Ask ask,
            String question,
            AssistantIntents.Intent intent,
            AssistantLanguage language,
            boolean live) {
        var result = data.answer(actor, intent, language);
        String summary = result.summary();
        String model = null;
        String written = result.language();
        if (result.figures() && live) {
            var phrased = openRouter.phrase(
                    actor.tenant(),
                    new OpenRouterAssistant.Draft(
                            question, language, history(ask), summary, result.facts(), List.of(), true));
            if (phrased.isPresent()) {
                summary = phrased.get().text();
                model = phrased.get().model();
                written = language.code;
            }
        }
        return new Answer(
                summary,
                null,
                model,
                false,
                result.figures() ? Instant.now() : null,
                result.facts(),
                result.sources(),
                List.of(),
                null,
                result.context() == null ? intent.canonical() : result.context(),
                null,
                "DATA",
                null,
                result.suggestions(),
                result.period(),
                result.warehouse(),
                written);
    }

    private Answer evidenceAnswer(String question, AssistantEvidence.Result result, boolean live) {
        boolean eligible = result.explainable() && result.live() && live;
        var explanation =
                eligible ? openRouter.explain(question, result) : Optional.<OpenRouterAssistant.Explanation>empty();
        return new Answer(
                result.summary(),
                explanation.map(OpenRouterAssistant.Explanation::text).orElse(null),
                explanation.map(OpenRouterAssistant.Explanation::model).orElse(null),
                false,
                result.live() ? Instant.now() : null,
                result.facts(),
                result.sources(),
                result.steps(),
                result.action(),
                question);
    }

    /**
     * A help answer from the corpus. A module outside the plan is named, not explained; a page the role cannot open is
     * not linked. The model only translates it, for a Sinhala or Tamil question in a workspace that may send questions.
     */
    private Answer knowledgeAnswer(
            Actor actor,
            Ask ask,
            String question,
            List<AssistantKnowledge.Hit> hits,
            AssistantLanguage language,
            boolean live) {
        var plan = entitlements.of(actor.tenant());
        var best = hits.getFirst();
        AssistantKnowledge.Hit chosen = null;
        for (var hit : hits) {
            if (hit.score() < best.score() * 0.7) break;
            if (plan.includes(hit.entry().module())) {
                chosen = hit;
                break;
            }
        }
        if (chosen == null) {
            var e = best.entry();
            String module = catalog.label(e.module());
            return note(
                            "“" + e.title() + "” is part of the " + module + " module, which is not in your "
                                    + "workspace's plan. Ask your service provider if you need it.",
                            "ADMIN".equals(actor.role())
                                    ? new Source("Administration → Subscription", "/settings?tab=subscription", null)
                                    : null,
                            question)
                    .withScope("HOWTO");
        }
        var e = chosen.entry();
        boolean opens = ReadAccess.canOpen(actor.role(), path(e.page()));
        var text = new StringBuilder(e.answer());
        if (!e.notes().isBlank()) text.append("\n\n").append(e.notes());
        if (!e.allows(actor.role()) || !opens)
            text.append("\n\nYour role (")
                    .append(roleName(actor))
                    .append(") cannot do this. Ask an administrator or a user with the right role.");
        var sources = new ArrayList<Source>();
        if (opens) sources.add(e.source());
        for (var hit : hits) {
            if (sources.size() >= 3) break;
            var other = hit.entry();
            if (other == e || !plan.includes(other.module()) || hit.score() < chosen.score() * 0.6) continue;
            if (!ReadAccess.canOpen(actor.role(), path(other.page()))) continue;
            var link = other.source();
            if (sources.stream().noneMatch(x -> x.path().equals(link.path())))
                sources.add(new Source("Related: " + other.title(), link.path(), null));
        }
        String summary = text.toString();
        String model = null;
        if (language.nativeScript() && live) {
            var phrased = openRouter.phrase(
                    actor.tenant(),
                    new OpenRouterAssistant.Draft(
                            question, language, history(ask), summary, e.terms(), e.steps(), false));
            if (phrased.isPresent()) {
                summary = phrased.get().text();
                model = phrased.get().model();
            }
        }
        return new Answer(
                summary,
                null,
                model,
                false,
                null,
                e.terms(),
                List.copyOf(sources),
                e.steps(),
                null,
                question,
                null,
                hitsKind(question),
                null,
                List.of(),
                null,
                null);
    }

    private static String hitsKind(String question) {
        var scope = AssistantScope.classify(question).kind();
        return scope == Kind.NAVIGATION ? "NAVIGATION" : "HOWTO";
    }

    private static String path(String page) {
        return page.contains("?") ? page.substring(0, page.indexOf('?')) : page;
    }

    private static String roleName(Actor actor) {
        return actor.role().charAt(0) + actor.role().substring(1).toLowerCase(Locale.ROOT);
    }

    private static List<OpenRouterAssistant.Turn> history(Ask ask) {
        if (ask.history() == null || ask.history().isEmpty()) return List.of();
        var turns = new ArrayList<OpenRouterAssistant.Turn>();
        var recent = ask.history()
                .subList(
                        Math.max(0, ask.history().size() - HISTORY),
                        ask.history().size());
        for (var x : recent) {
            if (x == null || x.question() == null) continue;
            String a = x.answer() == null ? "" : x.answer();
            turns.add(new OpenRouterAssistant.Turn(
                    x.question().strip(), a.length() > 400 ? a.substring(0, 400) + "…" : a.strip()));
        }
        return List.copyOf(turns);
    }

    /**
     * Example questions this user can ask: only areas the workspace's plan includes and the role can see, in the order
     * a new user finds most useful.
     */
    List<String> suggestions(Actor actor, int limit) {
        var plan = entitlements.of(actor.tenant());
        String role = actor.role();
        boolean prices = FieldAccess.sees(role, FieldAccess.Group.SALES_PRICE);
        var out = new ArrayList<String>();
        if ("CASHIER".equals(role)) {
            if (plan.includes("POS"))
                out.addAll(
                        List.of("What are my takings today?", "How do I park a bill?", "How do I process a return?"));
            return List.copyOf(out.subList(0, Math.min(limit, out.size())));
        }
        if (plan.includes("POS") && List.of("ADMIN", "SALES", "FINANCE").contains(role))
            out.add("What are today's takings by register?");
        if (prices
                && (plan.includes("FINANCE") || plan.includes("POS") || plan.includes("SALES_PROCUREMENT"))
                && List.of("ADMIN", "FINANCE", "SALES", "PLANNER", "WAREHOUSE").contains(role))
            out.add("What were our sales this month?");
        if (plan.includes("INVENTORY")
                && List.of("ADMIN", "PLANNER", "WAREHOUSE").contains(role))
            out.add("Which items are below their reorder point?");
        if (plan.includes("FINANCE") && List.of("ADMIN", "FINANCE", "SALES").contains(role))
            out.add("Which customers are overdue?");
        if (plan.includes("MANUFACTURING") && ReadAccess.EVERY_ROLE.contains(role))
            out.add("Which production orders are in progress?");
        if (plan.includes("SALES_PROCUREMENT") && ReadAccess.SALES_PAGE.contains(role))
            out.add("Show open sales orders");
        if (plan.includes("INVENTORY") && ReadAccess.EVERY_ROLE.contains(role))
            out.add("Which lots expire in the next 30 days?");
        if (plan.includes("FINANCE") && ReadAccess.PAYABLES_PAGE.contains(role)) out.add("What do we owe suppliers?");
        if (plan.includes("WAREHOUSE")
                && List.of("ADMIN", "PLANNER", "WAREHOUSE").contains(role))
            out.add("How do I transfer stock between warehouses?");
        if (plan.includes("FINANCE") && List.of("ADMIN", "FINANCE").contains(role))
            out.add("How do I close an accounting period?");
        if ("ADMIN".equals(role)) out.add("How do I add a user?");
        out.add("What reports can you build?");
        return List.copyOf(out.subList(0, Math.min(limit, out.size())));
    }

    /**
     * V134: tap-to-ask owner questions in English, Sinhala and Singlish ({@link AssistantPhrases}), for the modules of the
     * plan and the pages the role opens; the bakery questions only when the bake plan has active recipes.
     */
    List<Examples> examples(Actor actor) {
        var plan = entitlements.of(actor.tenant());
        String role = actor.role();
        if ("CASHIER".equals(role)) return List.of();
        boolean prices = FieldAccess.sees(role, FieldAccess.Group.SALES_PRICE);
        boolean bakery = plan.includes("INVENTORY")
                && !s.list("SELECT 1 FROM bake_recipes WHERE tenant_id=? AND active LIMIT 1", actor.tenant())
                        .isEmpty();
        var keys = new ArrayList<String>();
        if (plan.includes("POS") && prices && ReadAccess.allows(role, "/api/pos/reports/summary")) {
            keys.add("example.sales_today");
            keys.add("example.sales_yesterday");
            keys.add("example.cash");
            keys.add("example.top");
        }
        if (bakery && ReadAccess.allows(role, "/api/bakery/plan")) keys.add("example.bake");
        if (bakery && plan.includes("POS") && List.of("ADMIN", "SALES").contains(role)) keys.add("example.cakes");
        if (plan.includes("INVENTORY")
                && List.of("ADMIN", "PLANNER", "WAREHOUSE").contains(role)) keys.add("example.low");
        if (plan.includes("INVENTORY") && ReadAccess.allows(role, "/api/inventory/lots")) keys.add("example.expiring");
        if (plan.includes("INVENTORY") && ReadAccess.allows(role, "/api/waste/report")) keys.add("example.waste");
        if (bakery && ReadAccess.allows(role, "/api/bakery/margins")) keys.add("example.margin");
        if (plan.includes("POS") && ReadAccess.allows(role, "/api/pos/bank-transfers")) keys.add("example.verify");
        if (plan.includes("INVENTORY")
                && ReadAccess.allows(role, "/api/branches/performance")
                && s.one(
                                        "SELECT COUNT(*) AS n FROM branches b WHERE b.tenant_id=? AND in_company(b.company_id) AND b.active",
                                        actor.tenant())
                                .get("n")
                        instanceof Number n
                && n.longValue() > 1) keys.add("example.branches");
        if (plan.includes("POS")
                && prices
                && ReadAccess.allows(role, "/api/wholesale/customers")
                && !s.list(
                                "SELECT 1 FROM wholesale_customers w WHERE w.tenant_id=? AND in_company(w.company_id) LIMIT 1",
                                actor.tenant())
                        .isEmpty()) keys.add("example.wholesale");
        if (keys.isEmpty()) return List.of();
        var out = new ArrayList<Examples>();
        for (var language : List.of(AssistantLanguage.ENGLISH, AssistantLanguage.SINHALA, AssistantLanguage.SINGLISH)) {
            var p = AssistantPhrases.of(language);
            out.add(new Examples(
                    p.tag(),
                    p.t("language.label"),
                    keys.stream().limit(10).map(p::t).toList()));
        }
        return List.copyOf(out);
    }

    @GetMapping("/reports/{id}/pdf")
    ResponseEntity<byte[]> reportPdf(Authentication authentication, @PathVariable String id) {
        Actor actor = Actor.of(authentication);
        if (!enabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Ask ERP is disabled");
        var report = store.get(actor, id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "This report has expired. Ask Ask ERP to generate it again."));
        // The role or plan may have changed since the report was built.
        if (reports.access(actor, report.kind()) != ReportBuilder.Access.ALLOWED)
            throw new AccessDeniedException("Your role cannot perform this action");
        byte[] body = pdf.render(report);
        s.audit(actor, "ASSISTANT_REPORT_EXPORTED", report.kind().name(), report.title() + " · " + report.periodText());
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(report.fileName())
                                .build()
                                .toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    private Answer report(Actor actor, String question) {
        ReportKind kind = ReportKind.match(question);
        switch (reports.access(actor, kind)) {
            case ROLE -> {
                return note(
                        "Your role cannot open the figures for a " + lower(kind.title) + ". " + offer(actor),
                        kind.source,
                        question);
            }
            case MODULE -> {
                return note(
                        "This workspace's plan does not include the module a " + lower(kind.title) + " needs. "
                                + offer(actor),
                        new AssistantEvidence.Source("Workspace overview", "/", null),
                        question);
            }
            case ALLOWED -> {}
        }
        var period = ReportPeriod.parse(question, Store.today());
        if (period == null) {
            return note(
                    "Choose a period that ends on or after it starts, for example “" + kind.title + " for last month”.",
                    kind.source,
                    question);
        }
        var report = reports.build(actor, kind, period);
        var analysis = openRouter.analyze(actor.tenant(), report);
        if (analysis.isPresent())
            report = report.withAnalysis(analysis.get().text(), analysis.get().model());
        store.put(actor, report);
        String summary =
                "Your " + lower(report.title()) + " for " + report.periodText().replaceFirst("^As of", "as of")
                        + " is ready. Download the PDF for the full tables"
                        + (report.findings().isEmpty() ? "." : ", or read the findings below.");
        return new Answer(
                summary,
                report.analysis(),
                report.model(),
                openRouter.canExplainLiveData(actor.tenant()) && analysis.isEmpty(),
                report.generatedAt(),
                report.highlights(),
                report.sources(),
                List.of(),
                null,
                question,
                new ReportCard(
                        report.id(),
                        report.kind().name(),
                        report.title(),
                        report.periodText(),
                        report.findings(),
                        report.tables().stream().map(Report.Table::title).toList(),
                        report.fileName(),
                        report.generatedAt().plus(ReportStore.TTL),
                        reports.irdFiles(actor, report).stream()
                                .map(f -> new ReportFile(
                                        (String) f.get("name"),
                                        (String) f.get("url"),
                                        (String) f.get("file_name"),
                                        ((Number) f.get("rows")).intValue()))
                                .toList()));
    }

    private Answer reportList(Actor actor, String question) {
        var kinds = reports.available(actor);
        var steps = kinds.stream().map(k -> k.title + " — " + k.contents + ".").toList();
        String summary = kinds.isEmpty()
                ? "Your role has no report areas in this workspace yet. A business overview is still available."
                : "I can build these reports from your ERP data, with findings and a PDF to download. Name one and a "
                        + "period, for example “Tax report for last quarter” or “Sales report for November 2026”.";
        return new Answer(
                summary,
                null,
                null,
                false,
                null,
                List.of(),
                List.of(new AssistantEvidence.Source("Workspace overview", "/", null)),
                steps,
                null,
                question);
    }

    private String offer(Actor actor) {
        var kinds = reports.available(actor);
        if (kinds.isEmpty()) return "You can still ask for a business overview report.";
        return "Reports you can run: "
                + String.join(", ", kinds.stream().map(k -> lower(k.title)).toList())
                + ", or a business overview.";
    }

    private static Answer note(String text, AssistantEvidence.Source source, String question) {
        return new Answer(
                text,
                null,
                null,
                false,
                null,
                List.of(),
                source == null ? List.of() : List.of(source),
                List.of(),
                null,
                question);
    }

    private static String lower(String title) {
        return title.substring(0, 1).toLowerCase(Locale.ROOT) + title.substring(1);
    }

    /**
     * "And last month?" after a report request asks for the same report again for another period. Null when the
     * question is not such a follow-up.
     */
    static String reportFollowUp(String question, String contextQuestion) {
        if (contextQuestion == null || contextQuestion.isBlank() || question.length() > 80) return null;
        if (!ReportKind.requested(contextQuestion) || ReportKind.requested(question)) return null;
        if (!ReportPeriod.mentions(question)) return null;
        var area = ReportKind.find(question);
        if (area.isPresent()) return null;
        String period = FOLLOW_UP_LEAD.matcher(question).replaceFirst("").replaceAll("[?.!]+$", "");
        return ReportKind.match(contextQuestion).title + " for " + period;
    }
}
