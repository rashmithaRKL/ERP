package lk.dexlanka.erp.licensing;

/**
 * A licence file (or signed online response) that cannot be accepted. {@link #code()} is a stable machine-readable code
 * (returned to the client and written to the audit trail), {@link #getMessage()} a sentence an administrator can act on.
 * Messages never contain key material or signatures.
 */
public class LicenceException extends RuntimeException {
    /** Error codes of a rejected licence file. */
    public static final String TOO_LARGE = "LICENCE_TOO_LARGE";

    public static final String MALFORMED = "LICENCE_MALFORMED";
    public static final String UNSUPPORTED_FORMAT = "LICENCE_UNSUPPORTED_FORMAT";
    public static final String UNKNOWN_KEY = "LICENCE_UNKNOWN_KEY";
    public static final String UNTRUSTED_KEY = "LICENCE_UNTRUSTED_KEY";
    public static final String BAD_SIGNATURE = "LICENCE_BAD_SIGNATURE";
    public static final String WRONG_TENANT = "LICENCE_WRONG_TENANT";
    public static final String WRONG_SITE = "LICENCE_WRONG_SITE";
    public static final String WRONG_INSTALLATION = "LICENCE_WRONG_INSTALLATION";
    public static final String NOT_YET_VALID = "LICENCE_NOT_YET_VALID";
    public static final String EXPIRED = "LICENCE_EXPIRED";
    public static final String REVOKED = "LICENCE_REVOKED";

    private final String code;

    public LicenceException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }

    static LicenceException malformed(String detail) {
        return new LicenceException(
                MALFORMED, "The licence file is not a valid DexLanka licence: " + detail + ". Use the original file.");
    }
}
