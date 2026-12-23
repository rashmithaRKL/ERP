package lk.dexlanka.erp.assistant;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Security hardening review, 22 December 2026 (L5): at most {@code app.assistant.max-asks-per-minute} (30) questions per
 * user per minute to {@code POST /api/assistant/ask} (per process, in memory). Each question runs ERP reads and may
 * call the AI provider, so a script cannot spend the workspace's provider quota or the database's time. Over the limit
 * the answer is 429 with {@code Retry-After}; a refused question is not counted. The table is bounded: at most
 * {@value #MAX_USERS} users, idle ones are dropped, and while it is full of active users a new user waits a minute.
 */
@Component
class AskRateLimit {
    static final int MAX_USERS = 10_000;
    static final String TOO_MANY = "You are asking Ask ERP too quickly. Try again in a minute.";
    private static final long WINDOW_MILLIS = 60_000;

    private final Map<String, ArrayDeque<Long>> asks = new HashMap<>();
    private final int perMinute;
    private LongSupplier clock = System::currentTimeMillis;

    AskRateLimit(@Value("${app.assistant.max-asks-per-minute:30}") int perMinute) {
        if (perMinute < 1) throw new IllegalStateException("app.assistant.max-asks-per-minute must be positive");
        this.perMinute = perMinute;
    }

    /** Counts a question by {@code actor}, or refuses it with 429 when they already asked their limit this minute. */
    void admit(Actor actor) {
        long wait = admit(actor.tenant() + "/" + actor.id());
        if (wait > 0) throw new TooManyAsks(Math.max(1, (wait + 999) / 1000));
    }

    /** 0 when the question is let in (and counted); otherwise the milliseconds until the user may ask again. */
    synchronized long admit(String user) {
        long now = clock.getAsLong();
        var times = asks.get(user);
        if (times == null) {
            if (asks.size() >= MAX_USERS)
                asks.values().removeIf(t -> t.isEmpty() || t.getLast() <= now - WINDOW_MILLIS);
            if (asks.size() >= MAX_USERS) return WINDOW_MILLIS;
            times = new ArrayDeque<>();
            asks.put(user, times);
        }
        while (!times.isEmpty() && times.getFirst() <= now - WINDOW_MILLIS) times.removeFirst();
        if (times.size() >= perMinute) return times.getFirst() + WINDOW_MILLIS - now;
        times.addLast(now);
        return 0;
    }

    synchronized int users() {
        return asks.size();
    }

    /** Tests only: a controllable clock ({@code null} restores the system clock). */
    void clock(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    static final class TooManyAsks extends ResponseStatusException {
        private final long retryAfterSeconds;

        TooManyAsks(long retryAfterSeconds) {
            super(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY);
            this.retryAfterSeconds = retryAfterSeconds;
        }

        @Override
        public HttpHeaders getHeaders() {
            var headers = new HttpHeaders();
            headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
            return headers;
        }
    }
}
