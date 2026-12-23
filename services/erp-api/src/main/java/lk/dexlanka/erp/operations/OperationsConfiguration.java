package lk.dexlanka.erp.operations;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** MB-14a production operations: binds {@code app.operations.*} ({@link OperationsSettings}). */
@Configuration
@EnableConfigurationProperties(OperationsSettings.class)
class OperationsConfiguration {}
