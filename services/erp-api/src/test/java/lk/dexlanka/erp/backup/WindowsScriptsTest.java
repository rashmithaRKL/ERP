package lk.dexlanka.erp.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * V35: every Windows server script parses in Windows PowerShell 5.1 (the PowerShell language parser, nothing is
 * executed), and the scripts keep the rules that make them safe to call from the installer.
 */
class WindowsScriptsTest {
    static Path scripts() {
        Path p = Path.of("../../deploy/windows");
        return Files.isDirectory(p) ? p : Path.of("deploy/windows");
    }

    static List<Path> powershellFiles() throws IOException {
        try (Stream<Path> files = Files.list(scripts())) {
            return files.filter(
                            f -> f.toString().endsWith(".ps1") || f.toString().endsWith(".psm1"))
                    .sorted()
                    .toList();
        }
    }

    @Test
    void theExpectedScriptsExist() throws IOException {
        assertThat(powershellFiles().stream().map(p -> p.getFileName().toString()))
                .contains(
                        "DexLankaErp.psm1",
                        "Install-ErpLayout.ps1",
                        "Initialize-ErpPostgres.ps1",
                        "New-ErpBackupKey.ps1",
                        "Backup-ErpDatabase.ps1",
                        "Register-ErpBackupTask.ps1",
                        "Restore-ErpDatabase.ps1",
                        "Update-ErpServer.ps1",
                        "Undo-ErpServerUpdate.ps1",
                        "Install-ErpServer.ps1",
                        "Register-ErpApiService.ps1",
                        "Set-ErpLanFirewall.ps1",
                        "ErpApiBinding.ps1");
        assertThat(scripts().resolve("sql/roles.sql")).exists();
        assertThat(scripts().resolve("sql/grants.sql")).exists();
        assertThat(scripts().resolve("templates/dexlanka.json")).exists();
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void everyScriptParsesInWindowsPowerShell() throws Exception {
        var files = powershellFiles();
        String list = String.join(
                ",",
                files.stream()
                        .map(f ->
                                "'" + f.toAbsolutePath().normalize().toString().replace("'", "''") + "'")
                        .toList());
        String command = "$ErrorActionPreference='Stop'; $bad = 0; foreach ($f in @(" + list + ")) {"
                + " $t = $null; $e = $null;"
                + " [void][System.Management.Automation.Language.Parser]::ParseFile($f, [ref]$t, [ref]$e);"
                + " foreach ($x in $e) { $bad++; Write-Output ('{0}:{1}: {2}' -f $f, $x.Extent.StartLineNumber, $x.Message) } }"
                + " Write-Output ('parsed ' + @(" + list + ").Count + ' errors ' + $bad)";
        // Windows PowerShell 5.1 by full path (the scripts' target; PATH may not include it under a build tool).
        String powershell = System.getenv().getOrDefault("SystemRoot", "C:\\Windows")
                + "\\System32\\WindowsPowerShell\\v1.0\\powershell.exe";
        var process = new ProcessBuilder(powershell, "-NoProfile", "-NonInteractive", "-Command", command)
                .redirectErrorStream(true)
                .start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).isTrue();
        assertThat(out).as(out).contains("parsed " + files.size() + " errors 0");
    }

    @Test
    void scriptsNeverPutSecretsOnCommandLinesOrTouchOtherInstallations() throws IOException {
        for (Path f : powershellFiles()) {
            String text = Files.readString(f, StandardCharsets.UTF_8);
            String name = f.getFileName().toString();
            assertThat(text).as(name).doesNotContainIgnoringCase("postgresql-x64-17");
            assertThat(text).as(name).doesNotContain("PGPASSWORD=").doesNotContain("$env:PGPASSWORD");
            assertThat(text).as(name).doesNotContain("--password ").doesNotContain("-P $");
            assertThat(text).as(name).doesNotContain("Invoke-Expression").doesNotContain("iex ");
            assertThat(text).as(name).contains("Set-StrictMode -Version 3.0");
            assertThat(text).as(name).contains("$ErrorActionPreference = 'Stop'");
        }
        String hba = Files.readString(scripts().resolve("Initialize-ErpPostgres.ps1"), StandardCharsets.UTF_8);
        assertThat(hba).contains("scram-sha-256").doesNotContainPattern("(?m)^\\s*'host\\s.*\\strust'");
        String roles = Files.readString(scripts().resolve("sql/roles.sql"), StandardCharsets.UTF_8);
        assertThat(roles).contains("NOSUPERUSER").contains("\\getenv").doesNotContain("PASSWORD '");
    }
}
