package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** MB-3b: a workspace's name as the issuer its authenticator apps show. */
class PlatformBrandTest {
    @Test
    void theIssuerIsTheWorkspaceNameMadeSafeForTheOtpauthLabel() {
        assertThat(PlatformBrand.issuer("Cafe Aroma")).isEqualTo("Cafe Aroma");
        assertThat(PlatformBrand.issuer("  Acme:\tFoods\n (Pvt) Ltd ")).isEqualTo("Acme Foods (Pvt) Ltd");
        assertThat(PlatformBrand.issuer("x".repeat(80))).hasSize(64);
        assertThat(PlatformBrand.issuer(" : ")).isEqualTo("Workspace");
        assertThat(PlatformBrand.issuer(null)).isEqualTo("Workspace");
        assertThat(Totp.uri(PlatformBrand.issuer("A:B"), "a@b.test", "ABC"))
                .startsWith("otpauth://totp/A%20B:a%40b.test?");
    }
}
