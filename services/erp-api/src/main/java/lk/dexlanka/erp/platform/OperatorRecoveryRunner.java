package lk.dexlanka.erp.platform;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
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
 * --server.port=0}; {@code scripts/operator-recovery.sh} does both). It recovers the operator, hands over the one-time
 * link, and ends the process. A web request cannot reach it.
 *
 * <p>Security review 22 December 2026 (M2): the link never goes through the logger. With {@code
 * app.operator.recovery.link-file} it is written only to that new file, readable by its owner alone, and the console
 * shows the file's path; otherwise it is printed on standard output, which the script keeps out of Docker's logs (the
 * one-off container runs with the {@code none} log driver, {@code infrastructure/docker/compose.recovery.yaml}). Do not
 * redirect the output of a manual run to a file or a log collector.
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
    private final String linkFile;

    OperatorRecoveryRunner(
            OperatorRecovery recovery,
            ConfigurableApplicationContext context,
            @Value("${server.address:}") String bindAddress,
            @Value("${app.operator.recovery.email:}") String email,
            @Value("${app.operator.recovery.name:}") String name,
            @Value("${app.operator.recovery.link-file:}") String linkFile) {
        this.recovery = recovery;
        this.context = context;
        this.bindAddress = bindAddress;
        this.email = email;
        this.name = name;
        this.linkFile = linkFile;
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
            if (!linkFile.isBlank() && Files.exists(Path.of(linkFile)))
                throw new IllegalStateException("app.operator.recovery.link-file already exists; give a new path");
            var result = recovery.recover(email, name);
            log.warn("OPERATOR_RECOVERED: the platform operator was reset on the server; see the platform audit");
            String line = "<your web address>" + result.link().path();
            System.out.println();
            System.out.println("Platform operator recovered: " + result.email());
            if (linkFile.isBlank()) {
                System.out.println(
                        "Open this link on the operator's own device within 30 minutes to set a new password:");
                System.out.println("  " + line);
            } else {
                write(Path.of(linkFile), line + System.lineSeparator());
                System.out.println("The link (30 minutes, works once) is in " + linkFile
                        + ", readable only by its owner. Open it on the operator's own device, then delete the file.");
            }
            System.out.println("Then sign in and set up two-step sign-in again.");
            System.out.println();
            code = 0;
        } catch (IOException e) {
            log.error("Operator recovery could not write the link file: {}", e.getMessage());
            code = 1;
        } catch (RuntimeException e) {
            log.error("Operator recovery failed: {}", e.getMessage());
            code = 1;
        }
        exit(code);
    }

    /** A new file only its owner can read (POSIX), holding {@code text}. */
    static void write(Path file, String text) throws IOException {
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix"))
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        else Files.createFile(file);
        Files.writeString(file, text, StandardCharsets.UTF_8);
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
