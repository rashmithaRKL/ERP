package lk.dexlanka.erp.pos;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Attempt limiting for supervisor PINs (V84), like the two-step sign-in limit: at most {@value #MAX_FAILURES} wrong PINs
 * per approver within {@value #WINDOW_MINUTES} minutes; further attempts (even with the right PIN) are refused with HTTP
 * 429 until the oldest failure leaves the window. A correct PIN clears the approver's failures. Kept in memory per
 * process (a restart clears it), like the sign-in limits.
 */
@Component
class PinAttempts {
    static final int MAX_FAILURES = 5;
    static final long WINDOW_MINUTES = 15;
    private static final long WINDOW_MILLIS = WINDOW_MINUTES * 60_000;

    private final Map<String, ArrayDeque<Long>> failures = new ConcurrentHashMap<>();
    private LongSupplier clock = System::currentTimeMillis;

    /** 429 while the approver has {@link #MAX_FAILURES} failed attempts inside the window. */
    void check(String approver) {
        long now = clock.getAsLong();
        synchronized (failures) {
            var times = failures.get(approver);
            if (times == null) return;
            while (!times.isEmpty() && times.getFirst() <= now - WINDOW_MILLIS) times.removeFirst();
            if (times.isEmpty()) {
                failures.remove(approver);
                return;
            }
            if (times.size() >= MAX_FAILURES) {
                long minutes = Math.max(1, (times.getFirst() + WINDOW_MILLIS - now + 59_999) / 60_000);
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Too many incorrect supervisor PINs for this approver. Try again in " + minutes
                                + (minutes == 1 ? " minute." : " minutes."));
            }
        }
    }

    void failed(String approver) {
        long now = clock.getAsLong();
        synchronized (failures) {
            failures.entrySet()
                    .removeIf(e -> e.getValue().isEmpty() || e.getValue().getLast() <= now - WINDOW_MILLIS);
            failures.computeIfAbsent(approver, k -> new ArrayDeque<>()).add(now);
        }
    }

    void succeeded(String approver) {
        synchronized (failures) {
            failures.remove(approver);
        }
    }

    /** Tests only: a controllable clock ({@code null} restores the system clock). */
    void clock(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }
}
