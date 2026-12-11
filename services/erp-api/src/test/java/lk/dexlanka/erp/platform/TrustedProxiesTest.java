package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * EP-1b: {@code X-Forwarded-For} is believed only from configured trusted proxies, read right to left, and only IP
 * literals are parsed.
 */
class TrustedProxiesTest {
    final TrustedProxies loopback = new TrustedProxies("127.0.0.0/8,::1");
    final TrustedProxies docker = new TrustedProxies("127.0.0.0/8,::1,172.16.0.0/12,10.0.0.0/8");

    @Test
    void theForwardedClientIsUsedOnlyBehindATrustedProxy() {
        assertThat(loopback.client("127.0.0.1", "203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(loopback.client("::1", "203.0.113.7")).isEqualTo("203.0.113.7");
        // A spoofed header from an untrusted address is ignored.
        assertThat(loopback.client("198.51.100.9", "203.0.113.7")).isEqualTo("198.51.100.9");
        assertThat(loopback.client("10.1.2.3", "127.0.0.1")).isEqualTo("10.1.2.3");
        // No header: the connection address.
        assertThat(loopback.client("127.0.0.1", null)).isEqualTo("127.0.0.1");
        assertThat(loopback.client("127.0.0.1", " ")).isEqualTo("127.0.0.1");
    }

    @Test
    void theHeaderIsReadRightToLeftSoAClientCannotPrependAnAddress() {
        // Caddy -> nginx -> API: "client, caddy" arrives from the nginx container.
        assertThat(docker.client("172.18.0.5", "203.0.113.7, 172.18.0.4")).isEqualTo("203.0.113.7");
        // The client sent its own header; the proxies appended the real address after it.
        assertThat(docker.client("172.18.0.5", "1.2.3.4, 203.0.113.7, 172.18.0.4"))
                .isEqualTo("203.0.113.7");
        // Every hop trusted: the leftmost one is the client (an office PC on a private network).
        assertThat(docker.client("172.18.0.5", "10.0.0.25, 172.18.0.4")).isEqualTo("10.0.0.25");
        // Garbage from a proxy: keep the last address that could be trusted.
        assertThat(docker.client("172.18.0.5", "evil.example, 172.18.0.4")).isEqualTo("172.18.0.4");
        assertThat(docker.client("172.18.0.5", "2001:db8::7")).isEqualTo("2001:db8::7");
        assertThat(docker.client("172.18.0.5", "[2001:db8::7]")).isEqualTo("2001:db8::7");
    }

    @Test
    void onlyIpLiteralsAreParsedAndRangesMatchByPrefix() {
        assertThat(TrustedProxies.literal("192.168.1.10")).hasSize(4);
        assertThat(TrustedProxies.literal("::1")).hasSize(16);
        assertThat(TrustedProxies.literal("256.1.1.1")).isNull();
        assertThat(TrustedProxies.literal("localhost")).isNull();
        assertThat(TrustedProxies.literal("example.com")).isNull();
        assertThat(TrustedProxies.literal("1.2.3")).isNull();
        assertThat(TrustedProxies.literal("fe80::1%eth0")).isNull();
        assertThat(docker.trusted("172.31.255.255")).isTrue();
        assertThat(docker.trusted("172.32.0.1")).isFalse();
        assertThat(docker.trusted("::ffff:127.0.0.1")).isTrue();
        // An empty list switches forwarded headers off.
        assertThat(new TrustedProxies("").client("127.0.0.1", "203.0.113.7")).isEqualTo("127.0.0.1");
        assertThatThrownBy(() -> new TrustedProxies("not-an-address")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TrustedProxies("10.0.0.0/33")).isInstanceOf(IllegalStateException.class);
    }
}
