package lk.dexlanka.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The development signing tool and the key ring's development-key loading, in a temporary folder (plain unit test): a
 * dev-signed licence verifies only when development keys are trusted.
 */
class DevLicenceToolTest {
    @TempDir
    Path dir;

    private KeyRing ring(boolean trustDev) {
        var settings = new LicensingSettings(
                true,
                trustDev,
                dir.toString(),
                14,
                Duration.ofMinutes(10),
                new LicensingSettings.Online(true, Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofDays(1)),
                List.of());
        return new KeyRing(settings, new ObjectMapper());
    }

    @Test
    void generatesADevKeyAndSignsLicencesTheDemoCanTrust() throws Exception {
        DevLicenceTool.keygen(dir, "unit");
        assertThat(dir.resolve("dev-unit.private.pem")).exists();
        assertThat(Files.readString(dir.resolve("dev-unit.private.pem"))).startsWith("-----BEGIN PRIVATE KEY-----");
        assertThat(Files.readString(dir.resolve("dev-unit.public.json")))
                .contains("\"keyId\" : \"dev-unit\"")
                .doesNotContain("PRIVATE");
        assertThatThrownBy(() -> DevLicenceTool.keygen(dir, "unit")).hasMessageContaining("already exists");

        Path out = dir.resolve("demo.licence.json");
        DevLicenceTool.sign(
                dir,
                Map.of(
                        "site", "demo-plant",
                        "key", "dev-unit",
                        "users", "7",
                        "days", "30",
                        "grace", "0",
                        "licensee", "Lanka Precision Packaging",
                        "out", out.toString()));
        String document = Files.readString(out);

        // The embedded vendor key file loads (no vendor key is shipped yet) and dev keys load only when trusted.
        assertThat(ring(false).vendorKeyCount()).isZero();
        assertThatThrownBy(() -> SignedDocument.verify(document, ring(false), Licence.TYPE))
                .isInstanceOf(LicenceException.class)
                .extracting(e -> ((LicenceException) e).code())
                .isEqualTo(LicenceException.UNTRUSTED_KEY);
        var licence = Licence.parse(
                SignedDocument.verify(document, ring(true), Licence.TYPE).payload());
        assertThat(licence.siteId()).isEqualTo("demo-plant");
        assertThat(licence.maxActiveUsers()).isEqualTo(7);
        assertThat(licence.graceDays()).isZero();
        assertThat(licence.edition()).isEqualTo("DEVELOPMENT");
        assertThat(licence.licensee()).isEqualTo("Lanka Precision Packaging");
        assertThat(Duration.between(licence.validFrom(), licence.expiresAt())).isEqualTo(Duration.ofDays(30));
    }

    @Test
    void refusesVendorKeyIdsAndMissingKeys() {
        assertThatThrownBy(() -> DevLicenceTool.sign(dir, Map.of("site", "x", "key", "vendor-1")))
                .hasMessageContaining("dev- keys");
        assertThatThrownBy(() -> DevLicenceTool.sign(dir, Map.of("site", "x"))).hasMessageContaining("keygen");
        assertThatThrownBy(() -> DevLicenceTool.sign(dir, Map.of())).hasMessageContaining("--site");
    }
}
