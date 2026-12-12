package lk.dexlanka.erp.jobs;

import java.util.List;

/** Runs one worker poll in integration tests without scheduling production work. */
public final class BackgroundJobTestWorker {
    private BackgroundJobTestWorker() {}

    public static void poll(BackgroundJobQueue jobs, BackgroundJobHandler... handlers) {
        new BackgroundJobRunner(jobs, List.of(handlers)).poll();
    }
}
