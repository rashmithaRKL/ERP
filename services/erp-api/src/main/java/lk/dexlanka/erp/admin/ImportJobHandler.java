package lk.dexlanka.erp.admin;

import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;
import org.springframework.stereotype.Component;

/** V105: runs one chunk of a background import ({@link ImportJobService#processChunk}) in the job's transaction. */
@Component
class ImportJobHandler implements BackgroundJobHandler {
    private final ImportJobService jobs;

    ImportJobHandler(ImportJobService jobs) {
        this.jobs = jobs;
    }

    @Override
    public String kind() {
        return ImportJobService.JOB_KIND;
    }

    @Override
    public void run(BackgroundJob job) {
        jobs.processChunk(job.tenantId(), job.payload().path("importJobId").asText());
    }
}
