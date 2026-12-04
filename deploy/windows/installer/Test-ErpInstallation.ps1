#Requires -Version 5.1
#Requires -RunAsAdministrator
<#
.SYNOPSIS
    Checks a managed Windows ERP installation and returns a JSON acceptance report.
.DESCRIPTION
    Reads service registration, TCP bindings, the firewall rule, HTTP responses and Flyway status.
    RequireBackup checks the scheduled task and verifies the latest successful encrypted backup.
    ExpectBootstrapPassword checks the initial password ACL without reading its contents.
#>
[CmdletBinding()]
param(
    [string]$ConfigFile = (Join-Path $env:ProgramData 'DexLankaERP\config\dexlanka.json'),
    [string]$ExpectedSchema = '',
    [switch]$RequireBackup,
    [switch]$ExpectBootstrapPassword
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
$windows = Split-Path -Parent $PSScriptRoot
Import-Module (Join-Path $windows 'DexLankaErp.psm1') -Force
. (Join-Path $windows 'ErpApiBinding.ps1')

function Assert-FileAccess {
    param([string]$Path, [string[]]$Accounts)
    $expected = @('S-1-5-18', 'S-1-5-32-544') + @($Accounts | ForEach-Object { Resolve-ErpAccountSid $_ })
    $acl = Get-Acl -LiteralPath $Path
    $rules = $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])
    $actual = @($rules | Where-Object AccessControlType -eq 'Allow' | ForEach-Object { $_.IdentityReference.Value })
    if (($actual | Where-Object { $_ -notin $expected }) -or ($expected | Where-Object { $_ -notin $actual })) {
        throw "Unexpected access principals on $Path."
    }
}

function Get-ListeningAddresses {
    param([int]$Port)
    Get-NetTCPConnection -LocalPort $Port -State Listen | ForEach-Object {
        $address = [Net.IPAddress]::Parse($_.LocalAddress)
        if ($address.IsIPv4MappedToIPv6) { $address = $address.MapToIPv4() }
        $address.ToString()
    }
}

$config = Read-ErpConfig $ConfigFile
$binding = Get-ErpApiBinding $config
$program = Get-ErpPath $config 'installation.programRoot'
$data = Get-ErpPath $config 'installation.dataRoot'
$apiName = 'dexlanka-api'
$pgName = 'dexlanka-postgresql'
$api = Get-CimInstance Win32_Service -Filter "Name='$apiName'"
$pg = Get-CimInstance Win32_Service -Filter "Name='$pgName'"
$wrapper = Join-Path $program 'service\dexlanka-api.exe'
$pgCtl = Get-ErpPgProgram $config 'pg_ctl'
$cluster = Get-ErpPath $config 'postgres.dataDir'
if (-not $api -or $api.State -ne 'Running' -or $api.StartMode -ne 'Auto' -or
    $api.StartName -ne "NT SERVICE\$apiName" -or $api.PathName -ne ('"' + $wrapper + '"') -or
    $pgName -notin (Get-Service -Name $apiName).ServicesDependedOn.Name) {
    throw 'The API service needs the bundled wrapper, its virtual account and an automatic PostgreSQL dependency.'
}
if (-not $pg -or $pg.State -ne 'Running' -or $pg.StartMode -ne 'Auto' -or
    $pg.StartName -ne "NT SERVICE\$pgName" -or $pg.PathName -notmatch ('^"?{0}"?\s' -f [regex]::Escape($pgCtl)) -or
    $pg.PathName -notmatch ('(?:^|\s)-D\s+"?{0}"?(?:\s|$)' -f [regex]::Escape($cluster))) {
    throw 'The PostgreSQL service needs the bundled binaries, the installation cluster and its virtual account.'
}

$pgPort = [int](Get-ErpValue $config 'postgres.port')
if (((Get-ListeningAddresses -Port $pgPort) | Where-Object { $_ -notin @('127.0.0.1', '::1') }) -or
    ((Get-ListeningAddresses -Port $binding.Port) | Where-Object { $_ -ne $binding.Address })) {
    throw 'PostgreSQL must listen on loopback and the API on its configured address.'
}
$apiProcessId = (Get-NetTCPConnection -LocalPort $binding.Port -State Listen | Select-Object -First 1).OwningProcess
if ((Get-Process -Id $apiProcessId).Path -ne (Get-ErpJava $config)) {
    throw 'The API port is held by a process other than the bundled Java executable.'
}

$rule = Get-NetFirewallRule -PolicyStore PersistentStore -Name 'DexLankaERP-Api-Https-Lan' -ErrorAction SilentlyContinue
if ($binding.LanSubnet) {
    if (-not $rule -or $rule.Enabled -ne 'True' -or $rule.Direction -ne 'Inbound' -or $rule.Action -ne 'Allow' -or
        $rule.EdgeTraversalPolicy -ne 'Block' -or [string]$rule.Profile -notin @('Domain, Private', 'Private, Domain')) {
        throw 'The LAN API requires a Domain and Private inbound HTTPS rule.'
    }
    $addresses = $rule | Get-NetFirewallAddressFilter
    $ports = $rule | Get-NetFirewallPortFilter
    $application = $rule | Get-NetFirewallApplicationFilter
    if (($addresses.LocalAddress -join ',') -ne $binding.Address -or
        ($addresses.RemoteAddress -join ',') -ne $binding.LanSubnet -or
        ($ports.LocalPort -join ',') -ne [string]$binding.Port -or
        $ports.Protocol -notin @('TCP', '6') -or $application.Program -ne (Get-ErpJava $config)) {
        throw 'The LAN firewall must limit the address, client subnet, TCP port and program to the configured API.'
    }
} elseif ($rule) {
    throw 'Single-PC installations should have no managed LAN firewall rule.'
}

$healthUrl = [string](Get-ErpValue $config 'api.healthUrl')
$origin = ([uri]$healthUrl).GetLeftPart([UriPartial]::Authority)
[void](Wait-ErpHealth -Url $healthUrl -TimeoutSeconds 30)
$page = Invoke-WebRequest -Uri "$origin/" -UseBasicParsing -TimeoutSec 15 -MaximumRedirection 0
if ($page.Content -notmatch 'id="root"' -or $page.Headers['Cache-Control'] -notlike '*no-store*' -or
    $page.Headers['Content-Security-Policy'] -notlike '*frame-ancestors*' -or
    $page.Content -notmatch 'src="(/assets/[^"/]+[.]js)"') {
    throw 'The installation did not return the packaged HTML shell and its cache and security headers.'
}
$asset = Invoke-WebRequest -Uri ($origin + $Matches[1]) -UseBasicParsing -TimeoutSec 15 -MaximumRedirection 0
if ($asset.Headers['Cache-Control'] -notlike '*immutable*' -or
    $asset.Headers['X-Content-Type-Options'] -ne 'nosniff') {
    throw 'The packaged JavaScript asset is missing immutable caching or nosniff.'
}
$anonymousStatus = 200
try {
    [void](Invoke-WebRequest -Uri "$origin/api/state" -UseBasicParsing -TimeoutSec 15 -MaximumRedirection 0)
} catch {
    if (-not $_.Exception.Response) { throw }
    $anonymousStatus = [int]$_.Exception.Response.StatusCode
}
if ($anonymousStatus -ne 401) { throw "Anonymous state returned HTTP $anonymousStatus instead of 401." }

$schema = Invoke-ErpServerTool -Config $config -Command validate
if ($schema.pending -ne 0 -or ($ExpectedSchema -and $schema.schemaVersion -ne $ExpectedSchema)) {
    throw "Unexpected Flyway state: version $($schema.schemaVersion), pending $($schema.pending)."
}

Assert-FileAccess -Path $cluster -Accounts @("NT SERVICE\$pgName")
Assert-FileAccess -Path (Get-ErpPath $config 'postgres.superuserPasswordFile')
if ($ExpectBootstrapPassword) {
    Assert-FileAccess -Path (Join-Path $data 'keys\api\app.bootstrap-password') -Accounts @("NT SERVICE\$apiName")
}

$backupVerification = $null
if ($RequireBackup) {
    $task = Get-ScheduledTask -TaskName (Get-ErpValue $config 'backup.taskName')
    $backupScript = Join-Path $program 'scripts\Backup-ErpDatabase.ps1'
    if ($task.State -eq 'Disabled' -or (Resolve-ErpAccountSid $task.Principal.UserId) -ne 'S-1-5-18' -or
        -not ([string]$task.Actions.Arguments).Contains($backupScript)) {
        throw 'The daily backup task must run the installed backup script as SYSTEM.'
    }
    $status = [IO.File]::ReadAllText((Get-ErpPath $config 'backup.statusFile')) | ConvertFrom-Json
    $verification = Invoke-ErpServerTool -Config $config -Command verify -ArgumentList @(
        '--file', [string]$status.lastSuccess.file, '--public-key', (Get-ErpPath $config 'backup.publicKeyFile'))
    $backupVerification = $verification.verification.level
}

[pscustomobject]@{
    mode = if ($binding.LanSubnet) { 'LAN' } else { 'SINGLE_PC' }
    origin = $origin
    schemaVersion = $schema.schemaVersion
    pendingMigrations = $schema.pending
    anonymousStateStatus = $anonymousStatus
    bootstrapPasswordAclChecked = [bool]$ExpectBootstrapPassword
    backupVerification = $backupVerification
} | ConvertTo-Json
