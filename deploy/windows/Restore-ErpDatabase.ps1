#Requires -Version 5.1
<#
.SYNOPSIS
    Restores an encrypted DexLanka ERP backup into a NEW database, checks it, and optionally runs it as a timed
    restore drill or swaps it in for the live database (V35).

.DESCRIPTION
    Steps (each timed and written to the report):
      1. (only -ReplaceLive) a pre-restore backup of the live database;
      2. create the target database (never an existing non-empty one; by default dexlanka_restore_<time> or,
         for a drill, dexlanka_drill_<time>);
      3. decrypt and restore: the server tool checks the backup's SHA-256 against its manifest, then decrypts it
         chunk by chunk (each chunk authenticated before it is used) straight into pg_restore --single-transaction
         as the schema owner; any failure aborts pg_restore before it commits. No decrypted dump touches the disk;
      4. re-apply the role privileges (sql\grants.sql);
      5. Flyway validation of the restored schema against this application's migrations (pending migrations of a
         newer application are applied as the schema owner and reported);
      6. exact row counts of every table against the counts recorded in the backup's own snapshot, and
         consistency checks (balanced journals, stock balances equal to the ledger, no failed migration, an active
         administrator in every company);
      7. start the API against the restored database on a separate port (-ApiPort, default dexlanka.drill.apiPort,
         18080) as the least-privilege runtime role and wait for GET /api/health = UP, then stop it;
      8. (only -ReplaceLive) stop the API service, rename the live database to <name>_replaced_<time>, rename the
         restored database to the live name, re-apply privileges, start the API and wait until it is healthy. The
         replaced database is kept until an administrator drops it.
    RPO = age of the backup's snapshot when the restore started; RTO = start of the restore until the restored API
    answered healthy. With -Drill both go into a JSON and Markdown report under dexlanka.drill.dir and into the status
    file (Administration -> Backups); the drill database is dropped afterwards unless -KeepRestoredDatabase.

    The private key never needs to be copied onto the server: point -PrivateKeyFile at the removable drive. The
    passphrase is asked for (or read from -PassphraseFile for unattended drills) and passed to the tool on its
    standard input only.

.EXAMPLE
    .\Restore-ErpDatabase.ps1 -PrivateKeyFile E:\dexlanka-backup-1a2b3c4d5e6f7a8b.private.json -Drill
.EXAMPLE
    .\Restore-ErpDatabase.ps1 -BackupFile D:\offsite\dexlanka-20261201T200003Z-daily.dlbk -PrivateKeyFile E:\key.private.json -ReplaceLive
#>
[CmdletBinding()]
param(
    [string]$ConfigFile = $(if ($env:DEXLANKA_CONFIG) { $env:DEXLANKA_CONFIG } else { Join-Path $env:ProgramData 'DexLankaERP\config\dexlanka.json' }),
    [string]$BackupFile = $null,
    [Parameter(Mandatory)][string]$PrivateKeyFile,
    [string]$PassphraseFile = $null,
    [ValidatePattern('^[a-z][a-z0-9_]{0,62}$')][string]$TargetDatabase = $null,
    [switch]$Drill,
    [switch]$ReplaceLive,
    [switch]$SkipApiCheck,
    [int]$ApiPort = 0,
    [int]$HealthTimeoutSeconds = 240,
    [switch]$KeepRestoredDatabase
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force

if ($Drill -and $ReplaceLive) { throw 'A drill never replaces the live database; use -Drill or -ReplaceLive, not both' }
$config = Read-ErpConfig $ConfigFile
$dataRoot = Get-ErpPath $config 'installation.dataRoot'
$names = Get-ErpRoleNames $config
$stamp = (Get-Date).ToString('yyyyMMdd_HHmmss')
$kind = 'restore'
if ($Drill) { $kind = 'drill' }
$reportDir = Join-Path (Get-ErpPath $config 'drill.dir') "$kind-$stamp"
New-Item -ItemType Directory -Path $reportDir -Force | Out-Null
Set-ErpLogFile (Join-Path $reportDir "$kind.log")
if (-not $ApiPort) { $ApiPort = [int](Get-ErpValue $config 'drill.apiPort' 18080) }
if (-not $TargetDatabase) { $TargetDatabase = "dexlanka_${kind}_$stamp" }
$iso = { param([datetime]$d) $d.ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ') }

$started = Get-Date
$clock = [System.Diagnostics.Stopwatch]::StartNew()
$script:steps = New-Object System.Collections.Generic.List[object]
function Invoke-Step([string]$Name, [scriptblock]$Block) {
    Write-ErpLog $Name 'STEP'
    $watch = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $detail = & $Block
        $script:steps.Add([pscustomobject]@{ step = $Name; seconds = [math]::Round($watch.Elapsed.TotalSeconds, 2); ok = $true; detail = [string]$detail })
        if ($detail) { Write-ErpLog "  $detail" }
    } catch {
        $script:steps.Add([pscustomobject]@{ step = $Name; seconds = [math]::Round($watch.Elapsed.TotalSeconds, 2); ok = $false; detail = $_.Exception.Message })
        throw
    }
}

$report = [ordered]@{
    kind = $kind; result = 'FAILED'; startedAt = (& $iso $started); at = $null; computer = $env:COMPUTERNAME
    backupFile = $null; backupCreatedAt = $null; backupLabel = $null; backupBytes = $null; dumpBytes = $null; keyId = $null
    database = $TargetDatabase; rpoSeconds = $null; rtoSeconds = $null; schemaVersion = $null; appVersion = $null
    tablesCompared = $null; rowsRestored = $null; rowCountMismatches = @(); smoke = $null; apiHealthSeconds = $null
    replacedDatabase = $null; message = $null; steps = $script:steps
}
$created = $false
$apiProcess = $null
$exitCode = 1
try {
    # ------------------------------------------------------------ choose the backup
    if (-not $BackupFile) {
        $dir = Get-ErpPath $config 'backup.dir'
        $candidates = foreach ($m in Get-ChildItem -LiteralPath $dir -Filter '*.dlbk.manifest.json' -File -ErrorAction SilentlyContinue) {
            try {
                $j = [System.IO.File]::ReadAllText($m.FullName) | ConvertFrom-Json
                $ok = $j.PSObject.Properties['verification'] -and $j.verification -and $j.verification.ok
                if ($ok -and (Test-Path -LiteralPath (Join-Path $dir $j.file))) { [pscustomobject]@{ File = (Join-Path $dir $j.file); CreatedAt = [string]$j.createdAt } }
            } catch { Write-ErpLog "Skipping unreadable manifest $($m.Name)" 'WARN' }
        }
        $latest = @($candidates | Sort-Object CreatedAt -Descending | Select-Object -First 1)
        if (-not $latest) { throw "No verified backup found in $dir; give -BackupFile" }
        $BackupFile = $latest[0].File
    }
    $BackupFile = (Resolve-Path -LiteralPath $BackupFile).ProviderPath
    $manifest = [System.IO.File]::ReadAllText("$BackupFile.manifest.json") | ConvertFrom-Json
    $createdAt = [DateTimeOffset]::Parse([string]$manifest.createdAt, [Globalization.CultureInfo]::InvariantCulture)
    $report.backupFile = $BackupFile
    $report.backupCreatedAt = [string]$manifest.createdAt
    $report.backupLabel = [string]$manifest.label
    $report.backupBytes = $manifest.encryptedBytes
    $report.dumpBytes = $manifest.dumpBytes
    $report.keyId = [string]$manifest.keyId
    $report.appVersion = [string]$manifest.appVersion
    $report.rpoSeconds = [math]::Round(([DateTimeOffset]$started - $createdAt).TotalSeconds)
    Write-ErpLog ("{0}: backup {1} (snapshot {2}, schema {3}, {4:N0} bytes); RPO at the start of this restore {5:N0} s" -f `
            $kind, (Split-Path -Leaf $BackupFile), $manifest.createdAt, $manifest.schemaVersion, $manifest.encryptedBytes, $report.rpoSeconds) 'STEP'

    $keyArgs = @('--private-key', $PrivateKeyFile)
    $keyInput = $null
    if ($PassphraseFile) { $keyArgs += @('--passphrase-file', $PassphraseFile) }
    else {
        $secure = Read-Host -AsSecureString 'Passphrase of the backup private key'
        $keyInput = [Runtime.InteropServices.Marshal]::PtrToStringBSTR([Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)) + "`n"
        $keyArgs += '--passphrase-stdin'
    }

    # ------------------------------------------------------------ 1. pre-restore backup
    if ($ReplaceLive) {
        Invoke-Step 'Pre-restore backup of the live database' {
            if (-not (Test-ErpDatabaseExists $config $names.Database)) { return 'no live database: skipped' }
            $b = Invoke-ErpServerTool -Config $config -Command backup -ArgumentList @('--label', 'pre-restore', '--skip-retention')
            "written and verified: $($b.file)"
        }
    }

    # ------------------------------------------------------------ 2. target database
    Invoke-Step "Create the target database $TargetDatabase" {
        if ($ReplaceLive -and $TargetDatabase -eq $names.Database) { throw '-ReplaceLive restores into a new database first; do not name the live database as the target' }
        if (Test-ErpDatabaseExists $config $TargetDatabase) {
            $tables = Invoke-ErpPsql -Config $config -Database $TargetDatabase -Sql "SELECT count(*) FROM pg_tables WHERE schemaname = 'public';"
            if ([int]$tables[0] -gt 0) { throw "Database $TargetDatabase exists and is not empty; a restore never overwrites data (use -ReplaceLive to swap a restored copy in)" }
            return 'exists and is empty (fresh cluster)'
        }
        Invoke-ErpPsql -Config $config -Sql ('CREATE DATABASE "{0}" OWNER "{1}" ENCODING ''UTF8'' TEMPLATE template0;' -f $TargetDatabase, $names.Owner) | Out-Null
        $script:createdTarget = $true
        'created'
    }
    $created = [bool](Get-Variable -Name createdTarget -Scope Script -ValueOnly -ErrorAction SilentlyContinue)

    # ------------------------------------------------------------ 3. decrypt and restore
    Invoke-Step 'Verify the checksum, decrypt and restore' {
        $r = Invoke-ErpServerTool -Config $config -Command restore -StandardInput $keyInput `
            -ArgumentList (@('--file', $BackupFile, '--database', $TargetDatabase) + $keyArgs)
        "{0:N0} dump bytes restored in {1:N1} s" -f $r.dumpBytes, ($r.restoreMillis / 1000)
    }
    $keyInput = $null

    # ------------------------------------------------------------ 4-6. privileges, Flyway, counts
    Invoke-Step 'Apply role privileges' { Invoke-ErpGrants -Config $config -Database $TargetDatabase; 'sql\grants.sql applied' }
    Invoke-Step 'Flyway validation' {
        $v = Invoke-ErpServerTool -Config $config -Command validate -ArgumentList @('--database', $TargetDatabase)
        $report.schemaVersion = [string]$v.schemaVersion
        if ([int]$v.pending -gt 0) {
            Write-ErpLog "  the backup is older than this application: applying $($v.pending) migration(s) as the schema owner" 'WARN'
            $m = Invoke-ErpServerTool -Config $config -Command migrate -ArgumentList @('--database', $TargetDatabase)
            Invoke-ErpGrants -Config $config -Database $TargetDatabase
            $report.schemaVersion = [string]$m.schemaVersion
            return "valid; migrated $($m.migrationsExecuted) pending migration(s) to $($m.schemaVersion)"
        }
        "valid: $($v.applied) applied migrations, schema version $($v.schemaVersion), none pending"
    }
    Invoke-Step 'Row counts and consistency checks' {
        $i = Invoke-ErpServerTool -Config $config -Command inspect-db -ArgumentList @('--database', $TargetDatabase, '--manifest', "$BackupFile.manifest.json")
        $report.tablesCompared = $i.tablesCompared
        $rows = 0
        foreach ($p in $i.rowCounts.PSObject.Properties) { $rows += [long]$p.Value }
        $report.rowsRestored = $rows
        $report.rowCountMismatches = @($i.rowCountMismatches)
        $report.smoke = $i.smoke
        if (@($i.rowCountMismatches).Count -gt 0) { throw ("Row counts differ from the backup: " + (@($i.rowCountMismatches) -join '; ')) }
        if (-not $i.smoke.ok) { throw ("Consistency checks failed: " + ($i.smoke | ConvertTo-Json -Compress)) }
        if (-not $i.schemaMatches -and $report.schemaVersion -eq [string]$manifest.schemaVersion) { throw 'The restored schema version differs from the manifest' }
        "{0} tables, {1:N0} rows, all equal to the backup; journals balanced, stock reconciled" -f $i.tablesCompared, $rows
    }

    # ------------------------------------------------------------ 7. API health on the restored copy
    if (-not $SkipApiCheck) {
        Invoke-Step "Start the API on port $ApiPort against $TargetDatabase" {
            $probe = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $ApiPort)
            try { $probe.Start() } catch { throw "Port $ApiPort is in use; choose another -ApiPort" } finally { try { $probe.Stop() } catch { } }
            $url = 'jdbc:postgresql://{0}:{1}/{2}' -f (Get-ErpValue $config 'postgres.host' '127.0.0.1'), (Get-ErpValue $config 'postgres.port' 5432), $TargetDatabase
            $script:api = Start-ErpApi -Config $config -ProcessMode -LogFile (Join-Path $reportDir 'api.log') -SpringArguments @(
                "--server.port=$ApiPort", '--server.address=127.0.0.1', '--server.ssl.enabled=false', "--spring.datasource.url=$url")
            $seconds = Wait-ErpHealth -Url "http://127.0.0.1:$ApiPort/api/health" -TimeoutSeconds $HealthTimeoutSeconds -Process $script:api
            $report.apiHealthSeconds = $seconds
            $anonymous = $null
            try { Invoke-WebRequest -Uri "http://127.0.0.1:$ApiPort/api/state" -UseBasicParsing -TimeoutSec 10 | Out-Null; $anonymous = 200 }
            catch { if ($_.Exception.Response) { $anonymous = [int]$_.Exception.Response.StatusCode } }
            if ($anonymous -ne 401) { throw "The restored API answered $anonymous to an anonymous /api/state (expected 401)" }
            "healthy after $seconds s as the runtime role; anonymous /api/state is refused (401)"
        }
        $apiProcess = Get-Variable -Name api -Scope Script -ValueOnly -ErrorAction SilentlyContinue
        Stop-ErpApi -Config $config -Process $apiProcess
        $apiProcess = $null
    }
    $report.rtoSeconds = [math]::Round($clock.Elapsed.TotalSeconds, 1)

    # ------------------------------------------------------------ 8. swap in for the live database
    if ($ReplaceLive) {
        Invoke-Step 'Replace the live database' {
            $old = "$($names.Database)_replaced_$stamp"
            Stop-ErpApi -Config $config
            $hasLive = Test-ErpDatabaseExists $config $names.Database
            if ($hasLive) {
                Stop-ErpDatabaseSessions $config $names.Database
                Invoke-ErpPsql -Config $config -Sql ('ALTER DATABASE "{0}" RENAME TO "{1}";' -f $names.Database, $old) | Out-Null
                $report.replacedDatabase = $old
            }
            Stop-ErpDatabaseSessions $config $TargetDatabase
            Invoke-ErpPsql -Config $config -Sql ('ALTER DATABASE "{0}" RENAME TO "{1}";' -f $TargetDatabase, $names.Database) | Out-Null
            Invoke-ErpGrants -Config $config -Database $names.Database
            $script:swapped = $true
            Start-ErpApi -Config $config | Out-Null
            $health = Wait-ErpHealth -Url ([string](Get-ErpValue $config 'api.healthUrl' 'http://127.0.0.1:8080/api/health')) -TimeoutSeconds $HealthTimeoutSeconds
            "live database replaced (previous kept as $old); API healthy after $health s"
        }
        $report.database = $names.Database
        $report.rtoSeconds = [math]::Round($clock.Elapsed.TotalSeconds, 1)
    }

    $report.result = 'PASSED'
    $report.message = ('Restored into {0}: Flyway valid, {1} tables with row counts equal to the backup, consistency checks passed{2}.' -f `
            $report.database, $report.tablesCompared, $(if ($SkipApiCheck) { '' } else { ", API healthy on port $ApiPort" }))
    $exitCode = 0
} catch {
    $report.message = $_.Exception.Message
    Write-ErpLog "$kind FAILED: $($_.Exception.Message)" 'ERROR'
    if ($apiProcess) { try { Stop-ErpApi -Config $config -Process $apiProcess } catch { } }
    $leftover = Get-Variable -Name api -Scope Script -ValueOnly -ErrorAction SilentlyContinue
    if ($leftover -and -not $leftover.HasExited) { try { Stop-ErpApi -Config $config -Process $leftover } catch { } }
} finally {
    $report.at = & $iso (Get-Date)
    $swappedIn = [bool](Get-Variable -Name swapped -Scope Script -ValueOnly -ErrorAction SilentlyContinue)
    $createdTarget = [bool](Get-Variable -Name createdTarget -Scope Script -ValueOnly -ErrorAction SilentlyContinue)
    $drop = $createdTarget -and -not $swappedIn -and -not $KeepRestoredDatabase -and ($Drill -or $exitCode -ne 0)
    if ($drop) {
        try {
            Invoke-ErpPsql -Config $config -Sql ('DROP DATABASE IF EXISTS "{0}" WITH (FORCE);' -f $TargetDatabase) | Out-Null
            Write-ErpLog "Dropped $TargetDatabase"
        } catch { Write-ErpLog "Could not drop ${TargetDatabase}: $($_.Exception.Message)" 'WARN' }
    }
    $json = Join-Path $reportDir "$kind-report.json"
    [System.IO.File]::WriteAllText($json, ($report | ConvertTo-Json -Depth 8), (New-Object System.Text.UTF8Encoding $false))
    $md = New-Object System.Collections.Generic.List[string]
    $md.Add("# DexLanka ERP $kind report")
    $md.Add('')
    $md.Add("| | |")
    $md.Add('|---|---|')
    foreach ($k in 'result', 'startedAt', 'at', 'computer', 'backupFile', 'backupCreatedAt', 'backupLabel', 'backupBytes', 'dumpBytes', 'keyId', 'database', 'schemaVersion', 'rpoSeconds', 'rtoSeconds', 'tablesCompared', 'rowsRestored', 'apiHealthSeconds', 'replacedDatabase', 'message') {
        $md.Add(('| {0} | {1} |' -f $k, ([string]$report[$k]).Replace('|', '/')))
    }
    $md.Add('')
    $md.Add('| Step | Seconds | OK | Detail |')
    $md.Add('|---|---:|---|---|')
    foreach ($s in $script:steps) { $md.Add(('| {0} | {1} | {2} | {3} |' -f $s.step, $s.seconds, $s.ok, ([string]$s.detail).Replace('|', '/'))) }
    [System.IO.File]::WriteAllText((Join-Path $reportDir "$kind-report.md"), (($md -join "`n") + "`n"), (New-Object System.Text.UTF8Encoding $false))
    Write-ErpLog "Report: $json"
    if ($Drill) {
        try { Invoke-ErpServerTool -Config $config -Command status -ArgumentList @('--action', 'record-drill', '--report', $json) | Out-Null; Write-ErpLog 'Drill recorded in the backup status' }
        catch { Write-ErpLog "The drill could not be recorded in the status file: $($_.Exception.Message)" 'WARN' }
    }
    Write-ErpLog ("{0} {1}: RPO {2} s, RTO {3} s" -f $kind, $report.result, $report.rpoSeconds, $report.rtoSeconds) 'STEP'
}
exit $exitCode
