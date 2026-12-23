package lk.dexlanka.erp.platform;

/**
 * MB-3b: the vendor's own name, used only on platform surfaces (the super-admin console and its two-step issuer, the
 * operator's activation link, the AI provider's attribution header) and in licences, where the vendor is the licensor.
 * Everything a workspace's own people see is named after the workspace ({@link #issuer}) or stays neutral.
 */
public final class PlatformBrand {
    public static final String NAME = "DexLanka";
    public static final String PRODUCT = "DexLanka Manufacturing Pro";
    /** The {@code tenant.name} of an operator session and the {@code workspaceName} of an operator's link. */
    public static final String PLATFORM = "the DexLanka platform";

    private static final int MAX_ISSUER = 64;

    private PlatformBrand() {}

    /**
     * The issuer an authenticator app shows for a workspace account: the workspace's name. A colon would split the
     * {@code otpauth} label, and control characters or long names do not display, so they are removed or cut; a name
     * with nothing left falls back to the neutral "Workspace".
     */
    public static String issuer(String workspaceName) {
        String cleaned = workspaceName == null
                ? ""
                : workspaceName
                        .replaceAll("[\\p{Cntrl}:]", " ")
                        .replaceAll("\\s+", " ")
                        .trim();
        if (cleaned.length() > MAX_ISSUER)
            cleaned = cleaned.substring(0, MAX_ISSUER).trim();
        return cleaned.isEmpty() ? "Workspace" : cleaned;
    }
}
