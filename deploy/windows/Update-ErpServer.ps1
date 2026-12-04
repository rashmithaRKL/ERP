#Requires -Version 5.1
<#
.SYNOPSIS
    Upgrades the DexLanka ERP application in place, with a pre-upgrade backup and a fast rollback point (V35).

.DESCRIPTION
    Steps, each logged and recorded in upgrades\<UpgradeId>\state.json; re-running with the same -UpgradeId resumes
    after the last completed step (every step is also safe to repeat):
      1. preflight   the new jar exists and reports its version; PostgreSQL answers; free disk space for a copy
      2. backup      an encrypted, verified backup labelled pre-upgrade (kept until an administrator removes it)
      3. stop-api    stop the API service (no writes from here on)
      4. snapshot    CREATE DATABASE <db>_pre_<id> TEMPLATE <db>: a local copy for a rollback without the
                     owner's private key (dropped by an administrator once the upgrade is accepted)
      5. swap        keep the current erp-api.jar in upgrades\<id>\previous, put the new one in place
      6. migrate     Flyway migrations of the new application as the schema owner (the API never migrates: it
                     runs as the least-privilege runtime role and only validates)
      7. grants      re-apply role privileges to new tables
      8. start-api   start the API service
      9. health      wait for GET /api/health = UP
    If a step fails the upgrade stops and prints the rollback command (Undo-ErpServerUpdate.ps1), or runs it with
    -RollbackOnFailure. The installer passes a JAR containing both the API and web app and sets -VerifyWeb.

.EXAMPLE
    .\Update-ErpServer.ps1 -NewAppJar D:\DexLankaERP-0.2.0\app\erp-api.jar
#>
[CmdletBinding()]
param(
    [string]$ConfigFile = $(if ($env:DEXLANKA_CONFIG) { $env:DEXLANKA_CONFIG } else { Join-Path $env:ProgramData 'DexLankaERP\config\dexlanka.json' }),
    [string]$NewAppJar = $null,
    [ValidatePattern('^\d{8}_\d{6}$')][string]$UpgradeId = $null,
    [int]$HealthTimeoutSeconds = 300,
    [switch]$RollbackOnFailure,
    [switch]$VerifyWeb
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force

$config = Read-ErpConfig $ConfigFile
$names = Get-ErpRoleNames $config
$appJar = Get-ErpPath $config 'appJar'
if (-not $UpgradeId) { $UpgradeId = (Get-Date).ToString('yyyyMMdd_HHmmss') }
$dir = Join-Path (Get-ErpPath $config 'upgrades.dir') $UpgradeId
New-Item -ItemType Directory -Path (Join-Path $dir 'previous') -Force | Out-Null
Set-ErpLogFile (Join-Path $dir 'upgrade.log')
$stateFile = Join-Path $dir 'state.json'
$iso = { (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ') }

if (Test-Path -LiteralPath $stateFile) {
    $state = [System.IO.File]::ReadAllText($stateFile) | ConvertFrom-Json
    if ($state.result -eq 'SUCCEEDED') { Write-ErpLog "Upgrade $UpgradeId already succeeded"; exit 0 }
    if (-not $NewAppJar) { $NewAppJar = [string]$state.newAppJar }
    Write-ErpLog "Resuming upgrade $UpgradeId" 'STEP'
} else {
    if (-not $NewAppJar) { throw 'Give -NewAppJar (the new erp-api.jar)' }
    $state = [pscustomobject]@{ id = $UpgradeId; startedAt = (& $iso); newAppJar = (Resolve-Path -LiteralPath $NewAppJar).ProviderPath
        newSha256 = $null; previousVersion = $null; newVersion = $null; preUpgradeBackup = $null
        snapshotDatabase = "$($names.Database)_pre_$UpgradeId"; done = [pscustomobject]@{}; result = 'RUNNING'; message = $null }
}
$NewAppJar = (Resolve-Path -LiteralPath $NewAppJar).ProviderPath
function Save-State { [System.IO.File]::WriteAllText($stateFile, ($state | ConvertTo-Json -Depth 6), (New-Object System.Text.UTF8Encoding $false)) }
function Invoke-UpgradeStep([string]$Name, [scriptblock]$Block) {
    if ($state.done.PSObject.Properties[$Name]) { Write-ErpLog "${Name}: already done ($($state.done.$Name))"; return }
    Write-ErpLog $Name 'STEP'
    $detail = & $Block
    if ($detail) { Write-ErpLog "  $detail" }
    $state.done | Add-Member -NotePropertyName $Name -NotePropertyValue (& $iso) -Force
    Save-State
}
Save-State

try {
    Invoke-UpgradeStep 'preflight' {
        $new = Invoke-ErpServerTool -Config $config -Command version -AppJar $NewAppJar
        $old = Invoke-ErpServerTool -Config $config -Command version
        $state.newVersion = [string]$new.appVersion
        $state.previousVersion = [string]$old.appVersion
        $state.newSha256 = (Get-FileHash -LiteralPath $NewAppJar -Algorithm SHA256).Hash
        Start-ErpPostgres $config
        $size = [long](Invoke-ErpPsql -Config $config -Sql ("SELECT pg_database_size('{0}');" -f $names.Database))[0]
        $drive = [System.IO.Path]::GetPathRoot((Get-ErpPath $config 'postgres.dataDir'))
        $free = (New-Object System.IO.DriveInfo($drive)).AvailableFreeSpace
        if ($free -lt (2 * $size + 1GB)) { throw ("Not enough free disk space on {0}: {1:N0} MB free, {2:N0} MB needed for the snapshot copy and backup" -f $drive, ($free / 1MB), ((2 * $size + 1GB) / 1MB)) }
        "upgrading {0} -> {1}; database {2:N0} MB; {3:N0} MB free" -f $state.previousVersion, $state.newVersion, ($size / 1MB), ($free / 1MB)
    }
    Invoke-UpgradeStep 'backup' {
        $b = Invoke-ErpServerTool -Config $config -Command backup -ArgumentList @('--label', 'pre-upgrade', '--skip-retention')
        $state.preUpgradeBackup = [string]$b.file
        "pre-upgrade backup verified: $($b.file)"
    }
    Invoke-UpgradeStep 'stop-api' { Stop-ErpApi -Config $config; 'API stopped' }
    Invoke-UpgradeStep 'snapshot' {
        if (Test-ErpDatabaseExists $config $state.snapshotDatabase) { return "$($state.snapshotDatabase) exists" }
        Stop-ErpDatabaseSessions $config $names.Database
        Invoke-ErpPsql -Config $config -Sql ('CREATE DATABASE "{0}" TEMPLATE "{1}" OWNER "{2}";' -f $state.snapshotDatabase, $names.Database, $names.Owner) | Out-Null
        "rollback copy $($state.snapshotDatabase) created"
    }
    Invoke-UpgradeStep 'swap' {
        $previous = Join-Path $dir 'previous\erp-api.jar'
        if (-not (Test-Path -LiteralPath $previous)) { Copy-Item -LiteralPath $appJar -Destination $previous }
        if ((Get-FileHash -LiteralPath $appJar -Algorithm SHA256).Hash -ne $state.newSha256) {
            Copy-Item -LiteralPath $NewAppJar -Destination "$appJar.new" -Force
            Move-Item -LiteralPath "$appJar.new" -Destination $appJar -Force
        }
        "previous jar kept in $previous; new jar installed"
    }
    Invoke-UpgradeStep 'migrate' {
        $m = Invoke-ErpServerTool -Config $config -Command migrate
        "$($m.migrationsExecuted) migration(s); schema version $($m.schemaVersion)"
    }
    Invoke-UpgradeStep 'grants' { Invoke-ErpGrants -Config $config -Database $names.Database; 'privileges re-applied' }
    Invoke-UpgradeStep 'start-api' { $script:api = Start-ErpApi -Config $config; 'API started' }
    Invoke-UpgradeStep 'health' {
        $p = Get-Variable -Name api -Scope Script -ValueOnly -ErrorAction SilentlyContinue
        $url = [string](Get-ErpValue $config 'api.healthUrl' 'http://127.0.0.1:8080/api/health')
        $s = Wait-ErpHealth -Url $url -TimeoutSeconds $HealthTimeoutSeconds -Process $p
        if ($VerifyWeb) { Assert-ErpPackagedWeb -HealthUrl $url }
        "healthy after $s s"
    }
    $state.result = 'SUCCEEDED'
    $state.message = "Upgraded to $($state.newVersion). After acceptance drop the rollback copy: DROP DATABASE `"$($state.snapshotDatabase)`";"
    Save-State
    Write-ErpLog $state.message 'STEP'
    exit 0
} catch {
    $state.result = 'FAILED'
    $state.message = $_.Exception.Message
    Save-State
    Write-ErpLog "Upgrade $UpgradeId FAILED: $($_.Exception.Message)" 'ERROR'
    $undo = Join-Path $PSScriptRoot 'Undo-ErpServerUpdate.ps1'
    if ($RollbackOnFailure -and $state.done.PSObject.Properties['stop-api']) {
        Write-ErpLog 'Rolling back' 'STEP'
        & $undo -ConfigFile $config.ConfigFile -UpgradeId $UpgradeId
    } else {
        Write-ErpLog "To roll back: & '$undo' -UpgradeId $UpgradeId" 'WARN'
    }
    exit 1
}
