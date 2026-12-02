package lk.dexlanka.erp.platform;

/** Test helper: the current authenticator code for a two-step sign-in secret (tests in other packages). */
public final class TotpCodes {
    private TotpCodes() {}

    /** The code an authenticator app shows now for {@code secret}. */
    public static String now(String secret) {
        return Totp.code(secret, System.currentTimeMillis() / 1000 / Totp.STEP_SECONDS);
    }
}
