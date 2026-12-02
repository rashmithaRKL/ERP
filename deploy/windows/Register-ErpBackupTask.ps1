#Requires -Version 5.1
<#
.SYNOPSIS
    Registers (or updates) the daily backup in Windows Task Scheduler (V35).

.DESCRIPTION
    The task "DexLanka ERP daily backup" runs Backup-ErpDatabase.ps1 every day at dexlanka.backup.dailyAt (server
    local time) as LocalSystem, the only account besides Administrators that can read the database backup password
    and write the backups folder. Missed runs start as soon as the computer is on again; a failed run retries twice,
    30 minutes apart; a run may take at most 6 hours; overlapping runs are skipped. The schedule is written to the
    status file so Administration -> Backups can show the next backup. Re-running replaces the task. Needs an
    elevated PowerShell.

.PARAMETER DryRun
    Builds and prints the task definition without registering it.
#>
[CmdletBinding()]
param(
    [string]$ConfigFile = $(if ($env:DEXLANKA_CONFIG) { $env:DEXLANKA_CONFIG } else { Join-Path $env:ProgramData 'DexLankaERP\config\dexlanka.json' }),
    [ValidatePattern('^([01]\d|2[0-3]):[0-5]\d$')][string]$DailyAt = $null,
    [switch]$DryRun
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force

$config = Read-ErpConfig $ConfigFile
if (-not $DailyAt) { $DailyAt = [string](Get-ErpValue $config 'backup.dailyAt' '01:30') }
if ($DailyAt -notmatch '^([01]\d|2[0-3]):[0-5]\d$') { throw "dexlanka.backup.dailyAt must be HH:mm: $DailyAt" }
$taskName = [string](Get-ErpValue $config 'backup.taskName' 'DexLanka ERP daily backup')
$script = Join-Path $PSScriptRoot 'Backup-ErpDatabase.ps1'
$arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File {0} -ConfigFile {1}' -f (ConvertTo-ErpArgument $script), (ConvertTo-ErpArgument $config.ConfigFile)

$action = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -Argument $arguments -WorkingDirectory $PSScriptRoot
$trigger = New-ScheduledTaskTrigger -Daily -At ([datetime]::ParseExact($DailyAt, 'HH:mm', [Globalization.CultureInfo]::InvariantCulture))
$principal = New-ScheduledTaskPrincipal -UserId 'S-1-5-18' -LogonType ServiceAccount -RunLevel Highest
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Hours 6) `
    -MultipleInstances IgnoreNew -RestartCount 2 -RestartInterval (New-TimeSpan -Minutes 30) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
$task = New-ScheduledTask -Action $action -Trigger $trigger -Principal $principal -Settings $settings `
    -Description 'DexLanka ERP: encrypted, verified daily database backup with retention (deploy/windows/Backup-ErpDatabase.ps1).'

if ($DryRun) {
    Write-ErpLog "Dry run: task '$taskName' daily at $DailyAt as SYSTEM"
    Write-ErpLog "  powershell.exe $arguments"
    return
}
if (-not (Test-ErpElevated)) { throw 'Registering a task that runs as SYSTEM needs an elevated PowerShell' }
Register-ScheduledTask -TaskName $taskName -InputObject $task -Force | Out-Null
Invoke-ErpServerTool -Config $config -Command status -ArgumentList @('--action', 'schedule', '--daily-at', $DailyAt, '--task-name', $taskName) | Out-Null
Write-ErpLog "Scheduled task '$taskName' registered: daily at $DailyAt as SYSTEM" 'STEP'
