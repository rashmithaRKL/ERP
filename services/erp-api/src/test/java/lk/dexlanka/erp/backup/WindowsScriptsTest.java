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
        try (Stream<Path> files = Files.walk(scripts(), 2)) {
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
                        "ErpApiBinding.ps1",
                        "Set-ErpShopServer.ps1",
                        "Test-ErpInstallation.ps1");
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

    private static String read(String name) throws IOException {
        return Files.readString(scripts().resolve(name), StandardCharsets.UTF_8);
    }

    @Test
    void scriptsAreAsciiSoWindowsPowerShellReadsThemWithoutABom() throws IOException {
        for (Path f : powershellFiles()) {
            byte[] bytes = Files.readAllBytes(f);
            for (int i = 0; i < bytes.length; i++) {
                assertThat(bytes[i] & 0xff).as("%s byte %d", f.getFileName(), i).isLessThan(0x80);
            }
        }
    }

    /** V44: the installer's PowerShell keeps the rules from the static review (pwsh cannot run in CI). */
    @Test
    void installerScriptsValidateInputsAndKeepTheLanRuleNarrow() throws IOException {
        String install = read("Install-ErpServer.ps1");
        String layout = read("Install-ErpLayout.ps1");
        String binding = read("ErpApiBinding.ps1");
        String firewall = read("Set-ErpLanFirewall.ps1");
        String service = read("Register-ErpApiService.ps1");
        String module = read("DexLankaErp.psm1");

        // The email reaches JSON text and Spring: no backslash, quote, $ placeholder, control character or newline.
        String email = "'^[^@\\s\"\\\\${}\\p{Cc}]+@[^@\\s\"\\\\${}\\p{Cc}]+\\z'";
        assertThat(install).contains("$BootstrapEmail -notmatch " + email);
        assertThat(layout).contains("$BootstrapEmail -notmatch " + email);

        // The extracted payload is checked against bundle-manifest.json before anything is installed.
        assertThat(install)
                .containsPattern("(?m)^Assert-StagedBundle\\r?$")
                .contains("(Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash -ne [string]$entry.sha256")
                .contains("$file.Length -ne [int64]$entry.size")
                .contains("-Recurse -Force -File).Count -ne $listed.Count + 1");
        assertThat(install.indexOf("\nAssert-StagedBundle")).isLessThan(install.indexOf("$lock = [Threading.Mutex]"));

        // LAN scope: one IPv4 CIDR from /8 to /32, validated before setup changes anything and again for the rule.
        assertThat(binding)
                .contains("([89]|[12][0-9]|3[0-2])\\z")
                .doesNotContain("([1-9]|[12][0-9]|3[0-2])")
                .contains("$lanSubnet = ConvertTo-ErpLanSubnet $lanSubnet 'dexlanka.api.lanSubnet'");
        assertThat(install).contains("$LanSubnet = ConvertTo-ErpLanSubnet $LanSubnet '-LanSubnet'");
        assertThat(firewall)
                .contains("Profile = @('Domain', 'Private')")
                .contains("EdgeTraversalPolicy = 'Block'")
                .contains("Protocol = 'TCP'")
                .contains("LocalAddress = $binding.Address")
                .contains("LocalPort = $binding.Port")
                .contains("RemoteAddress = $binding.LanSubnet")
                .contains("Program = $java")
                .contains("-PolicyStore PersistentStore")
                .doesNotContain("'Any'")
                .doesNotContain("Public")
                .doesNotContain("netsh");

        // WinSW XML is written by XmlWriter (escaped) and service changes go through argument arrays, never a string.
        assertThat(service)
                .contains("[System.Xml.XmlWriter]::Create($tempXml, $settings)")
                .contains("DtdProcessing = 'Prohibit'")
                .contains("'%[^%]+%'")
                .doesNotContain("<service>")
                .doesNotContain("<env ");
        for (String line : service.split("\\r?\\n")) {
            if (line.matches(".*\\$sc\\b.*") && !line.startsWith("$sc = Join-Path $env:SystemRoot")) {
                assertThat(line).as(line).contains("Invoke-ErpNative -FilePath $sc -ArgumentList @(");
            }
        }

        // The secrets setup writes are prompted securely and never logged.
        assertThat(install)
                .contains("Read-Host 'PKCS#12 keystore password' -AsSecureString")
                .contains("ZeroFreeBSTR")
                .doesNotContainPattern("Write-ErpLog[^\\n]*\\$plain")
                .doesNotContainPattern("Write-ErpLog[^\\n]*New-ErpSecret");

        // Windows PowerShell 5.1 offers TLS 1.2 to the LAN API's HTTPS health and web checks.
        assertThat(module)
                .containsPattern("(?s)function Wait-ErpHealth \\{.{0,300}?\\$Process = \\$null\\)\\s+Enable-ErpTls12")
                .containsPattern("function Assert-ErpPackagedWeb \\{\\s+param\\([^\\n]*\\)\\s+Enable-ErpTls12");
    }

    /**
     * V126 "Install as shop server": the pairing code reaches PowerShell through a file in Setup's private temporary
     * folder (deleted after the run) and the API through its protected config tree, never a command line or the log;
     * the cloud address is HTTPS only; the shop server's data folder is the API service's alone.
     */
    @Test
    void theShopServerOptionKeepsThePairingCodeOffCommandLinesAndLogs() throws IOException {
        String iss = read("installer/DexLankaERP.iss");
        String install = read("Install-ErpServer.ps1");
        String repair = read("Set-ErpShopServer.ps1");
        assertThat(iss)
                .contains("ShopPage.Add('Pairing code', True);")
                .contains("PairingFile := ExpandConstant('{tmp}\\shop-pairing.txt');")
                .contains("' -PairingTokenFile ' + Quoted(PairingFile)")
                .contains("DeleteFile(PairingFile);")
                .doesNotContain("' -PairingCode ")
                .doesNotContain("Quoted(ShopPage.Values[1])")
                .contains("(Copy(Value, 1, 8) <> 'https://')");
        assertThat(install)
                .contains("[string]$PairingTokenFile = ''")
                .contains("$uri.Scheme -ne 'https'")
                .contains("'keys\\api\\app.edge.pairing-token'")
                .contains("Set-ErpAcl -Path $edgeDir -Modify @('NT SERVICE\\dexlanka-api')")
                .doesNotContainPattern("Write-ErpLog[^\\n]*\\$code")
                .doesNotContainPattern("Write-ErpLog[^\\n]*\\$Settings\\.Code");
        assertThat(repair)
                .contains("'keys\\api\\app.edge.pairing-token'")
                .contains("$code = $null")
                .doesNotContainPattern("Write-ErpLog[^\\n]*\\$code");
    }

    @Test
    void theSetupWizardPassesOnlyValidatedValuesToPowerShell() throws IOException {
        String iss = read("installer/DexLankaERP.iss");
        assertThat(iss)
                .contains("PrivilegesRequired=admin")
                .contains("ArchitecturesAllowed=x64os")
                .contains("ArchitecturesInstallIn64BitMode=x64os")
                .contains("Uninstallable=no")
                .contains("if Value[1] = '-' then")
                .contains("'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._+-'")
                .contains("(Pos('\"', Value) <> 0) or (Value[Length(Value)] = '\\')")
                .contains("' -BootstrapEmail ' + Quoted(ServerPage.Values[0])")
                .contains("' -ApiPort ' + IntToStr(StrToIntDef(ServerPage.Values[1], 0))")
                .contains("' -PgPort ' + IntToStr(StrToIntDef(ServerPage.Values[2], 0))")
                .contains("{sys}\\WindowsPowerShell\\v1.0\\powershell.exe");
    }
}
