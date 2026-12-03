package lk.dexlanka.erp.backup;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs the PostgreSQL client programs for the server tool (V35). The password goes to the child process only, in its
 * environment ({@code PGPASSWORD}), never on a command line; standard error goes to a temporary file so a chatty program
 * can never block on a full pipe.
 */
final class PgProcess {
    private PgProcess() {}

    /** Starts a program whose standard output the caller reads (pg_dump). */
    static Process start(List<String> command, ServerConfig.Login login, String application, Path stderr)
            throws IOException {
        var pb = new ProcessBuilder(command)
                .redirectInput(ProcessBuilder.Redirect.from(nullDevice()))
                .redirectError(ProcessBuilder.Redirect.to(stderr.toFile()));
        environment(pb, login, application);
        return pb.start();
    }

    /** Starts a program that the caller feeds on standard input (pg_restore); its standard output is discarded. */
    static Process startWithInput(List<String> command, ServerConfig.Login login, String application, Path stderr)
            throws IOException {
        var pb = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.to(stderr.toFile()));
        environment(pb, login, application);
        return pb.start();
    }

    /**
     * {@code pg_restore --list} reading an archive from standard input (no database connection); the listing goes to
     * {@code listing} (a file, so a long table of contents can never block the writer).
     */
    static Process startListing(Path pgRestore, Path listing) throws IOException {
        return new ProcessBuilder(pgRestore.toString(), "--list")
                .redirectOutput(ProcessBuilder.Redirect.to(listing.toFile()))
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    private static void environment(ProcessBuilder pb, ServerConfig.Login login, String application) {
        var env = pb.environment();
        env.put("PGPASSWORD", login.password());
        env.put("PGAPPNAME", application);
        env.put("PGCONNECT_TIMEOUT", "15");
        env.remove("PGPASSFILE");
    }

    static int waitFor(Process process, Duration timeout) {
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new BackupException(
                        "A PostgreSQL program did not finish within " + timeout.toMinutes() + " minutes");
            }
            return process.exitValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new BackupException("Interrupted while waiting for a PostgreSQL program");
        }
    }

    /** The last lines of a program's error output (at most 600 characters, one line). */
    static String tail(Path stderr) {
        try {
            if (!Files.exists(stderr)) return "";
            String text = Files.readString(stderr, StandardCharsets.UTF_8).strip();
            text = text.replaceAll("\\s+", " ");
            return text.length() > 600 ? "…" + text.substring(text.length() - 600) : text;
        } catch (IOException e) {
            return "";
        }
    }

    static int countLines(InputStream in) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            int n = 0;
            while (reader.readLine() != null) n++;
            return n;
        }
    }

    private static java.io.File nullDevice() {
        return new java.io.File(System.getProperty("os.name", "").toLowerCase().contains("win") ? "NUL" : "/dev/null");
    }

    /**
     * Passes bytes on until the receiver stops reading (for {@code pg_restore --list}, which exits after the table of
     * contents); afterwards it silently drops the rest, so decryption still authenticates the whole file.
     */
    static final class ForgivingOutput extends OutputStream {
        private final OutputStream target;
        private boolean broken;

        ForgivingOutput(OutputStream target) {
            this.target = target;
        }

        @Override
        public void write(int b) {
            if (broken) return;
            try {
                target.write(b);
            } catch (IOException e) {
                broken = true;
            }
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if (broken) return;
            try {
                target.write(b, off, len);
            } catch (IOException e) {
                broken = true;
            }
        }

        @Override
        public void close() {
            try {
                target.close();
            } catch (IOException ignored) {
                // the receiver already closed its end
            }
        }
    }
}
