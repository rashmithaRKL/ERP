#Requires -Version 5.1
<#
.SYNOPSIS
    Makes an encrypted, verified backup of the DexLanka ERP database (V35). Run daily by the scheduled task.

.DESCRIPTION
    Calls the server tool in the application jar, which:
      * opens one REPEATABLE READ snapshot as the read-only backup role, exports it, reads the Flyway schema version
        and exact row counts of every table in it, and runs pg_dump --format=custom --snapshot=<that snapshot>;
      * streams the dump straight into AES-256-GCM encryption (a new random data key per backup, wrapped with the
        owner's RSA public key from dexlanka.backup.publicKeyFile): no unencrypted dump is ever written to disk;
      * writes dexlanka-<UTC time>-<label>.dlbk and its .manifest.json (versions, snapshot time, sizes, SHA-256,
        key id, row counts), re-reads the file and verifies checksum, size, header and key id;
      * records the run in the status file (dexlanka.backup.statusFile) that Administration -> Backups shows, and
        for daily backups applies retention (keepDaily / keepWeekly).
    Exit code 0 on success, 1 on failure (the failure is recorded in the status file whenever the tool could start).

.PARAMETER Label
    daily (default; subject to retention), manual, pre-upgrade or pre-restore (never deleted automatically).
#>
[CmdletBinding()]
param(
    [string]$ConfigFile = $(if ($env:DEXLANKA_CONFIG) { $env:DEXLANKA_CONFIG } else { Join-Path $env:ProgramData 'DexLankaERP\config\dexlanka.json' }),
    [ValidatePattern('^[a-z][a-z0-9-]{0,30}$')][string]$Label = 'daily',
    [switch]$SkipRetention
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force

try {
    $config = Read-ErpConfig $ConfigFile
    $logFile = Get-ErpValue $config 'backup.logFile'
    if ($logFile) { Set-ErpLogFile (ConvertTo-ErpWindowsPath $logFile) }
    Write-ErpLog "Backup ($Label) started" 'STEP'
    $toolArgs = @('--label', $Label)
    if ($SkipRetention) { $toolArgs += '--skip-retention' }
    $r = Invoke-ErpServerTool -Config $config -Command backup -ArgumentList $toolArgs
    Write-ErpLog ("Backup finished: {0} ({1:N0} bytes, schema {2}, verified {3})" -f $r.file, $r.backup.encryptedBytes, $r.backup.schemaVersion, $r.backup.verification.level) 'STEP'
    if ($r.PSObject.Properties['retention'] -and $r.retention) { Write-ErpLog ("Retention kept {0}, removed {1}" -f @($r.retention.kept).Count, @($r.retention.deleted).Count) }
    # Write the result for callers (Update-ErpServer.ps1, Restore-ErpDatabase.ps1, the installer).
    $r | ConvertTo-Json -Depth 8 -Compress
    exit 0
} catch {
    Write-ErpLog "Backup FAILED: $($_.Exception.Message)" 'ERROR'
    exit 1
}
