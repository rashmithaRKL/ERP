package lk.dexlanka.erp.outbox;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;

/** A trusted, server-registered consumer with a stable key and an explicit set of event types. */
public abstract class OutboxConsumer implements BackgroundJobHandler {
    private static final Pattern KEY = Pattern.compile("[A-Z][A-Z0-9_]{0,72}");

    private final OutboxDeliveryService deliveries;
    private final String key;
    private final List<String> eventTypes;

    protected OutboxConsumer(OutboxDeliveryService deliveries, String key, Set<String> eventTypes) {
        if (key == null || !KEY.matcher(key).matches())
            throw new IllegalArgumentException("Invalid outbox consumer key");
        if (eventTypes == null || eventTypes.isEmpty() || eventTypes.stream().anyMatch(t -> t == null || t.isBlank()))
            throw new IllegalArgumentException("An outbox consumer must subscribe to named event types");
        this.deliveries = deliveries;
        this.key = key;
        this.eventTypes = eventTypes.stream().sorted().toList();
    }

    final String key() {
        return key;
    }

    final List<String> eventTypes() {
        return eventTypes;
    }

    @Override
    public final String kind() {
        return "OUTBOX_" + key;
    }

    @Override
    public final void run(BackgroundJob job) {
        deliveries.deliver(this, job);
    }

    /** Join the worker transaction for local writes. Deduplicate any external delivery with the event ID. */
    protected abstract void receive(OutboxEvent event);
}
