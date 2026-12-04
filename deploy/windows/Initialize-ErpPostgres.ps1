#Requires -Version 5.1
<#
.SYNOPSIS
    Creates or re-applies the hardened PostgreSQL 17 cluster of a DexLanka ERP installation (V35).

.DESCRIPTION
    Uses only the PostgreSQL programs in dexlanka.postgres.bin (TODO(V44): bundled by the installer; nothing is
    downloaded) and only the data folder in dexlanka.postgres.dataDir. It never touches another PostgreSQL
    installation, service, port or data folder. Every step is idempotent:

      1. initdb (only when the data folder is empty): UTF-8, data checksums, scram-sha-256 for every connection,
         ICU collation (dexlanka.postgres.localeProvider/icuLocale), the superuser password from its secret file
         (--pwfile, never on the command line).
      2. dexlanka.conf (included from postgresql.conf): listen on localhost, port, scram password encryption,
         optional SSL, logging to logs\postgresql (7 daily files), connection/lock/slow-statement logging.
      3. pg_hba.conf: localhost only, scram-sha-256 only, never "trust"; optionally one explicit LAN subnet for the
         runtime role (hostssl when SSL is on).
      4. Start (the Windows service when registered, otherwise pg_ctl).
      5. Roles and database (sql\roles.sql, with SCRAM verifiers computed here, so no plain password reaches the
         server) and privileges (sql\grants.sql).
      6. Unless -NoService: register the "dexlanka-postgresql" Windows service (pg_ctl register, automatic start)
         under the virtual account "NT SERVICE\dexlanka-postgresql" (no password to manage; it can only reach its
         own data and log folders), grant it its folders and start it. Requires an elevated PowerShell.

.PARAMETER NoService
    Do not register a Windows service (development and restore drills on a throwaway cluster).

.PARAMETER Migrate
    After the roles exist, apply this application's Flyway migrations as the schema owner (the server tool in
    dexlanka.appJar) and re-apply the privileges: the first installation needs this before the API's first start,
    because the API runs as the runtime role and never migrates.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$ConfigFile,
    [switch]$NoService,
    [switch]$Migrate,
    [switch]$ManagedInstall
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force

$config = Read-ErpConfig $ConfigFile
$dataRoot = Get-ErpPath $config 'installation.dataRoot'
Set-ErpLogFile (Join-Path $dataRoot 'logs\postgres-setup.log')
$names = Get-ErpRoleNames $config
$data = Get-ErpPath $config 'postgres.dataDir'
$port = [int](Get-ErpValue $config 'postgres.port' 5432)
$listen = [string](Get-ErpValue $config 'postgres.listenAddresses' 'localhost')
$lan = [string](Get-ErpValue $config 'postgres.lanSubnet' '')
$sslCert = [string](Get-ErpValue $config 'postgres.sslCertFile' '')
$sslKey = [string](Get-ErpValue $config 'postgres.sslKeyFile' '')
$logDir = (Join-Path $dataRoot 'logs\postgresql').Replace('\', '/')
$serviceName = [string](Get-ErpValue $config 'postgres.serviceName' 'dexlanka-postgresql')
$account = [string](Get-ErpValue $config 'postgres.serviceAccount' "NT SERVICE\$serviceName")

function Register-PostgresService {
    if (-not (Test-ErpElevated)) { throw 'Registering the PostgreSQL service requires elevated PowerShell.' }
    if (-not (Get-ErpService $serviceName)) {
        Stop-ErpPostgres $config
        Invoke-ErpNative -FilePath (Get-ErpPgProgram $config 'pg_ctl') -ArgumentList @(
            'register', '-N', $serviceName, '-U', $account, '-D', $data, '-S', 'auto', '-w') | Out-Null
    }
    Set-ErpAcl -Path (Join-Path $dataRoot 'data') -Full @($account)
    Set-ErpAcl -Path (Join-Path $dataRoot 'logs\postgresql') -Modify @($account)
    Invoke-ErpNative -FilePath "$env:SystemRoot\System32\sc.exe" -ArgumentList @(
        'failure', $serviceName, 'reset=', '86400', 'actions=', 'restart/60000/restart/60000/restart/300000') | Out-Null
}

function Protect-ManagedInitPaths {
    Set-ErpAcl -Path $pgRoot -Read @($account, 'NT SERVICE\dexlanka-api')
    Set-ErpAcl -Path $data -Full @($account)
    Set-ErpAcl -Path $passwordFile
}

if ($ManagedInstall) {
    if ($NoService -or -not (Test-ErpElevated)) {
        throw 'Managed installation requires an elevated PowerShell and a PostgreSQL service.'
    }
    $pgRoot = Join-Path (Get-ErpPath $config 'installation.programRoot') 'pgsql'
    $passwordFile = Join-Path $dataRoot 'keys\db\postgres.password'
    if ((Get-ErpPath $config 'postgres.bin') -ne (Join-Path $pgRoot 'bin') -or
        $data -ne (Join-Path $dataRoot 'data\pg17') -or
        (Get-ErpPath $config 'postgres.superuserPasswordFile') -ne $passwordFile -or
        $serviceName -ne 'dexlanka-postgresql' -or $account -ne 'NT SERVICE\dexlanka-postgresql') {
        throw 'Managed installation requires the bundled PostgreSQL layout and virtual service account.'
    }
}

if ($listen -notmatch '^[A-Za-z0-9.:,* -]+$') { throw "dexlanka.postgres.listenAddresses is not a list of addresses: $listen" }
if ($listen -match '\*|0\.0\.0\.0|::(?![0-9a-f])') { throw 'Listening on every interface is not allowed; list the server''s LAN address explicitly' }
if ($lan) {
    if ($lan -notmatch '^(\d{1,3}\.){3}\d{1,3}/(\d|[12]\d|3[0-2])$' -and $lan -notmatch '^[0-9a-fA-F:]+/\d{1,3}$') { throw "dexlanka.postgres.lanSubnet must be one subnet in CIDR form (for example 192.168.10.0/24): $lan" }
    if ($lan -match '/0$' -or $lan -match '^0\.0\.0\.0') { throw 'A LAN subnet of /0 would open the database to every network' }
    if ($listen -eq 'localhost') { Write-ErpLog 'lanSubnet is set but listenAddresses is still localhost: add the server''s LAN address to listenAddresses' 'WARN' }
}
$ssl = [bool]($sslCert -and $sslKey)
if (($sslCert -or $sslKey) -and -not $ssl) { throw 'Set both dexlanka.postgres.sslCertFile and sslKeyFile, or neither' }
if ($ssl) {
    foreach ($f in @($sslCert, $sslKey)) { if (-not (Test-Path -LiteralPath (ConvertTo-ErpWindowsPath $f))) { throw "SSL file not found: $f" } }
}

# ---------------------------------------------------------------- 1. initdb
Write-ErpLog "PostgreSQL cluster in $data (port $port)" 'STEP'
if ($ManagedInstall) {
    if (-not (Test-Path -LiteralPath $data)) { New-Item -ItemType Directory -Path $data | Out-Null }
    # Restore the installation ACLs also when resuming after an interrupted initdb.
    Protect-ManagedInitPaths
}
if (Test-Path -LiteralPath (Join-Path $data 'PG_VERSION')) {
    Write-ErpLog 'The cluster exists (PG_VERSION found); initdb skipped'
} else {
    if ((Test-Path -LiteralPath $data) -and (Get-ChildItem -LiteralPath $data -Force | Select-Object -First 1)) { throw "The data folder $data is not empty and holds no cluster; refusing to initialise it" }
    $initdb = @('-D', $data, '-U', (Get-ErpValue $config 'postgres.superuser' 'postgres'), "--pwfile=$(Get-ErpPath $config 'postgres.superuserPasswordFile')",
        '-E', 'UTF8', '--data-checksums', '--auth-host=scram-sha-256', '--auth-local=scram-sha-256')
    switch ([string](Get-ErpValue $config 'postgres.localeProvider' 'icu')) {
        'icu' { $initdb += @('--locale-provider=icu', "--icu-locale=$(Get-ErpValue $config 'postgres.icuLocale' 'en-US')") }
        'builtin' { $initdb += @('--locale-provider=builtin', '--builtin-locale=C.UTF-8') }
        'libc' { }
        default { throw 'dexlanka.postgres.localeProvider is icu, builtin or libc' }
    }
    try {
        if ($ManagedInstall) {
            # PostgreSQL's Windows restricted token disables the Administrators group.
            $operator = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
            Set-ErpAcl -Path $pgRoot -Read @($account, 'NT SERVICE\dexlanka-api', $operator)
            Set-ErpAcl -Path $data -Full @($account, $operator)
            Set-ErpAcl -Path $passwordFile -Read @($operator)
        }
        Invoke-ErpNative -FilePath (Get-ErpPgProgram $config 'initdb') -ArgumentList $initdb -TimeoutSeconds 600 | Out-Null
    } finally {
        if ($ManagedInstall) { Protect-ManagedInitPaths }
    }
    Write-ErpLog 'initdb finished (UTF-8, data checksums, scram-sha-256)'
}

# ---------------------------------------------------------------- 2. dexlanka.conf
$q = { param($v) "'" + ([string]$v).Replace("'", "''") + "'" }
$conf = @(
    '# Managed by DexLanka ERP Initialize-ErpPostgres.ps1 (V35). Overwritten on every run: change dexlanka.postgres.* in',
    '# dexlanka.json and re-run the script instead of editing this file.',
    "listen_addresses = $(& $q $listen)",
    "port = $port",
    "max_connections = $([int](Get-ErpValue $config 'postgres.maxConnections' 50))",
    "shared_buffers = $(& $q (Get-ErpValue $config 'postgres.sharedBuffers' '256MB'))",
    'password_encryption = scram-sha-256',
    "ssl = $(if ($ssl) { 'on' } else { 'off' })"
)
if ($ssl) {
    $conf += "ssl_cert_file = $(& $q $sslCert.Replace('\', '/'))"
    $conf += "ssl_key_file = $(& $q $sslKey.Replace('\', '/'))"
    $conf += "ssl_min_protocol_version = 'TLSv1.2'"
}
$conf += @(
    'logging_collector = on',
    "log_directory = $(& $q $logDir)",
    "log_filename = 'postgresql-%a.log'",
    'log_truncate_on_rotation = on',
    'log_rotation_age = 1d',
    'log_rotation_size = 0',
    "log_line_prefix = '%m [%p] %q%u@%d/%a '",
    'log_connections = on',
    'log_disconnections = on',
    'log_lock_waits = on',
    'log_checkpoints = on',
    "log_statement = 'ddl'",
    'log_min_duration_statement = 5000',
    'log_temp_files = 10240',
    "idle_in_transaction_session_timeout = '15min'"
)
$utf8 = New-Object System.Text.UTF8Encoding $false
[System.IO.File]::WriteAllText((Join-Path $data 'dexlanka.conf'), (($conf -join "`n") + "`n"), $utf8)
$main = Join-Path $data 'postgresql.conf'
$mainText = [System.IO.File]::ReadAllText($main)
if ($mainText -notmatch "(?m)^include = 'dexlanka.conf'") {
    [System.IO.File]::AppendAllText($main, "`n# DexLanka ERP settings (V35)`ninclude = 'dexlanka.conf'`n", $utf8)
}
Write-ErpLog 'dexlanka.conf written and included'

# ---------------------------------------------------------------- 3. pg_hba.conf
$hba = Join-Path $data 'pg_hba.conf'
if (-not (Test-Path -LiteralPath "$hba.initdb")) { Copy-Item -LiteralPath $hba -Destination "$hba.initdb" }
$hbaLines = @(
    '# Managed by DexLanka ERP Initialize-ErpPostgres.ps1 (V35). Local connections only by default; scram-sha-256',
    '# everywhere; never "trust". The LAN line appears only when dexlanka.postgres.lanSubnet is set.',
    '# TYPE   DATABASE  USER  ADDRESS        METHOD',
    'host     all       all   127.0.0.1/32   scram-sha-256',
    'host     all       all   ::1/128        scram-sha-256'
)
if ($lan) {
    $type = 'host'
    if ($ssl) { $type = 'hostssl' } else { Write-ErpLog 'The LAN line uses unencrypted connections: set sslCertFile/sslKeyFile to require SSL' 'WARN' }
    $hbaLines += ('{0,-8} {1}  {2}  {3}  scram-sha-256' -f $type, $names.Database, $names.App, $lan)
}
[System.IO.File]::WriteAllText($hba, (($hbaLines -join "`n") + "`n"), $utf8)
Write-ErpLog 'pg_hba.conf written'

# ---------------------------------------------------------------- 4. start (or reload)
if ($ManagedInstall) { Register-PostgresService }
if (Test-ErpPostgresReady $config) {
    Invoke-ErpPsql -Config $config -Sql 'SELECT pg_reload_conf();' | Out-Null
    Write-ErpLog 'PostgreSQL is running; configuration reloaded (a listen_addresses, port, ssl or shared_buffers change needs a restart)'
} else {
    Start-ErpPostgres $config
}

# ---------------------------------------------------------------- 5. roles, database and privileges
$verifiers = @{
    DEXLANKA_OWNER_VERIFIER  = New-ErpScramVerifier (Get-ErpLogin $config owner).Password
    DEXLANKA_APP_VERIFIER    = New-ErpScramVerifier (Get-ErpLogin $config runtime).Password
    DEXLANKA_BACKUP_VERIFIER = New-ErpScramVerifier (Get-ErpLogin $config backup).Password
}
Invoke-ErpPsql -Config $config -File (Join-Path $PSScriptRoot 'sql\roles.sql') -Environment $verifiers `
    -Variables @{ db = $names.Database; owner = $names.Owner; app = $names.App; backup = $names.Backup } | Out-Null
Write-ErpLog "Roles $($names.Owner) (schema owner), $($names.App) (API), $($names.Backup) (backups) and database $($names.Database) ready"
Invoke-ErpGrants -Config $config -Database $names.Database
$checks = Invoke-ErpPsql -Config $config -Sql "SELECT current_setting('data_checksums') || ' ' || current_setting('password_encryption') || ' ' || current_setting('server_version');"
Write-ErpLog "Server: data checksums / password encryption / version = $($checks[0])"
if ($Migrate) {
    $m = Invoke-ErpServerTool -Config $config -Command migrate
    Invoke-ErpGrants -Config $config -Database $names.Database
    Write-ErpLog "Schema migrated as $($names.Owner): $($m.migrationsExecuted) migration(s), version $($m.schemaVersion)" 'STEP'
}

# ---------------------------------------------------------------- 6. Windows service
if ($NoService) {
    Write-ErpLog 'No Windows service registered (-NoService)'
    return
}
if (-not $ManagedInstall) {
    Register-PostgresService
    Start-ErpPostgres $config
}
Write-ErpLog "PostgreSQL runs as the Windows service $serviceName" 'STEP'
