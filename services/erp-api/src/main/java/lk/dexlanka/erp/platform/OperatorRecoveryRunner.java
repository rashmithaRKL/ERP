package lk.dexlanka.erp.platform;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * V114 (MB-0i): the break-glass command ({@link OperatorRecovery}). Exists only in a process started with {@code
 * --app.operator.recovery.enabled=true}, which must listen on a loopback address ({@code --server.address=127.0.0.1
 * --server.port=0}; {@code scripts/operator-recovery.sh} does both). It recovers the operator, prints the one-time
 * link to the console (never to the log), and ends the process. A web request cannot reach it.
 */
@Component
@ConditionalOnProperty(name = "app.operator.recovery.enabled", havingValue = "true")
@Order(Ordered.LOWEST_PRECEDENCE)
class OperatorRecoveryRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(OperatorRecoveryRunner.class);

    private final OperatorRecovery recovery;
    private final ConfigurableApplicationContext context;
    private final String bindAddress;
    private final String email;
    private final String name;

    OperatorRecoveryRunner(
            OperatorRecovery recovery,
            ConfigurableApplicationContext context,
            @Value("${server.address:}") String bindAddress,
            @Value("${app.operator.recovery.email:}") String email,
            @Value("${app.operator.recovery.name:}") String name) {
        this.recovery = recovery;
        this.context = context;
        this.bindAddress = bindAddress;
        this.email = email;
        this.name = name;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!loopback(bindAddress)) {
            log.error(
                    "Operator recovery refused: run it with --server.address=127.0.0.1 (scripts/operator-recovery.sh)");
            exit(2);
            return;
        }
        int code;
        try {
            var result = recovery.recover(email, name);
            log.warn("OPERATOR_RECOVERED: the platform operator was reset on the server; see the platform audit");
            System.out.println();
            System.out.println("Platform operator recovered: " + result.email());
            System.out.println("Open this link on the operator's own device within 30 minutes to set a new password:");
            System.out.println("  <your web address>" + result.link().path());
            System.out.println("Then sign in and set up two-step sign-in again. The link works once.");
            System.out.println();
            code = 0;
        } catch (RuntimeException e) {
            log.error("Operator recovery failed: {}", e.getMessage());
            code = 1;
        }
        exit(code);
    }

    private void exit(int code) {
        System.exit(SpringApplication.exit(context, () -> code));
    }

    static boolean loopback(String address) {
        if (address == null || address.isBlank()) return false;
        try {
            return InetAddress.getByName(address.strip()).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
