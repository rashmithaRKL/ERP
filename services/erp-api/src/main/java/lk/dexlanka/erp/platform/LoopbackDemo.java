package lk.dexlanka.erp.platform;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Security hardening review, 22 December 2026 (L4): the local demo ({@code app.demo=true}, set by the {@code demo}
 * profile) switches personas without a password, the platform operator included, and ships a published two-step sign-in
 * key, so it refuses to start unless the API listens on a loopback address ({@code server.address}, from {@code
 * BIND_ADDRESS}; empty means every interface). The public demo ({@code hosted-demo}) is exempt: it has its own guards
 * (a dedicated database without private workspaces or operators, read-only requests, no administrator or operator
 * persona, its own key).
 */
@Component
class LoopbackDemo {
    LoopbackDemo(
            @Value("${app.demo:false}") boolean demo,
            @Value("${app.hosted-demo:false}") boolean hostedDemo,
            @Value("${server.address:}") String address) {
        require(demo, hostedDemo, address);
    }

    static void require(boolean demo, boolean hostedDemo, String address) {
        if (!demo || hostedDemo || loopback(address)) return;
        throw new IllegalStateException("The demo (app.demo=true) signs in without passwords and listens only on a"
                + " loopback address, but server.address is '" + (address == null ? "" : address)
                + "'. Set BIND_ADDRESS=127.0.0.1, or use the hosted-demo profile for a public demo.");
    }

    static boolean loopback(String address) {
        if (address == null || address.isBlank()) return false;
        String host = address.strip();
        if (host.equalsIgnoreCase("localhost")) return true;
        try {
            return InetAddress.getByName(host).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
