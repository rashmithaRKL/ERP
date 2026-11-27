package lk.dexlanka.erp.licensing;

import com.fasterxml.jackson.databind.JsonNode;
import java.security.Signature;
import java.util.Base64;
import java.util.Set;

/**
 * A verified signed document: a licence file or an online-check response. The format (UTF-8 JSON):
 *
 * <pre>{@code
 * {
 *   "payload":   { "formatVersion": 1, "type": "DEXLANKA_LICENCE", ... },
 *   "signature": { "algorithm": "Ed25519", "keyId": "dexlanka-2026-01", "value": "<base64 of 64 bytes>" }
 * }
 * }</pre>
 *
 * The detached Ed25519 signature covers the canonical bytes of {@code payload} ({@link Canonical}), so whitespace, key
 * order and escaping in the file never matter. {@code payload.type} separates licences from online responses, so one can
 * never be used as the other.
 *
 * @param payload the verified payload
 * @param keyId the signing key's id
 * @param sha256 SHA-256 (hex) of the document text as received
 */
record SignedDocument(JsonNode payload, String keyId, String sha256) {
    static final int FORMAT_VERSION = 1;

    /**
     * Parses and verifies {@code text} against {@code keys}. Checks, in order: size and strict JSON, envelope shape, the
     * payload's format version and type, the key id (known and trusted), the signature.
     */
    static SignedDocument verify(String text, KeyRing keys, String expectedType) {
        JsonNode root = Canonical.parse(text);
        onlyFields(root, Set.of("payload", "signature"), "the file");
        JsonNode payload = root.get("payload");
        JsonNode signature = root.get("signature");
        if (payload == null || !payload.isObject()) throw LicenceException.malformed("the payload is missing");
        if (signature == null || !signature.isObject()) throw LicenceException.malformed("the signature is missing");
        onlyFields(signature, Set.of("algorithm", "keyId", "value"), "the signature");

        JsonNode version = payload.get("formatVersion");
        if (version == null || !version.isIntegralNumber())
            throw LicenceException.malformed("the format version is missing");
        if (version.bigIntegerValue().intValue() != FORMAT_VERSION
                || version.bigIntegerValue().bitLength() > 8)
            throw new LicenceException(
                    LicenceException.UNSUPPORTED_FORMAT,
                    "This licence file uses format " + version.bigIntegerValue()
                            + ", which this version of DexLanka Manufacturing Pro cannot read. Update the application or ask DexLanka for a format "
                            + FORMAT_VERSION + " file.");
        if (!expectedType.equals(payload.path("type").asText(null)))
            throw LicenceException.malformed(
                    "DEXLANKA_LICENCE".equals(expectedType)
                            ? "this file is not a licence"
                            : "the response is not a licence check response");

        if (!"Ed25519".equals(signature.path("algorithm").asText(null)))
            throw LicenceException.malformed("only Ed25519 signatures are supported");
        String keyId = signature.path("keyId").asText("");
        if (!signature.path("keyId").isTextual()
                || !KeyRing.KEY_ID.matcher(keyId).matches())
            throw LicenceException.malformed("the signing key id is invalid");
        var key = keys.key(keyId);

        byte[] value;
        try {
            value = Base64.getDecoder().decode(signature.path("value").asText(""));
        } catch (IllegalArgumentException e) {
            throw badSignature();
        }
        if (value.length != 64) throw badSignature();
        try {
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(Canonical.bytes(payload));
            if (!verifier.verify(value)) throw badSignature();
        } catch (LicenceException e) {
            throw e;
        } catch (Exception e) {
            throw badSignature();
        }
        return new SignedDocument(payload, keyId, Canonical.sha256(text));
    }

    static void onlyFields(JsonNode node, Set<String> allowed, String what) {
        node.fieldNames().forEachRemaining(name -> {
            if (!allowed.contains(name))
                throw LicenceException.malformed(what + " has an unknown field \"" + Licence.clip(name, 40) + "\"");
        });
    }

    private static LicenceException badSignature() {
        return new LicenceException(
                LicenceException.BAD_SIGNATURE,
                "The licence signature is not valid: the file was changed after it was issued, or it is not a DexLanka licence. Use the original file.");
    }
}
