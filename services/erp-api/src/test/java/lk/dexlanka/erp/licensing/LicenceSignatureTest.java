package lk.dexlanka.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.security.KeyPair;
import java.time.Instant;
import java.util.function.Consumer;
import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.Test;

/**
 * Signature verification and strict parsing of licence files with throwaway keys generated at test time (plain unit
 * test: no Spring context, no key material in the repository).
 */
class LicenceSignatureTest {
    static final KeyPair VENDOR = LicenceSigner.keyPair();
    static final KeyPair OTHER = LicenceSigner.keyPair();
    static final KeyPair DEV = LicenceSigner.keyPair();
    static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    static final Instant TO = Instant.parse("2027-11-01T00:00:00Z");

    static KeyRing ring(boolean trustDev) {
        var ring = new KeyRing(trustDev);
        ring.trust("vendor-1", VENDOR.getPublic());
        ring.trust("vendor-2", OTHER.getPublic());
        ring.trustDevelopment("dev-alice", DEV.getPublic());
        return ring;
    }

    static ObjectNode payload() {
        return LicenceSigner.licence("LIC-2026-0001", "company-plant", FROM, TO, 10);
    }

    static String signed(ObjectNode payload) {
        return LicenceSigner.sign(payload, "vendor-1", VENDOR.getPrivate());
    }

    static Licence verify(String document, KeyRing ring) {
        return Licence.parse(SignedDocument.verify(document, ring, Licence.TYPE).payload());
    }

    static AbstractThrowableAssert<?, ?> rejects(String document, KeyRing ring, String code) {
        return assertThatThrownBy(() -> verify(document, ring))
                .isInstanceOf(LicenceException.class)
                .satisfies(e -> assertThat(((LicenceException) e).code()).isEqualTo(code));
    }

    @Test
    void aGoodSignatureVerifiesAndTheLicenceIsParsed() {
        var licence = verify(signed(payload()), ring(false));
        assertThat(licence.licenceId()).isEqualTo("LIC-2026-0001");
        assertThat(licence.siteId()).isEqualTo("company-plant");
        assertThat(licence.maxActiveUsers()).isEqualTo(10);
        assertThat(licence.expiresAt()).isEqualTo(TO);
        assertThat(licence.graceDays()).isEqualTo(14);
        assertThat(licence.graceEndsAt()).isEqualTo(Instant.parse("2027-11-15T00:00:00Z"));
        assertThat(licence.edition()).isEqualTo("STANDARD");
        assertThat(licence.onlineCheckUrl()).isNull();
    }

    @Test
    void reformattingOrReorderingTheFileKeepsTheSignatureValid() throws Exception {
        String document = signed(payload());
        var tree = LicenceSigner.JSON.readTree(document);
        // Compact, members reversed, payload fields in another order, unicode-escaped licensee.
        String reordered = "{\"signature\":" + tree.get("signature") + ",\"payload\":{"
                + "\"site\":{\"name\":\"Test plant\",\"id\":\"company-plant\"},"
                + "\"maxActiveUsers\":10,\"licensee\":\"Lanka Precision Packaging \\u0028Pvt) Ltd\","
                + "\"licenceId\":\"LIC-2026-0001\",\"graceDays\":14,\"features\":[],\"edition\":\"STANDARD\","
                + "\"expiresAt\":\"" + TO + "\",\"validFrom\":\"" + FROM + "\",\"issuedAt\":\"" + FROM + "\","
                + "\"type\":\"DEXLANKA_LICENCE\",\"formatVersion\":1}}";
        assertThat(verify(reordered, ring(false)).licenceId()).isEqualTo("LIC-2026-0001");
        assertThat(verify(document.replace("\n", "\r\n    "), ring(false)).maxActiveUsers())
                .isEqualTo(10);
    }

    @Test
    void aTamperedPayloadIsRejected() {
        String document = signed(payload());
        rejects(
                document.replace("\"maxActiveUsers\" : 10", "\"maxActiveUsers\" : 1000"),
                ring(false),
                "LICENCE_BAD_SIGNATURE");
        rejects(document.replace("2027-11-01", "2037-11-01"), ring(false), "LICENCE_BAD_SIGNATURE");
        rejects(document.replace("company-plant", "company-plant-2"), ring(false), "LICENCE_BAD_SIGNATURE");
    }

    @Test
    void aSignatureByAnotherKeyIsRejected() {
        // Signed with OTHER's private key but claiming vendor-1.
        String forged = LicenceSigner.sign(payload(), "vendor-1", OTHER.getPrivate());
        rejects(forged, ring(false), "LICENCE_BAD_SIGNATURE");
        // The same signature is valid under the key id it really belongs to.
        assertThat(verify(LicenceSigner.sign(payload(), "vendor-2", OTHER.getPrivate()), ring(false)))
                .isNotNull();
    }

    @Test
    void anUnknownKeyIdIsRejected() {
        rejects(LicenceSigner.sign(payload(), "vendor-9", VENDOR.getPrivate()), ring(false), "LICENCE_UNKNOWN_KEY")
                .hasMessageContaining("vendor-9");
    }

    @Test
    void developmentKeysAreTrustedOnlyWhenAllowed() {
        String devSigned = LicenceSigner.sign(payload(), "dev-alice", DEV.getPrivate());
        rejects(devSigned, ring(false), "LICENCE_UNTRUSTED_KEY").hasMessageContaining("development key");
        assertThat(verify(devSigned, ring(true)).licenceId()).isEqualTo("LIC-2026-0001");
        // An unknown dev key is untrusted, not merely unknown, when dev keys are off.
        rejects(LicenceSigner.sign(payload(), "dev-bob", DEV.getPrivate()), ring(false), "LICENCE_UNTRUSTED_KEY");
        // A dev- key id can never be registered as a vendor key, and a vendor id never as a dev key.
        assertThatThrownBy(() -> new KeyRing(false).trust("dev-x", DEV.getPublic()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KeyRing(true).trustDevelopment("vendor-x", DEV.getPublic()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aBrokenSignatureValueIsRejected() {
        String document = signed(payload());
        var tree = (ObjectNode) Canonical.parse(document);
        ((ObjectNode) tree.get("signature")).put("value", "not base64!");
        rejects(tree.toString(), ring(false), "LICENCE_BAD_SIGNATURE");
        ((ObjectNode) tree.get("signature")).put("value", "AAAA");
        rejects(tree.toString(), ring(false), "LICENCE_BAD_SIGNATURE");
        ((ObjectNode) tree.get("signature")).put("algorithm", "RS256");
        rejects(tree.toString(), ring(false), "LICENCE_MALFORMED");
    }

    @Test
    void unknownFormatVersionsAreRejected() {
        rejects(signed(payload().put("formatVersion", 2)), ring(false), "LICENCE_UNSUPPORTED_FORMAT")
                .hasMessageContaining("format 2");
        rejects(signed(payload().put("formatVersion", 4294967297L)), ring(false), "LICENCE_UNSUPPORTED_FORMAT");
        var noVersion = payload();
        noVersion.remove("formatVersion");
        rejects(signed(noVersion), ring(false), "LICENCE_MALFORMED");
    }

    @Test
    void anOnlineResponseIsNotALicence() {
        var response = LicenceSigner.response("LIC-2026-0001", "inst", FROM, "OK");
        rejects(signed(response), ring(false), "LICENCE_MALFORMED").hasMessageContaining("not a licence");
    }

    @Test
    void invalidFieldsAreRejectedStrictly() {
        assertMalformed(p -> p.put("unexpected", true));
        assertMalformed(p -> p.remove("site"));
        assertMalformed(p -> p.remove("licenceId"));
        assertMalformed(p -> p.put("licenceId", "a b"));
        assertMalformed(p -> p.put("maxActiveUsers", 0));
        assertMalformed(p -> p.put("maxActiveUsers", "10"));
        assertMalformed(p -> p.put("graceDays", 91));
        assertMalformed(p -> p.put("expiresAt", "2027-13-01"));
        assertMalformed(p -> p.put("expiresAt", FROM.toString()));
        assertMalformed(p -> p.put("issuedAt", "2028-01-01T00:00:00Z"));
        assertMalformed(p -> p.put("licensee", "  "));
        assertMalformed(p -> p.put("licensee", "Bad\u0007name"));
        assertMalformed(p -> p.put("onlineCheckUrl", "http://licensing.example/check"));
        assertMalformed(p -> p.put("onlineCheckUrl", "https://user:pw@licensing.example/check"));
        assertMalformed(p -> p.putArray("features").add("a").add("a"));
        assertMalformed(p -> ((ObjectNode) p.get("site")).put("extra", 1));
        // Accepted variants: optional fields, offsets, loopback http for development.
        var ok = payload();
        ok.put("graceDays", 0).put("tenantId", "company").put("installationId", "inst-1");
        ok.put("expiresAt", "2027-11-01T05:30:00+05:30");
        ok.put("onlineCheckUrl", "http://127.0.0.1:9/check");
        var licence = verify(signed(ok), ring(false));
        assertThat(licence.graceDays()).isZero();
        assertThat(licence.expiresAt()).isEqualTo(TO);
        assertThat(licence.tenantId()).isEqualTo("company");
    }

    private static void assertMalformed(Consumer<ObjectNode> change) {
        var p = payload();
        change.accept(p);
        rejects(signed(p), ring(false), "LICENCE_MALFORMED");
    }

    @Test
    void envelopeShapeIsStrict() {
        String document = signed(payload());
        var tree = (ObjectNode) Canonical.parse(document);
        tree.put("comment", "added");
        rejects(tree.toString(), ring(false), "LICENCE_MALFORMED");
        rejects("{\"payload\":{}}", ring(false), "LICENCE_MALFORMED");
        rejects(document + "\n{}", ring(false), "LICENCE_MALFORMED");
    }
}
