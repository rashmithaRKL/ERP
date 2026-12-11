package lk.dexlanka.erp.jobs;

/** A registered server-side job. Only trusted application code supplies handlers. */
public interface BackgroundJobHandler {
    String kind();

    /** Database changes share the job transaction. External effects require their own idempotency keyed by job ID. */
    void run(BackgroundJob job);
}
