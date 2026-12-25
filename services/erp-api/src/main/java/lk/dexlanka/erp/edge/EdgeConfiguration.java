package lk.dexlanka.erp.edge;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import lk.dexlanka.erp.operations.BuildVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * V126 shop-server mode ({@code app.edge.enabled=true}; off everywhere else). Run with {@code app.web.enabled=true} so
 * the shop server also serves the web app to the tills. {@code docs/deployment/SHOP_SERVER.md}.
 */
@Configuration
@ConditionalOnProperty(name = "app.edge.enabled", havingValue = "true")
class EdgeConfiguration {
    @Bean
    EdgeSettings edgeSettings(
            @Value("${app.edge.cloud-url:}") String cloud,
            @Value("${app.edge.pairing-token:}") String pairingCode,
            @Value("${app.edge.data-dir:}") String dataDir,
            BuildVersion build) {
        if (cloud.isBlank()) throw new IllegalStateException("Shop-server mode needs app.edge.cloud-url");
        if (dataDir.isBlank()) throw new IllegalStateException("Shop-server mode needs app.edge.data-dir");
        return new EdgeSettings(URI.create(cloud.strip()), pairingCode, Path.of(dataDir.strip()), build.version());
    }

    @Bean
    HttpClient edgeHttpClient() {
        return HttpCloudLink.client();
    }

    @Bean
    CloudLink cloudLink(EdgeSettings settings, HttpClient edgeHttpClient, ObjectMapper json) {
        return new HttpCloudLink(settings, edgeHttpClient, json);
    }

    @Bean
    EdgeService edgeService(
            EdgeSettings settings,
            CloudLink cloud,
            JdbcTemplate db,
            ObjectMapper json,
            PlatformTransactionManager transactions) {
        return new EdgeService(settings, cloud, db, json, transactions);
    }

    @Bean
    FilterRegistrationBean<EdgeGatewayFilter> edgeGateway(
            EdgeService edge, EdgeSettings settings, HttpClient edgeHttpClient, JdbcTemplate db, ObjectMapper json) {
        var registration =
                new FilterRegistrationBean<>(new EdgeGatewayFilter(edge, settings, edgeHttpClient, db, json));
        registration.addUrlPatterns("/api/*", "/edge/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }

    @Bean
    EdgeTicker edgeTicker(EdgeService edge) {
        return new EdgeTicker(edge);
    }

    /**
     * Every 10 seconds: pair (until paired), heartbeat (every 30 seconds online, every tick while the cloud is
     * unreachable, so the shop is back online within seconds), packs and blocks (every 5 minutes and after an outage),
     * forwarding while sales wait, and a backup file of the queue every 15 minutes while it is not empty.
     */
    static final class EdgeTicker {
        private static final Logger log = LoggerFactory.getLogger(EdgeTicker.class);
        private final EdgeService edge;
        private long lastBeat;
        private long lastPacks;
        private long lastBackup;
        private boolean wasOnline;

        EdgeTicker(EdgeService edge) {
            this.edge = edge;
        }

        @Scheduled(initialDelayString = "PT5S", fixedDelayString = "${app.edge.tick:PT10S}")
        void tick() {
            try {
                if (!edge.pair()) return;
                long now = System.currentTimeMillis();
                if (!edge.online() || now - lastBeat >= 30_000) {
                    edge.heartbeat();
                    lastBeat = now;
                }
                boolean online = edge.online();
                if (online && (!wasOnline || now - lastPacks >= 300_000)) {
                    edge.refreshPacks();
                    lastPacks = now;
                }
                if (online) edge.forward(Duration.ofSeconds(60));
                wasOnline = online;
                if (now - lastBackup >= 900_000) {
                    edge.writeBackup();
                    lastBackup = now;
                }
            } catch (RuntimeException e) {
                log.warn("Shop server tick failed: {}", e.getClass().getSimpleName());
            }
        }
    }
}
