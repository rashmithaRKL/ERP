# Windows release builder

Build the web assets and the executable API JAR from the repository root.

```powershell
npm run build
node scripts/maven.mjs -f services/erp-api/pom.xml -Pwindows-package clean package
```

Use Python 3.10 or later and local copies of an approved redistributable Java 21 Windows x64 ZIP, PostgreSQL 17 Windows x64 binaries ZIP, and standalone WinSW Windows x64 executable. Supply a previously verified SHA-256 for each vendor artifact. Keep the release inputs and output parent on trusted local paths without symbolic links or junctions. The output directory must be new.

The ZIPs may contain a top-level distribution folder or start at the distribution root. The Java ZIP must include `release`, `bin/java.exe`, `bin/server/jvm.dll`, and `lib/modules`. Use the full PostgreSQL binaries ZIP with `include/pg_config.h`, the `bin` programs and dependent DLLs, and the `lib` and `share` runtime data. Use the prebuilt standalone WinSW executable for the deployment so this build does not require a separate WinSW runtime installation.

```powershell
py -3 deploy/windows/installer/build-release.py `
  --app-jar services/erp-api/target/erp-api-0.1.0.jar `
  --java-zip C:\ReleaseInputs\java21-x64.zip --java-sha256 $JavaSha256 `
  --postgres-zip C:\ReleaseInputs\postgresql17-x64.zip --postgres-sha256 $PostgresSha256 `
  --winsw-exe C:\ReleaseInputs\WinSW-x64.exe --winsw-sha256 $WinSwSha256 `
  --version 0.1.0 --output-dir C:\Releases\DexLanka-ERP-0.1.0
```

The example uses the current Maven JAR version. Set `$JavaSha256`, `$PostgresSha256`, and `$WinSwSha256` to the approved 64-character hexadecimal checksums first. Staging also works with `python3` on macOS and Linux. The builder checks the JAR for the embedded web shell and hashed JavaScript entry, checks the vendor binaries' architecture, and preserves the two ZIP distributions' files under `payload/runtime` and `payload/pgsql`. It copies the JAR to `payload/app/erp-api.jar`, WinSW to `payload/service/dexlanka-api.exe`, and the allowlisted deployment scripts to `payload/scripts`. `payload/bundle-manifest.json` records the version and the size and SHA-256 of each payload file. The builder only reads local inputs and emits artifacts under the chosen release directory.

## Test the builder

The builder's tests fabricate small Java, PostgreSQL, WinSW and JAR inputs (no vendor downloads) and run on any host with Python 3.10 or later. Run them from the repository root:

```sh
python3 -m unittest discover -s deploy/windows/installer -p "test_*.py"
```

On Windows use `py -3` in place of `python3`. They cover the payload layout, the script allowlist, `bundle-manifest.json` sizes and SHA-256 values, and the refusal of wrong checksums, existing outputs, symbolic links, unsafe ZIP paths, non-x64 binaries, a JAR without the packaged web app, bad version numbers and unsafe signing commands. They replace ISCC with a stub, so building a real setup executable stays a Windows check.

## Build the installer executable

Run the same command on Windows with `--iscc 'C:\Program Files (x86)\Inno Setup 6\ISCC.exe'` to also produce `DexLanka-ERP-0.1.0-x64.exe`. Use the approved Inno Setup 6.x compiler, version 6.3 or later, with its companion files. The default development installer is unsigned. To use an approved Authenticode signing tool, append `--sign-command '<configured signing command> $f'`. The single quotes preserve the Inno `$f` placeholder in PowerShell. A double quote inside the `/S` value would be consumed by command-line parsing, so write each quote in the signing command as Inno's documented `$q` placeholder, for example `--sign-command '$qC:\Program Files (x86)\Windows Kits\10\bin\10.0.22621.0\x64\signtool.exe$q sign /a /fd sha256 /tr <timestamp URL> /td sha256 $f'`; the builder rejects a command containing `"`. Provision signing credentials through your existing signer configuration. [Inno Setup SignTool documentation](https://jrsoftware.org/inno-setup/documentation/topic_setup_signtool.htm)

## Run guided setup

Launch the installer on a native x64 Windows host. It requests administrator elevation and stages the bundle in its temporary directory. `Install-ErpServer.ps1` checks every staged file against the sizes and SHA-256 values in `bundle-manifest.json`, and refuses unlisted files, before it changes anything. A fresh installation asks for the first administrator's email, the API and PostgreSQL ports, and an optional owner public backup key. The defaults are port 8080 for the local API and 5432 for local PostgreSQL. On success, the wizard shows the sign-in URL and the location of the administrator-protected one-time password file under `%ProgramData%\DexLankaERP\keys\api`. Backup configuration can be completed after setup when the owner supplies the public key.

For an existing installation, the wizard reuses the configuration and calls the staged server installer. The PowerShell installer owns the upgrade and rollback flow. When retrying an interrupted fresh setup with the same release, enter the original email and ports. The wizard reports preparation or service failures and identifies the Setup log. It supplies no automatic uninstaller.

Use the staged `payload\scripts\Install-ErpServer.ps1` for administrator-managed setup, including explicitly configured LAN/TLS. See the [Windows operations runbook](../../../docs/deployment/OPERATIONS.md).

**Install as shop server (V126).** The installation-type page offers a shop server: a PC in a shop that serves the tills on the shop's network and keeps them selling when the internet drops. Choose it, then enter the cloud workspace address (`https://…`) and the one-time pairing code an administrator created in the workspace (Point of sale → Setup → Shop servers; valid for 24 hours). No administrator email is needed. The wizard writes the code to a file in its private temporary folder, passes only that file to `Install-ErpServer.ps1 -ShopServer -CloudUrl … -PairingTokenFile …`, and deletes it afterwards; the installer stores the code in `keys\api\app.edge.pairing-token` and sets `app.edge` in `dexlanka.json`. The service pairs on start; check `/edge/status`. For tills on other PCs, install with the LAN/TLS parameters so they reach it over HTTPS. To replace a shop server, revoke it in the workspace, create a new one, and run `Set-ErpShopServer.ps1 -PairingTokenFile …` on the PC. Silent setup: `/SHOPSERVER=1 /CLOUDURL=https://…` still needs the code on the wizard page, or run `Install-ErpServer.ps1` directly. Design and setup: [SHOP_SERVER.md](../../../docs/deployment/SHOP_SERVER.md).

## Verify on a disposable Windows host

Run from elevated Windows PowerShell 5.1 on a clean x64 test host. Use the real staged
vendor inputs and check the setup exit code.

```powershell
$setup = Start-Process -FilePath 'C:\Release\DexLanka-ERP-0.1.0-x64.exe' -ArgumentList @(
    '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/LOG',
    '/BOOTSTRAPEMAIL=qa@example.invalid', '/APIPORT=18080', '/PGPORT=15432'
) -Wait -PassThru
if ($setup.ExitCode -ne 0) { throw "Setup failed with exit code $($setup.ExitCode)." }
.\deploy\windows\installer\Test-ErpInstallation.ps1 -ExpectedSchema 42 -ExpectBootstrapPassword
```

Pass a test PEM public key with `/BACKUPPUBLICKEY="C:\Release\backup-public.pem"` and add
`-RequireBackup` to check the scheduled task and encrypted backup. The verification script
reads the ACLs, service configuration, inbound rule, API, web assets, and Flyway state.
It returns a JSON report without including passwords or key material.

Set `DEXLANKA_TEST_ISCC` to a local Inno Setup compiler path to compile the wizard
against fabricated inputs during the Python tests. The Windows API test suite also
parses the deployment scripts in Windows PowerShell 5.1.
Use the [Windows acceptance checklist](../../../docs/workflows/ACCEPTANCE.md#windows-installation-acceptance-v44)
for the checks that require an installation.
