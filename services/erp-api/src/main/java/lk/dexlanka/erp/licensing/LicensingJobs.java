package lk.dexlanka.erp.licensing;

import lk.dexlanka.erp.demo.DemoSeed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Licensing background work: at startup, the enforced user limits follow {@code app.licensing.enforce}; every five
 * minutes the latest trusted time advances, licence state changes and clock rollbacks are audited, and due online
 * checks run. Failures are logged and never affect requests.
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(LicensingSettings.class)
// The V36 slot of the runner order (DemoSeed.ORDER + 10 x version): after the bootstrap seed and the Phase 1-5 seeds.
@Order(DemoSeed.ORDER + 360)
class LicensingJobs implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(LicensingJobs.class);

    private final LicenceService licences;
    private final OnlineValidator online;

    LicensingJobs(LicenceService licences, OnlineValidator online) {
        this.licences = licences;
        this.online = online;
    }

    @Override
    public void run(ApplicationArguments args) {
        var settings = licences.settings();
        if (!settings.enforce())
            log.warn("Licence enforcement is OFF (app.licensing.enforce=false): use only for demonstrations");
        if (settings.trustDevKeys())
            log.warn("Development licence keys are trusted (app.licensing.trust-dev-keys=true): never in production");
        licences.syncUserLimits();
        try {
            licences.tickAll(); // no online check here: startup never waits for the network
        } catch (RuntimeException e) {
            log.warn("Licence bookkeeping failed: {}", e.getMessage());
        }
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT5M")
    void tick() {
        try {
            licences.tickAll();
            online.runDue();
        } catch (RuntimeException e) {
            log.warn("Licence bookkeeping failed: {}", e.getMessage());
        }
    }
}
