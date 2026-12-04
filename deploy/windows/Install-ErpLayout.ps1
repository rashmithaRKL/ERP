#Requires -Version 5.1
<#
.SYNOPSIS
    Creates the DexLanka ERP data layout, its access rights, the configuration file and the generated secrets (V35).

.DESCRIPTION
    Program files (read-only binaries) live under -ProgramRoot ("%ProgramFiles%\DexLanka ERP": app\erp-api.jar,
    pgsql\bin, runtime\bin\java.exe, scripts); this script prepares the mutable state under -DataRoot
    ("%ProgramData%\DexLankaERP"):

        config\    dexlanka.json (API + scripts)                SYSTEM, Administrators: full; API account: read
        data\      PostgreSQL cluster (data\pg17)               + PostgreSQL account: full
        logs\      api\ (API: modify), postgresql\ (PostgreSQL: modify), backup.log
        backups\   encrypted backups and manifests              SYSTEM, Administrators only
        status\    backup-status.json                           + API account: read
        keys\      db\ (database passwords), backup-public.pem  SYSTEM, Administrators only
        keys\api\  secrets the API reads (config tree)          + API account: read
        drills\, upgrades\, run\                                SYSTEM, Administrators only

    Inheritance from %ProgramData% is removed everywhere. Re-running is safe: folders and ACLs are re-applied, the
    configuration file is kept (unless -Force) and existing secrets are never replaced (a new two-step sign-in key
    would lock every authenticator out). Run it in an elevated PowerShell; V44's installer calls it with these
    parameters.

.PARAMETER OperatorAccount
    Optional extra account with full control (for example a named backup operator; drills use the current user).

.EXAMPLE
    .\Install-ErpLayout.ps1 -BootstrapEmail owner@example.lk
#>
[CmdletBinding()]
param(
    [string]$DataRoot = (Join-Path $env:ProgramData 'DexLankaERP'),
    [string]$ProgramRoot = (Join-Path $env:ProgramFiles 'DexLanka ERP'),
    [string]$PgBin = $null,
    [string]$JavaExe = $null,
    [int]$PgPort = 5432,
    [int]$ApiPort = 8080,
    [string]$BootstrapEmail = '',
    [string]$ApiServiceAccount = 'NT SERVICE\dexlanka-api',
    [string]$PgServiceAccount = 'NT SERVICE\dexlanka-postgresql',
    [string]$OperatorAccount = $null,
    [switch]$Force
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force

if (-not $PgBin) { $PgBin = Join-Path $ProgramRoot 'pgsql\bin' }       # TODO(V44): bundled PostgreSQL 17
if (-not $JavaExe) { $JavaExe = Join-Path $ProgramRoot 'runtime\bin\java.exe' } # TODO(V44): bundled Java 21
# The email is substituted into JSON text and read by Spring: no backslash, quote, $ placeholder or control character.
if ($BootstrapEmail -and $BootstrapEmail -notmatch '^[^@\s"\\${}\p{Cc}]+@[^@\s"\\${}\p{Cc}]+\z') { throw 'BootstrapEmail is not an email address' }
if (-not (Test-ErpElevated)) { Write-ErpLog 'Not running elevated: ACLs can only be set on folders you own (drills and development).' 'WARN' }

Set-ErpLogFile (Join-Path $DataRoot 'logs\install.log')
Write-ErpLog "Preparing $DataRoot" 'STEP'

$folders = 'config', 'data', 'logs', 'logs\api', 'logs\postgresql', 'backups', 'status', 'keys', 'keys\api', 'keys\db', 'drills', 'upgrades', 'run'
foreach ($f in $folders) {
    $p = Join-Path $DataRoot $f
    if (-not (Test-Path -LiteralPath $p)) { New-Item -ItemType Directory -Path $p -Force | Out-Null }
}

# Service accounts that do not exist yet cannot be granted; "NT SERVICE\..." virtual accounts resolve before the
# service exists. A named account that is missing is skipped with a warning (re-run after creating it).
function Get-Account([string]$Account) {
    if (-not $Account) { return $null }
    try { [void](Resolve-ErpAccountSid $Account); return $Account }
    catch { Write-ErpLog "Account $Account could not be resolved; re-run this script after creating it" 'WARN'; return $null }
}
$api = Get-Account $ApiServiceAccount
$pg = Get-Account $PgServiceAccount
$operator = Get-Account $OperatorAccount
$full = @($operator) | Where-Object { $_ }

Write-ErpLog 'Applying access rights' 'STEP'
Set-ErpAcl -Path $DataRoot -Full $full
Set-ErpAcl -Path (Join-Path $DataRoot 'config') -Full $full -Read @($api)
Set-ErpAcl -Path (Join-Path $DataRoot 'data') -Full (@($full) + @($pg))
Set-ErpAcl -Path (Join-Path $DataRoot 'logs') -Full $full
Set-ErpAcl -Path (Join-Path $DataRoot 'logs\api') -Full $full -Modify @($api)
Set-ErpAcl -Path (Join-Path $DataRoot 'logs\postgresql') -Full $full -Modify @($pg)
Set-ErpAcl -Path (Join-Path $DataRoot 'status') -Full $full -Read @($api)
Set-ErpAcl -Path (Join-Path $DataRoot 'keys\api') -Full $full -Read @($api)
foreach ($f in 'backups', 'keys', 'keys\db', 'drills', 'upgrades', 'run') { Set-ErpAcl -Path (Join-Path $DataRoot $f) -Full $full }

Write-ErpLog 'Writing the configuration file' 'STEP'
$configFile = Join-Path $DataRoot 'config\dexlanka.json'
if ((Test-Path -LiteralPath $configFile) -and -not $Force) {
    Write-ErpLog "Keeping the existing $configFile (use -Force to rewrite it from the template)"
} else {
    $json = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot 'templates\dexlanka.json'))
    $values = [ordered]@{
        '{{DATA_ROOT}}'                     = $DataRoot.Replace('\', '/')
        '{{PROGRAM_ROOT}}'                  = $ProgramRoot.Replace('\', '/')
        '{{PG_BIN}}'                        = $PgBin.Replace('\', '/')
        '{{JAVA_EXE}}'                      = $JavaExe.Replace('\', '/')
        '{{PG_PORT}}'                       = [string]$PgPort
        '{{API_PORT}}'                      = [string]$ApiPort
        '{{BOOTSTRAP_EMAIL}}'               = $BootstrapEmail
        'NT SERVICE\\dexlanka-api'          = $ApiServiceAccount.Replace('\', '\\')
        'NT SERVICE\\dexlanka-postgresql'   = $PgServiceAccount.Replace('\', '\\')
    }
    foreach ($key in $values.Keys) { $json = $json.Replace($key, $values[$key]) }
    [void]($json | ConvertFrom-Json) # never write an invalid file
    [System.IO.File]::WriteAllText($configFile, $json, (New-Object System.Text.UTF8Encoding $false))
    Write-ErpLog "Wrote $configFile"
}

Write-ErpLog 'Generating secrets that do not exist yet' 'STEP'
$secrets = [ordered]@{
    'keys\db\postgres.password'           = { New-ErpSecret }
    'keys\db\owner.password'              = { New-ErpSecret }
    'keys\db\backup.password'             = { New-ErpSecret }
    'keys\api\spring.datasource.password' = { New-ErpSecret }
    'keys\api\app.mfa.encryption-key'     = { New-ErpMfaKey }
}
foreach ($name in $secrets.Keys) {
    $path = Join-Path $DataRoot $name
    if (Write-ErpSecretFile -Path $path -Value (& $secrets[$name])) { Write-ErpLog "Created $name" } else { Write-ErpLog "Kept existing $name" }
}

Write-ErpLog 'Layout ready.' 'STEP'
Write-ErpLog "Next: Initialize-ErpPostgres.ps1 -ConfigFile `"$configFile`"; then put the owner's backup public key at keys\backup-public.pem (New-ErpBackupKey.ps1) and run Register-ErpBackupTask.ps1."
Write-ErpLog "Custody: copy keys\api\app.mfa.encryption-key to the owner's offline key store now (see OPERATIONS.md, Key custody)."
