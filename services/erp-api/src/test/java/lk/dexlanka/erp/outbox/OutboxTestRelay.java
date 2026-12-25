package lk.dexlanka.erp.outbox;

/** Runs one relay pass of a consumer in integration tests (registers it on the first call). */
public final class OutboxTestRelay {
    private OutboxTestRelay() {}

    public static int relay(OutboxDeliveryService deliveries, OutboxConsumer consumer) {
        return deliveries.relay(consumer);
    }
}
