package lk.dexlanka.erp.notifications;

import java.util.function.BooleanSupplier;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.jobs.BackgroundJobTestWorker;
import lk.dexlanka.erp.outbox.OutboxConsumer;
import lk.dexlanka.erp.outbox.OutboxDeliveryService;
import lk.dexlanka.erp.outbox.OutboxEvent;
import lk.dexlanka.erp.outbox.OutboxTestRelay;
import lk.dexlanka.erp.platform.TenantContext;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Test access to the notifications centre's package-private parts, for tests in other packages. */
public final class NotificationTestSupport {
    private NotificationTestSupport() {}

    /** The NOTIFICATIONS outbox consumer, registered (its first relay) so events from now on are captured. */
    public static OutboxConsumer register(ApplicationContext context) {
        var consumer = context.getBean(NotificationOutboxConsumer.class);
        OutboxTestRelay.relay(context.getBean(OutboxDeliveryService.class), consumer);
        return consumer;
    }

    /**
     * Relays and runs the consumer's and the send job's work (the scheduled workers may take some of it) until
     * {@code done} or 60 seconds pass.
     */
    public static boolean deliver(ApplicationContext context, BooleanSupplier done) throws InterruptedException {
        return deliver(context, context.getBean(NotificationOutboxConsumer.class), done);
    }

    /** V128: the owner's STOCK_EXPIRING consumer, registered (its first relay) so events from now on are captured. */
    public static OutboxConsumer registerStockExpiry(ApplicationContext context) {
        var consumer = context.getBean(NotificationStockExpiryConsumer.class);
        OutboxTestRelay.relay(context.getBean(OutboxDeliveryService.class), consumer);
        return consumer;
    }

    /** V128: {@link #deliver} through the STOCK_EXPIRING consumer. */
    public static boolean deliverStockExpiry(ApplicationContext context, BooleanSupplier done)
            throws InterruptedException {
        return deliver(context, context.getBean(NotificationStockExpiryConsumer.class), done);
    }

    private static boolean deliver(ApplicationContext context, OutboxConsumer consumer, BooleanSupplier done)
            throws InterruptedException {
        var deliveries = context.getBean(OutboxDeliveryService.class);
        var jobs = context.getBean(BackgroundJobQueue.class);
        BackgroundJobHandler send = context.getBean(NotificationSendJob.class);
        long until = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < until) {
            OutboxTestRelay.relay(deliveries, consumer);
            BackgroundJobTestWorker.poll(jobs, consumer, send);
            if (done.getAsBoolean()) return true;
            Thread.sleep(100);
        }
        return done.getAsBoolean();
    }

    /** Hands an event to the hooks again, as a second delivery would, in its workspace and a transaction. */
    public static void replay(ApplicationContext context, OutboxEvent event) {
        var hooks = context.getBean(NotificationHooks.class);
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        TenantContext.run(event.tenantId(), () -> tx.executeWithoutResult(status -> hooks.handle(event)));
    }

    /** An amount as the templates show it ({@code 1,250.00}). */
    public static String money(java.math.BigDecimal amount) {
        return NotificationHooks.money(amount);
    }

    /** Runs the Choice Of Collection notifications demo seed as a demo start would ({@code app.demo=true}). */
    public static void runDemoSeed(ApplicationContext context) {
        new NotificationDemoSeed(
                        context.getBean(lk.dexlanka.erp.platform.Store.class),
                        true,
                        context.getBean(lk.dexlanka.erp.platform.WorkspaceLookup.class),
                        context.getBean(NotificationChannels.class),
                        context.getBean(NotificationService.class),
                        context.getBean(NotificationQueue.class),
                        context.getBean(NotificationSendJob.class),
                        context.getBean(NotificationDailyJob.class),
                        context.getBean(PlatformTransactionManager.class))
                .run(null);
    }

    /** Sends a queued message now, in its workspace and a transaction. */
    public static void send(ApplicationContext context, String tenant, String messageId) {
        var job = context.getBean(NotificationSendJob.class);
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        TenantContext.run(tenant, () -> tx.executeWithoutResult(status -> job.send(tenant, messageId)));
    }
}
