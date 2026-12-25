package lk.dexlanka.erp.notifications;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import lk.dexlanka.erp.notifications.Senders.DeliveryFailure;
import lk.dexlanka.erp.notifications.Senders.Email;
import lk.dexlanka.erp.notifications.Senders.Sent;

/**
 * MB-20a: plain-text e-mail over SMTP with the JDK only (no mail library): implicit TLS ({@code ssl}, port 465),
 * STARTTLS ({@code starttls}, port 587) or none (a relay on the same computer). The server certificate and host name
 * are verified. AUTH PLAIN is used only over TLS, or to a loopback relay. 4xx replies and network errors are retried;
 * 5xx replies fail the message. The password and the message text never appear in a failure.
 */
final class SmtpEmailSender implements Senders.EmailSender {
    record Config(
            String host, int port, String security, String username, String password, String from, Duration timeout) {}

    private static final Pattern QUEUED = Pattern.compile("(?i)queued as ([A-Za-z0-9._-]{1,100})");
    private static final DateTimeFormatter DATE = DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.ROOT);

    private final Config config;
    private final SSLSocketFactory tls;

    SmtpEmailSender(Config config) {
        this(config, (SSLSocketFactory) SSLSocketFactory.getDefault());
    }

    SmtpEmailSender(Config config, SSLSocketFactory tls) {
        this.config = config;
        this.tls = tls;
    }

    @Override
    public String provider() {
        return "smtp";
    }

    @Override
    public boolean configured() {
        return problem() == null;
    }

    @Override
    public String detail() {
        String problem = problem();
        if (problem != null) return problem;
        return "SMTP " + config.host() + ":" + config.port() + " (" + security() + ")";
    }

    private String security() {
        return config.security() == null
                ? "starttls"
                : config.security().strip().toLowerCase(Locale.ROOT);
    }

    private String problem() {
        if (config.host() == null || config.host().isBlank()) return "Set NOTIFY_SMTP_HOST";
        if (config.port() < 1 || config.port() > 65535) return "NOTIFY_SMTP_PORT must be 1-65535";
        if (!List.of("starttls", "ssl", "none").contains(security()))
            return "NOTIFY_SMTP_SECURITY must be starttls, ssl or none";
        if (Addresses.email(config.from()) == null) return "Set NOTIFY_EMAIL_FROM to the sending address";
        if (blank(config.username()) != blank(config.password()))
            return "Set both NOTIFY_SMTP_USERNAME and NOTIFY_SMTP_PASSWORD, or neither";
        if ("none".equals(security()) && !blank(config.username()) && !loopback())
            return "SMTP sign-in needs TLS: set NOTIFY_SMTP_SECURITY to starttls or ssl";
        return null;
    }

    private boolean loopback() {
        try {
            return InetAddress.getByName(config.host()).isLoopbackAddress();
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public Sent send(Email m) throws DeliveryFailure {
        if (!configured()) throw new DeliveryFailure("NOT_CONFIGURED", "E-mail is not configured", false);
        String to = Addresses.email(m.to());
        if (to == null) throw new DeliveryFailure("INVALID_ADDRESS", "Not an e-mail address", false);
        String from = Addresses.email(config.from());
        int timeout = (int) Math.max(1000, Math.min(120_000, config.timeout().toMillis()));
        Socket socket = null;
        try {
            if ("ssl".equals(security())) {
                socket = handshake(tls.createSocket(), timeout, true);
            } else {
                socket = new Socket();
                socket.connect(new InetSocketAddress(config.host(), config.port()), timeout);
            }
            socket.setSoTimeout(timeout);
            var session = new Session(socket);
            session.expect(220);
            List<String> capabilities = session.ehlo();
            if ("starttls".equals(security())) {
                if (capabilities.stream().noneMatch(c -> c.equalsIgnoreCase("STARTTLS")))
                    throw new DeliveryFailure("TLS_UNAVAILABLE", "The SMTP server does not offer STARTTLS", false);
                session.command("STARTTLS", 220);
                socket = handshake(tls.createSocket(socket, config.host(), config.port(), true), timeout, false);
                session = new Session(socket);
                capabilities = session.ehlo();
            }
            if (!blank(config.username())) {
                String plain = Base64.getEncoder()
                        .encodeToString(
                                ("\0" + config.username() + "\0" + config.password()).getBytes(StandardCharsets.UTF_8));
                session.secret("AUTH PLAIN " + plain, 235);
            }
            session.command("MAIL FROM:<" + from + ">", 250);
            session.command("RCPT TO:<" + to + ">", 250, 251);
            session.command("DATA", 354);
            String messageId = m.messageId() + "@" + from.substring(from.indexOf('@') + 1);
            String reply = session.data(message(m, from, to, messageId));
            try {
                session.command("QUIT", 221);
            } catch (DeliveryFailure | IOException ignored) {
                // The message was accepted; a lost QUIT reply changes nothing.
            }
            Matcher queued = QUEUED.matcher(reply);
            return new Sent(queued.find() ? queued.group(1) : "<" + messageId + ">");
        } catch (SocketTimeoutException e) {
            throw new DeliveryFailure("TIMEOUT", "The SMTP server did not answer in time", true);
        } catch (javax.net.ssl.SSLException e) {
            throw new DeliveryFailure("TLS_FAILED", "The SMTP server's TLS certificate was not accepted", false);
        } catch (IOException e) {
            throw new DeliveryFailure("NETWORK", "The SMTP server could not be reached", true);
        } finally {
            if (socket != null)
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // closing
                }
        }
    }

    private SSLSocket handshake(Socket created, int timeout, boolean connect) throws IOException {
        var ssl = (SSLSocket) created;
        var parameters = ssl.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        ssl.setSSLParameters(parameters);
        if (connect) ssl.connect(new InetSocketAddress(config.host(), config.port()), timeout);
        ssl.setSoTimeout(timeout);
        ssl.startHandshake();
        return ssl;
    }

    /** RFC 5322 plain text, UTF-8, base64 body: no line of it can start with a dot or exceed the length limits. */
    static String message(Email m, String from, String to, String messageId) {
        var out = new StringBuilder();
        out.append("Date: ")
                .append(DATE.format(ZonedDateTime.now(lk.dexlanka.erp.platform.Store.BUSINESS_ZONE)))
                .append("\r\n");
        String name = m.fromName() == null
                ? ""
                : m.fromName().replaceAll("[\\r\\n\"]", " ").strip();
        out.append("From: ")
                .append(name.isEmpty() ? "" : encodeWord(name) + " ")
                .append("<")
                .append(from)
                .append(">\r\n");
        out.append("To: <").append(to).append(">\r\n");
        String replyTo = Addresses.email(m.replyTo());
        if (replyTo != null) out.append("Reply-To: <").append(replyTo).append(">\r\n");
        out.append("Subject: ")
                .append(encodeWord(m.subject().replaceAll("[\\r\\n]", " ")))
                .append("\r\n");
        out.append("Message-ID: <").append(messageId).append(">\r\n");
        out.append("MIME-Version: 1.0\r\n");
        out.append("Content-Type: text/plain; charset=UTF-8\r\n");
        out.append("Content-Transfer-Encoding: base64\r\n");
        out.append("Auto-Submitted: auto-generated\r\n\r\n");
        String body = m.body().replace("\r\n", "\n").replace("\n", "\r\n");
        out.append(Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(body.getBytes(StandardCharsets.UTF_8)));
        out.append("\r\n");
        return out.toString();
    }

    /** RFC 2047 encoded words of at most 75 characters, folded; never splits a character. */
    static String encodeWord(String text) {
        boolean ascii = text.chars().allMatch(c -> c >= 0x20 && c < 0x7f) && !text.contains("=?");
        if (ascii && text.length() <= 70) return text;
        var words = new ArrayList<String>();
        var chunk = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            String c = new String(Character.toChars(cp));
            int size = c.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + size > 45) {
                words.add(word(chunk.toString()));
                chunk.setLength(0);
                bytes = 0;
            }
            chunk.append(c);
            bytes += size;
            i += Character.charCount(cp);
        }
        if (!chunk.isEmpty()) words.add(word(chunk.toString()));
        return String.join("\r\n ", words);
    }

    private static String word(String text) {
        return "=?UTF-8?B?" + Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** One SMTP conversation on a socket. */
    private static final class Session {
        private final BufferedReader in;
        private final OutputStream out;

        Session(Socket socket) throws IOException {
            this.in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            this.out = socket.getOutputStream();
        }

        List<String> ehlo() throws IOException, DeliveryFailure {
            write("EHLO dexlanka-erp");
            var reply = read();
            check(reply, 250);
            var capabilities = new ArrayList<String>();
            for (String line : reply.lines())
                if (line.length() > 4) capabilities.add(line.substring(4).strip());
            return capabilities;
        }

        String command(String line, int... expected) throws IOException, DeliveryFailure {
            write(line);
            var reply = read();
            check(reply, expected);
            return reply.text();
        }

        /** Like {@link #command} for a line carrying a credential: a refusal never repeats the line. */
        void secret(String line, int expected) throws IOException, DeliveryFailure {
            write(line);
            var reply = read();
            if (reply.code() == 535 || reply.code() == 534 || reply.code() == 530)
                throw new DeliveryFailure("AUTH_FAILED", "The SMTP server refused the user name or password", false);
            check(reply, expected);
        }

        String data(String message) throws IOException, DeliveryFailure {
            out.write(message.getBytes(StandardCharsets.UTF_8));
            out.write(".\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
            var reply = read();
            check(reply, 250);
            return reply.text();
        }

        void expect(int code) throws IOException, DeliveryFailure {
            check(read(), code);
        }

        private void write(String line) throws IOException {
            out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        private Reply read() throws IOException {
            var lines = new ArrayList<String>();
            String line;
            do {
                line = in.readLine();
                if (line == null) throw new IOException("Connection closed");
                if (line.length() < 3) throw new IOException("Malformed reply");
                lines.add(line);
                if (lines.size() > 100) throw new IOException("Reply too long");
            } while (line.length() > 3 && line.charAt(3) == '-');
            int code;
            try {
                code = Integer.parseInt(lines.getLast().substring(0, 3));
            } catch (NumberFormatException e) {
                throw new IOException("Malformed reply");
            }
            return new Reply(code, lines);
        }

        private static void check(Reply reply, int... expected) throws DeliveryFailure {
            for (int e : expected) if (reply.code() == e) return;
            if (reply.code() >= 400 && reply.code() < 500)
                throw new DeliveryFailure(
                        "SMTP_" + reply.code(), "The SMTP server deferred the message (" + reply.code() + ")", true);
            throw new DeliveryFailure(
                    "SMTP_" + reply.code(), "The SMTP server refused the message (" + reply.code() + ")", false);
        }
    }

    private record Reply(int code, List<String> lines) {
        String text() {
            return String.join("\n", lines);
        }
    }
}
