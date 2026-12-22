package lk.dexlanka.erp.assistant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import lk.dexlanka.erp.platform.Actor;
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
    private final AssistantEvidence evidence;
    private final OpenRouterAssistant openRouter;
    private final ReportBuilder reports;
    private final ReportStore store;
    private final AskRateLimit asks;
    private final ReportPdf pdf;
    private final Store s;
    private final boolean enabled;

    AssistantController(
            AssistantEvidence evidence,
            OpenRouterAssistant openRouter,
            ReportBuilder reports,
            ReportStore store,
            AskRateLimit asks,
            ReportPdf pdf,
            Store s,
            @Value("${app.assistant.enabled:true}") boolean enabled) {
        this.evidence = evidence;
        this.openRouter = openRouter;
        this.reports = reports;
        this.store = store;
        this.asks = asks;
        this.pdf = pdf;
        this.s = s;
        this.enabled = enabled;
    }

    record Settings(boolean enabled, boolean openRouter, boolean liveExplanations) {}

    record Ask(
            @NotBlank @Size(max = 500) String question,
            @Size(max = 100) String page,
            @Size(max = 500) String contextQuestion) {}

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
            ReportCard report) {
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
                enabled, enabled && openRouter.configured(), enabled && openRouter.canExplainLiveData(actor.tenant()));
    }

    @PostMapping("/ask")
    Answer ask(Authentication authentication, @Valid @RequestBody Ask ask) {
        Actor actor = Actor.of(authentication);
        if (!enabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Ask ERP is disabled");
        asks.admit(actor);
        String question = reportFollowUp(ask.question().strip(), ask.contextQuestion());
        if (question == null)
            question = AssistantEvidence.resolve(ask.question().strip(), ask.contextQuestion());
        if (!ORDER.matcher(question).find()) {
            if (LIST_REPORTS.matcher(question.toLowerCase(Locale.ROOT)).find()) return reportList(actor, question);
            if (ReportKind.requested(question)) return report(actor, question);
        }
        var result = evidence.find(actor, question, ask.page());
        boolean eligible = result.explainable()
                && (result.live() ? openRouter.canExplainLiveData(actor.tenant()) : openRouter.configured());
        var explanation =
                eligible ? openRouter.explain(question, result) : Optional.<OpenRouterAssistant.Explanation>empty();
        return new Answer(
                result.summary(),
                explanation.map(OpenRouterAssistant.Explanation::text).orElse(null),
                explanation.map(OpenRouterAssistant.Explanation::model).orElse(null),
                eligible && explanation.isEmpty(),
                result.live() ? Instant.now() : null,
                result.facts(),
                result.sources(),
                result.steps(),
                result.action(),
                question);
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
        return new Answer(text, null, null, false, null, List.of(), List.of(source), List.of(), null, question);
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
