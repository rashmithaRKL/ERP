package lk.dexlanka.erp.licensing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;

/**
 * Test and development signing (test scope only: the application itself can only verify). Used by the tests with
 * throwaway keys generated at test time and by {@link DevLicenceTool}. A production signing service is out of scope.
 */
public final class LicenceSigner {
    static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private LicenceSigner() {}

    static KeyPair keyPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String publicKey(PublicKey key) {
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    static PrivateKey privateKey(String base64Pkcs8) {
        try {
            return KeyFactory.getInstance("Ed25519")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64Pkcs8)));
        } catch (Exception e) {
            throw new IllegalArgumentException("Not an Ed25519 private key", e);
        }
    }

    /** The Ed25519 signature (base64) of the canonical bytes of {@code payload}. */
    static String signature(ObjectNode payload, PrivateKey key) {
        try {
            var signer = Signature.getInstance("Ed25519");
            signer.initSign(key);
            signer.update(Canonical.bytes(payload));
            return Base64.getEncoder().encodeToString(signer.sign());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A complete signed document (pretty-printed JSON envelope). */
    static String sign(ObjectNode payload, String keyId, PrivateKey key) {
        var envelope = JSON.createObjectNode();
        envelope.set("payload", payload);
        var signature = envelope.putObject("signature");
        signature.put("algorithm", "Ed25519");
        signature.put("keyId", keyId);
        signature.put("value", signature(payload, key));
        try {
            return JSON.writeValueAsString(envelope);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A minimal valid licence payload; callers add or change fields. */
    static ObjectNode licence(String licenceId, String siteId, Instant validFrom, Instant expiresAt, int users) {
        var p = JSON.createObjectNode();
        p.put("formatVersion", 1);
        p.put("type", Licence.TYPE);
        p.put("licenceId", licenceId);
        p.put("licensee", "Lanka Precision Packaging (Pvt) Ltd");
        p.putObject("site").put("id", siteId).put("name", "Test plant");
        p.put("edition", "STANDARD");
        p.putArray("features");
        p.put("maxActiveUsers", users);
        p.put("issuedAt", validFrom.toString());
        p.put("validFrom", validFrom.toString());
        p.put("expiresAt", expiresAt.toString());
        p.put("graceDays", 14);
        return p;
    }

    /** An online-check response payload for {@code licenceId} on {@code installationId}. */
    static ObjectNode response(String licenceId, String installationId, Instant issuedAt, String action) {
        var p = JSON.createObjectNode();
        p.put("formatVersion", 1);
        p.put("type", OnlineValidator.RESPONSE_TYPE);
        p.put("licenceId", licenceId);
        p.put("installationId", installationId);
        p.put("issuedAt", issuedAt.toString());
        p.put("action", action);
        return p;
    }
}
