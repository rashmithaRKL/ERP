package lk.dexlanka.erp.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.time.Instant;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.info.BuildProperties;

/** MB-14a: the build reported by {@code GET /api/version}. Plain unit test. */
class BuildVersionTest {
    private static BuildProperties build(String version, String time, String commit) {
        var entries = new Properties();
        entries.setProperty("version", version);
        entries.setProperty("time", time);
        if (commit != null) entries.setProperty("git.commit", commit);
        return new BuildProperties(entries);
    }

    @Test
    void reportsTheVersionBuildTimeAndAbbreviatedCommitOfTheBuildInformation() {
        var version = new BuildVersion(
                build("0.1.0", "2026-12-22T02:25:38.631Z", "3F1C2B9A8E7D6C5B4A39281706F5E4D3C2B1A090"), "");
        assertThat(version.version()).isEqualTo("0.1.0");
        assertThat(version.commit()).isEqualTo("3f1c2b9a8e7d");
        assertThat(version.buildTime()).isEqualTo(Instant.parse("2026-12-22T02:25:38.631Z"));
        assertThat(version.describe())
                .containsExactly(
                        entry("version", "0.1.0"),
                        entry("commit", "3f1c2b9a8e7d"),
                        entry("buildTime", "2026-12-22T02:25:38.631Z"));
    }

    @Test
    void theRunTimeCommitOverridesTheRecordedOneAndAnythingButHexIsUnknown() {
        var recorded = build("0.1.0", "2026-12-22T02:25:38Z", "unknown");
        assertThat(new BuildVersion(recorded, "").commit()).isEqualTo(BuildVersion.UNKNOWN);
        assertThat(new BuildVersion(recorded, "abc1234").commit()).isEqualTo("abc1234");
        assertThat(new BuildVersion(recorded, " ABCDEF0 ").commit()).isEqualTo("abcdef0");
        assertThat(BuildVersion.commit("abc123")).isEqualTo(BuildVersion.UNKNOWN); // too short
        assertThat(BuildVersion.commit("a".repeat(41))).isEqualTo(BuildVersion.UNKNOWN); // too long
        assertThat(BuildVersion.commit("abc1234; rm -rf /")).isEqualTo(BuildVersion.UNKNOWN);
        assertThat(BuildVersion.commit("<script>")).isEqualTo(BuildVersion.UNKNOWN);
        assertThat(BuildVersion.commit(null)).isEqualTo(BuildVersion.UNKNOWN);
    }

    @Test
    void withoutBuildInformationTheVersionIsDevAndTheBuildTimeNull() {
        var version = new BuildVersion((BuildProperties) null, null);
        // An IDE run has no build-info.properties and no jar manifest.
        assertThat(version.version())
                .isIn("dev", BuildVersion.class.getPackage().getImplementationVersion());
        assertThat(version.commit()).isEqualTo(BuildVersion.UNKNOWN);
        assertThat(version.buildTime()).isNull();
        assertThat(version.describe()).containsEntry("buildTime", null);
    }
}
