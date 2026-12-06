package lk.dexlanka.erp.assistant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/assistant")
class AssistantController {
    private final AssistantEvidence evidence;
    private final OpenRouterAssistant openRouter;
    private final boolean enabled;

    AssistantController(
            AssistantEvidence evidence,
            OpenRouterAssistant openRouter,
            @Value("${app.assistant.enabled:true}") boolean enabled) {
        this.evidence = evidence;
        this.openRouter = openRouter;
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
            String contextQuestion) {}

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
        String question = AssistantEvidence.resolve(ask.question().strip(), ask.contextQuestion());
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
}
