package lk.dexlanka.erp.assistant;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The requested OpenRouter models, grouped by the API operation that can use them. The chat pool is ordered for answer
 * quality: general instruction models first, very small and special-purpose models last. Only free models are used
 * unless the owner approves paid ones ({@code app.assistant.paid-models-approved}).
 */
final class OpenRouterModels {
    static final String DEFAULT = "~recursive/flint-latest:free";
    static final String FREE_ROUTER = "openrouter/free";
    /** The default model for phrasing figures: the largest general instruction model of the free pool. */
    static final String ACCURATE = "google/gemma-4-31b-it:free";

    private static final Pattern FREE_VARIANT = Pattern.compile("[~a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+:free");
    private static final Pattern ANY_MODEL = Pattern.compile("[~a-zA-Z0-9_.-]+/[a-zA-Z0-9_.:-]+");
    private static final List<String> CHAT = List.of(
            DEFAULT,
            "google/gemma-4-31b-it:free",
            "nvidia/nemotron-3.5-lightning:free",
            "nvidia/nemotron-3-ultra-550b-a55b:free",
            "nvidia/nemotron-3.5-super-vl:free",
            "google/gemma-4-26b-a4b-it:free",
            "baidu/ernie-5.5-flash-preview:free",
            "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
            "recursive/flint-v1.1:free",
            "particle-ai/particle-1:free",
            "liquid/lfm-3-1.7b:free",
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

    /**
     * The configured pool ({@code app.assistant.models}, comma-separated, in order), or the default pool after
     * {@code preferred} when none is configured. Models that are not free are dropped unless {@code paidApproved}.
     */
    static List<String> chatPool(String configured, String preferred, boolean paidApproved) {
        if (configured == null || configured.isBlank()) {
            if (paidApproved
                    && !canPin(preferred)
                    && ANY_MODEL.matcher(preferred).matches()) {
                var ordered = new LinkedHashSet<String>();
                ordered.add(preferred);
                ordered.addAll(chatPool(DEFAULT));
                return List.copyOf(ordered);
            }
            return chatPool(preferred);
        }
        var ordered = new LinkedHashSet<String>();
        for (String raw : configured.split(",")) {
            String id = raw.strip();
            if (id.isEmpty()) continue;
            if (canPin(id) || (paidApproved && ANY_MODEL.matcher(id).matches() && !specialised(id))) ordered.add(id);
        }
        return List.copyOf(ordered);
    }

    /** Whether the model is free (a {@code :free} variant or the free router). */
    static boolean free(String id) {
        return FREE_ROUTER.equals(id) || id.endsWith(":free") || CHAT.contains(id);
    }

    /** {@code id} when it may answer (free, or paid and approved), else null. */
    static String usable(String id, boolean paidApproved) {
        if (id == null || id.isBlank()) return null;
        String m = id.strip();
        if (canPin(m)) return m;
        return paidApproved && ANY_MODEL.matcher(m).matches() && !specialised(m) ? m : null;
    }

    private static boolean specialised(String id) {
        return TRANSCRIPTION.contains(id)
                || SPEECH.contains(id)
                || EMBEDDINGS.contains(id)
                || RERANK.contains(id)
                || DECISIONS.contains(id);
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
