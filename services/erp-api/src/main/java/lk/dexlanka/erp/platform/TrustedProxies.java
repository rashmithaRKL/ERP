package lk.dexlanka.erp.platform;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * EP-1b: the client address of a request. {@code X-Forwarded-For} is believed only when the connection comes from a
 * configured trusted proxy ({@code app.security.trusted-proxies}, comma-separated addresses or CIDR ranges; default the
 * loopback addresses, which covers a reverse proxy on the same computer). The Docker deployment adds its private
 * networks in {@code compose.yaml}, because there the API is reachable only through the nginx container. An empty list
 * switches forwarded headers off: the connection address is then always the client.
 *
 * <p>The header is read right to left, skipping trusted proxies; the first untrusted address is the client, so a value
 * a client put in front of the list itself is never used. Only IP literals are parsed (never a DNS lookup). A request
 * from an untrusted address keeps its connection address whatever the header says.
 */
@Component
public class TrustedProxies {
    public static final String FORWARDED_FOR = "X-Forwarded-For";

    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]{2,45}");

    private record Range(byte[] network, int bits) {
        boolean contains(byte[] address) {
            if (address.length != network.length) return false;
            int full = bits / 8;
            for (int i = 0; i < full; i++) if (address[i] != network[i]) return false;
            int rest = bits % 8;
            if (rest == 0) return true;
            int mask = (0xFF << (8 - rest)) & 0xFF;
            return (address[full] & mask) == (network[full] & mask);
        }
    }

    private final List<Range> ranges;

    TrustedProxies(@Value("${app.security.trusted-proxies:127.0.0.0/8,::1}") String trusted) {
        this.ranges = parse(trusted);
    }

    static List<Range> parse(String trusted) {
        var out = new ArrayList<Range>();
        if (trusted == null) return out;
        for (String raw : trusted.split(",")) {
            String entry = raw.strip();
            if (entry.isEmpty()) continue;
            int slash = entry.indexOf('/');
            byte[] address = literal(slash < 0 ? entry : entry.substring(0, slash));
            if (address == null)
                throw new IllegalStateException("app.security.trusted-proxies: '" + entry + "' is not an IP address");
            int bits = address.length * 8;
            if (slash >= 0) {
                try {
                    bits = Integer.parseInt(entry.substring(slash + 1));
                } catch (NumberFormatException e) {
                    bits = -1;
                }
                if (bits < 0 || bits > address.length * 8)
                    throw new IllegalStateException(
                            "app.security.trusted-proxies: '" + entry + "' has no valid prefix");
            }
            out.add(new Range(address, bits));
        }
        return List.copyOf(out);
    }

    /** Whether {@code address} (an IP literal) is a configured trusted proxy. */
    public boolean trusted(String address) {
        byte[] bytes = literal(address);
        if (bytes == null) return false;
        for (var r : ranges) if (r.contains(bytes)) return true;
        return false;
    }

    /** The client address for a connection from {@code remote} carrying {@code forwardedFor} (may be null). */
    public String client(String remote, String forwardedFor) {
        if (forwardedFor == null || forwardedFor.isBlank() || !trusted(remote)) return remote;
        var hops = Arrays.stream(forwardedFor.split(",")).map(String::strip).toList();
        String last = remote;
        for (int i = hops.size() - 1; i >= 0; i--) {
            String hop = hops.get(i);
            if (literal(hop) == null) return last; // garbage from a proxy: keep the last address we could trust
            if (!trusted(hop)) return normalize(hop);
            last = normalize(hop);
        }
        return last;
    }

    /** The bytes of an IPv4 or IPv6 literal, or null for anything else (no DNS lookups). */
    static byte[] literal(String text) {
        if (text == null) return null;
        String s = text.strip();
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length() - 1);
        var v4 = IPV4.matcher(s);
        if (v4.matches()) {
            byte[] out = new byte[4];
            for (int i = 0; i < 4; i++) {
                int octet = Integer.parseInt(v4.group(i + 1));
                if (octet > 255) return null;
                out[i] = (byte) octet;
            }
            return out;
        }
        if (!s.contains(":") || !IPV6.matcher(s).matches()) return null;
        try {
            // A literal containing ':' is parsed as an IPv6 address and never resolved through DNS.
            return InetAddress.getByName(s).getAddress();
        } catch (UnknownHostException | IllegalArgumentException e) {
            return null;
        }
    }

    private static String normalize(String hop) {
        String s = hop.strip();
        return s.startsWith("[") && s.endsWith("]") ? s.substring(1, s.length() - 1) : s;
    }
}
