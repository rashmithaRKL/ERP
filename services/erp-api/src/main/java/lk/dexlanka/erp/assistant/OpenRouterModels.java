package lk.dexlanka.erp.assistant;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** The requested OpenRouter models, grouped by the API operation that can use them. */
final class OpenRouterModels {
    static final String DEFAULT = "~recursive/flint-latest:free";
    static final String FREE_ROUTER = "openrouter/free";
    private static final Pattern FREE_VARIANT = Pattern.compile("[~a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+:free");
    private static final List<String> CHAT = List.of(
            DEFAULT,
            "google/gemma-4-31b-it:free",
            "nvidia/nemotron-3.5-lightning:free",
            "liquid/lfm-3-1.7b:free",
            "baidu/ernie-5.5-flash-preview:free",
            "particle-ai/particle-1:free",
            "google/gemma-4-26b-a4b-it:free",
            "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
            "nvidia/nemotron-3.5-super-vl:free",
            "nvidia/nemotron-3-ultra-550b-a55b:free",
            "recursive/flint-v1.1:free",
            "scaledown/toolcall:free",
            "stealth/tinsel-alpha");
    private static final Set<String> TRANSCRIPTION = Set.of("fish-audio/transcribe-2-pro:free");
    private static final Set<String> SPEECH =
            Set.of("fish-audio/s3-pro:free", "fish-audio/s2.1-pro-free:free", "heygen/heygen-voice-1-turbo:free");
    private static final Set<String> EMBEDDINGS = Set.of(
            "nvidia/nemotron-3.5-embed-1b:free",
            "nvidia/nemotron-3.5-embed-8b:free",
            "nvidia/nemotron-3-embed-1b:free");
    private static final Set<String> RERANK = Set.of("nvidia/nemotron-3.5-rerank-8b:free");
    private static final Set<String> DECISIONS = Set.of(
            "antdigital/lingdt-decision-fast-1.0:free",
            "perplexity/pplx-decider-flash-v1.3:free",
            "perplexity/pplx-decider-v1.3:free",
            "~perplexity/pplx-decider-flash-latest:free",
            "~perplexity/pplx-decider-latest:free",
            "respan/span-01-lite",
            "respan/span-01-lite:free");

    private OpenRouterModels() {}

    static List<String> chatPool(String preferred) {
        if (!canPin(preferred)) return List.of();
        var ordered = new LinkedHashSet<String>();
        ordered.add(preferred);
        ordered.addAll(CHAT);
        ordered.add(FREE_ROUTER);
        return List.copyOf(ordered);
    }

    private static boolean canPin(String id) {
        if (CHAT.contains(id) || FREE_ROUTER.equals(id)) return true;
        return FREE_VARIANT.matcher(id).matches()
                && !TRANSCRIPTION.contains(id)
                && !SPEECH.contains(id)
                && !EMBEDDINGS.contains(id)
                && !RERANK.contains(id)
                && !DECISIONS.contains(id);
    }
}
