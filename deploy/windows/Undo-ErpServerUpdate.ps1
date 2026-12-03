#Requires -Version 5.1
<#
.SYNOPSIS
    Rolls an upgrade back (V35): the previous application files and the database as it was before the upgrade.

.DESCRIPTION
    Uses the state of Update-ErpServer.ps1 (upgrades\<UpgradeId>\state.json). Steps, logged in rollback.json and
    each safe to repeat:
      1. stop-api    stop the API service
      2. files       put upgrades\<id>\previous\erp-api.jar back
      3. database    with the rollback copy <db>_pre_<id> (made by the upgrade): rename the upgraded database to
                     <db>_failed_<id> and the copy to <db> (seconds, no private key needed). Without the copy, give
                     -PrivateKeyFile: the encrypted pre-upgrade backup is restored with Restore-ErpDatabase.ps1
                     -ReplaceLive (which first backs up the failed state).
      4. grants      re-apply privileges
      5. start-api / health
    Nothing is dropped: the failed database stays as <db>_failed_<id> for analysis.
#>
[CmdletBinding()]
param(
    [string]$ConfigFile = $(if ($env:DEXLANKA_CONFIG) { $env:DEXLANKA_CONFIG } else { Join-Path $env:ProgramData 'DexLankaERP\config\dexlanka.json' }),
    [Parameter(Mandatory)][ValidatePattern('^\d{8}_\d{6}$')][string]$UpgradeId,
    [string]$PrivateKeyFile = $null,
    [string]$PassphraseFile = $null,
    [int]$HealthTimeoutSeconds = 300
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force

$config = Read-ErpConfig $ConfigFile
$names = Get-ErpRoleNames $config
$appJar = Get-ErpPath $config 'appJar'
$dir = Join-Path (Get-ErpPath $config 'upgrades.dir') $UpgradeId
$stateFile = Join-Path $dir 'state.json'
if (-not (Test-Path -LiteralPath $stateFile)) { throw "No upgrade $UpgradeId (missing $stateFile)" }
$upgrade = [System.IO.File]::ReadAllText($stateFile) | ConvertFrom-Json
Set-ErpLogFile (Join-Path $dir 'rollback.log')
$rollbackFile = Join-Path $dir 'rollback.json'
$iso = { (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ') }
if (Test-Path -LiteralPath $rollbackFile) { $rb = [System.IO.File]::ReadAllText($rollbackFile) | ConvertFrom-Json }
else { $rb = [pscustomobject]@{ upgradeId = $UpgradeId; startedAt = (& $iso); done = [pscustomobject]@{}; result = 'RUNNING'; message = $null } }
function Save-Rollback { [System.IO.File]::WriteAllText($rollbackFile, ($rb | ConvertTo-Json -Depth 5), (New-Object System.Text.UTF8Encoding $false)) }
function Invoke-RollbackStep([string]$Name, [scriptblock]$Block) {
    if ($rb.done.PSObject.Properties[$Name]) { Write-ErpLog "${Name}: already done"; return }
    Write-ErpLog $Name 'STEP'
    $detail = & $Block
    if ($detail) { Write-ErpLog "  $detail" }
    $rb.done | Add-Member -NotePropertyName $Name -NotePropertyValue (& $iso) -Force
    Save-Rollback
}
Save-Rollback

try {
    Invoke-RollbackStep 'stop-api' { Stop-ErpApi -Config $config; 'API stopped' }
    Invoke-RollbackStep 'files' {
        $previous = Join-Path $dir 'previous\erp-api.jar'
        if (-not (Test-Path -LiteralPath $previous)) { return 'the upgrade never replaced the application files' }
        Copy-Item -LiteralPath $previous -Destination "$appJar.rollback" -Force
        Move-Item -LiteralPath "$appJar.rollback" -Destination $appJar -Force
        "previous application restored ($($upgrade.previousVersion))"
    }
    Invoke-RollbackStep 'database' {
        $hasCopy = Test-ErpDatabaseExists $config $upgrade.snapshotDatabase
        if (-not $hasCopy -and -not $upgrade.done.PSObject.Properties['migrate']) { return 'no migration ran: the database is unchanged' }
        if ($hasCopy) {
            $failed = "$($names.Database)_failed_$UpgradeId"
            Stop-ErpDatabaseSessions $config $names.Database
            if (-not (Test-ErpDatabaseExists $config $failed)) {
                Invoke-ErpPsql -Config $config -Sql ('ALTER DATABASE "{0}" RENAME TO "{1}";' -f $names.Database, $failed) | Out-Null
            }
            Stop-ErpDatabaseSessions $config $upgrade.snapshotDatabase
            Invoke-ErpPsql -Config $config -Sql ('ALTER DATABASE "{0}" RENAME TO "{1}";' -f $upgrade.snapshotDatabase, $names.Database) | Out-Null
            return "rollback copy is live again; the upgraded database is kept as $failed"
        }
        if (-not $PrivateKeyFile) { throw "The rollback copy $($upgrade.snapshotDatabase) is gone: give -PrivateKeyFile to restore the pre-upgrade backup $($upgrade.preUpgradeBackup)" }
        $restore = Join-Path $PSScriptRoot 'Restore-ErpDatabase.ps1'
        $restoreArgs = @{ ConfigFile = $config.ConfigFile; BackupFile = [string]$upgrade.preUpgradeBackup; PrivateKeyFile = $PrivateKeyFile; ReplaceLive = $true; SkipApiCheck = $true }
        if ($PassphraseFile) { $restoreArgs.PassphraseFile = $PassphraseFile }
        & $restore @restoreArgs
        if ($LASTEXITCODE -ne 0) { throw 'Restoring the pre-upgrade backup failed (see its report under drills)' }
        "pre-upgrade backup restored into $($names.Database)"
    }
    Invoke-RollbackStep 'grants' { Invoke-ErpGrants -Config $config -Database $names.Database; 'privileges re-applied' }
    Invoke-RollbackStep 'start-api' { $script:api = Start-ErpApi -Config $config; 'API started' }
    Invoke-RollbackStep 'health' {
        $p = Get-Variable -Name api -Scope Script -ValueOnly -ErrorAction SilentlyContinue
        $s = Wait-ErpHealth -Url ([string](Get-ErpValue $config 'api.healthUrl' 'http://127.0.0.1:8080/api/health')) -TimeoutSeconds $HealthTimeoutSeconds -Process $p
        "healthy after $s s"
    }
    $rb.result = 'SUCCEEDED'
    $rb.message = "Rolled back to $($upgrade.previousVersion)"
    Save-Rollback
    Write-ErpLog $rb.message 'STEP'
    exit 0
} catch {
    $rb.result = 'FAILED'
    $rb.message = $_.Exception.Message
    Save-Rollback
    Write-ErpLog "Rollback of $UpgradeId FAILED: $($_.Exception.Message)" 'ERROR'
    exit 1
}
