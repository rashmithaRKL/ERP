#Requires -Version 5.1
<#
.SYNOPSIS
    Shared functions of the DexLanka ERP Windows server scripts (V35). Windows PowerShell 5.1 compatible.

.DESCRIPTION
    Imported by every script in this folder. Conventions:
      * Secrets live in files with restricted ACLs. They are passed to child processes only through that process's
        own environment (PGPASSWORD) or standard input, never on a command line and never in a log.
      * Native programs run through Invoke-ErpNative (System.Diagnostics.Process, no PowerShell stream handling),
        so their standard error can never turn into a terminating PowerShell error.
      * Long-running background programs (postgres via pg_ctl, the API in process mode) start detached through
        Start-ErpDetached, so they never inherit this script's console or pipes.
#>

Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'

$script:ErpLogFile = $null
$script:SystemSid = 'S-1-5-18'
$script:AdministratorsSid = 'S-1-5-32-544'
$script:ToolMain = 'lk.dexlanka.erp.backup.ServerTool'
$script:BootLauncher = 'org.springframework.boot.loader.launch.PropertiesLauncher'

# ---------------------------------------------------------------------------------------------------- logging

function Set-ErpLogFile {
    param([Parameter(Mandatory)][string]$Path)
    $dir = Split-Path -Parent $Path
    if ($dir -and -not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
    $script:ErpLogFile = $Path
}

function Write-ErpLog {
    param([Parameter(Mandatory)][AllowEmptyString()][string]$Message, [ValidateSet('INFO', 'WARN', 'ERROR', 'STEP')][string]$Level = 'INFO')
    $line = '{0} {1,-5} {2}' -f (Get-Date).ToString('yyyy-MM-ddTHH:mm:ss.fffzzz'), $Level, $Message
    switch ($Level) {
        'ERROR' { Write-Host $line -ForegroundColor Red }
        'WARN' { Write-Host $line -ForegroundColor Yellow }
        'STEP' { Write-Host $line -ForegroundColor Cyan }
        default { Write-Host $line }
    }
    if ($script:ErpLogFile) {
        try { [System.IO.File]::AppendAllText($script:ErpLogFile, $line + [Environment]::NewLine, (New-Object System.Text.UTF8Encoding $false)) } catch { }
    }
}

# ---------------------------------------------------------------------------------------------------- configuration

function Read-ErpConfig {
    <# Reads dexlanka.json and returns its "dexlanka" section with the file path attached (ConfigFile). #>
    param([Parameter(Mandatory)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { throw "Configuration file not found: $Path" }
    $json = [System.IO.File]::ReadAllText((Resolve-Path -LiteralPath $Path).ProviderPath)
    $root = $json | ConvertFrom-Json
    if (-not $root.PSObject.Properties['dexlanka']) { throw "The configuration file has no ""dexlanka"" section: $Path" }
    $config = $root.dexlanka
    $config | Add-Member -NotePropertyName ConfigFile -NotePropertyValue ((Resolve-Path -LiteralPath $Path).ProviderPath) -Force
    return $config
}

function Get-ErpValue {
    <# A value of the dexlanka section by dotted path ("postgres.port"), or $Default when missing or empty. #>
    param([Parameter(Mandatory)]$Config, [Parameter(Mandatory)][string]$Name, $Default = $null)
    $node = $Config
    foreach ($part in $Name.Split('.')) {
        if ($null -eq $node -or -not $node.PSObject.Properties[$part]) { return $Default }
        $node = $node.$part
    }
    if ($null -eq $node -or ($node -is [string] -and $node.Trim() -eq '')) { return $Default }
    return $node
}

function ConvertTo-ErpWindowsPath {
    param([Parameter(Mandatory)][string]$Path)
    return $Path.Replace('/', '\')
}

function Get-ErpPath {
    <# A path setting of the dexlanka section, in Windows form. #>
    param([Parameter(Mandatory)]$Config, [Parameter(Mandatory)][string]$Name)
    $value = Get-ErpValue -Config $Config -Name $Name
    if (-not $value) { throw "Set dexlanka.$Name in $($Config.ConfigFile)" }
    return (ConvertTo-ErpWindowsPath $value)
}

function Get-ErpPgProgram {
    param([Parameter(Mandatory)]$Config, [Parameter(Mandatory)][string]$Name)
    # V44 installs PostgreSQL 17 under "%ProgramFiles%\DexLanka ERP\pgsql".
    $path = Join-Path (Get-ErpPath $Config 'postgres.bin') ($Name + '.exe')
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "$Name.exe not found in dexlanka.postgres.bin ($path)" }
    return $path
}

function Get-ErpJava {
    param([Parameter(Mandatory)]$Config)
    # V44 installs Java 21 under "%ProgramFiles%\DexLanka ERP\runtime".
    $java = Get-ErpValue $Config 'javaExe'
    if (-not $java -and $env:JAVA_HOME) { $java = Join-Path $env:JAVA_HOME 'bin\java.exe' }
    if (-not $java) { throw 'Set dexlanka.javaExe (a Java 21 java.exe)' }
    $java = ConvertTo-ErpWindowsPath $java
    if (-not (Test-Path -LiteralPath $java -PathType Leaf)) { throw "Java not found: $java" }
    return $java
}

function Read-ErpSecretFile {
    param([Parameter(Mandatory)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { throw "Secret file not found: $Path" }
    $value = [System.IO.File]::ReadAllText($Path).Trim()
    if (-not $value) { throw "Secret file is empty: $Path" }
    return $value
}

# ---------------------------------------------------------------------------------------------------- processes

function ConvertTo-ErpArgument {
    <# Quotes one argument for the Windows command line (CommandLineToArgvW / MSVCRT rules). #>
    param([AllowEmptyString()][string]$Value)
    if ($Value -eq '') { return '""' }
    if ($Value -notmatch '[\s"]') { return $Value }
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.Append('"')
    $backslashes = 0
    foreach ($c in $Value.ToCharArray()) {
        if ($c -eq '\') { $backslashes++; continue }
        if ($c -eq '"') { [void]$sb.Append('\' * ($backslashes * 2 + 1)); [void]$sb.Append('"'); $backslashes = 0; continue }
        if ($backslashes -gt 0) { [void]$sb.Append('\' * $backslashes); $backslashes = 0 }
        [void]$sb.Append($c)
    }
    [void]$sb.Append('\' * ($backslashes * 2))
    [void]$sb.Append('"')
    return $sb.ToString()
}

function Join-ErpArguments {
    param([string[]]$ArgumentList)
    if (-not $ArgumentList) { return '' }
    return (($ArgumentList | ForEach-Object { ConvertTo-ErpArgument $_ }) -join ' ')
}

function Invoke-ErpNative {
    <#
    .SYNOPSIS Runs a program, captures its output and checks its exit code.
    .PARAMETER Environment Variables set for this child process only (for example PGPASSWORD).
    .PARAMETER StandardInput Text written to the program's standard input (then closed).
    .PARAMETER Secret Values masked in any error message.
    #>
    param(
        [Parameter(Mandatory)][string]$FilePath,
        [string[]]$ArgumentList = @(),
        [hashtable]$Environment = @{},
        [string]$StandardInput = $null,
        [int[]]$AllowedExitCodes = @(0),
        [int]$TimeoutSeconds = 3600,
        [string]$WorkingDirectory = $null,
        [switch]$Quiet
    )
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FilePath
    $psi.Arguments = Join-ErpArguments $ArgumentList
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.RedirectStandardInput = $true
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
    $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
    if ($WorkingDirectory) { $psi.WorkingDirectory = $WorkingDirectory }
    foreach ($key in $Environment.Keys) {
        # An empty value removes the variable from the child's environment (for example JAVA_TOOL_OPTIONS).
        if ([string]::IsNullOrEmpty([string]$Environment[$key])) { $psi.EnvironmentVariables.Remove($key) }
        else { $psi.EnvironmentVariables[$key] = [string]$Environment[$key] }
    }
    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $psi
    if (-not $Quiet) { Write-ErpLog ("run {0} {1}" -f (Split-Path -Leaf $FilePath), (($ArgumentList | Where-Object { $_ -notmatch '(?i)password' }) -join ' ')) }
    [void]$process.Start()
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    try {
        if ($null -ne $StandardInput) {
            $writer = New-Object System.IO.StreamWriter($process.StandardInput.BaseStream, (New-Object System.Text.UTF8Encoding $false))
            $writer.Write($StandardInput)
            $writer.Flush()
        }
    } catch { }
    try { $process.StandardInput.Close() } catch { }
    if (-not $process.WaitForExit($TimeoutSeconds * 1000)) {
        try { $process.Kill() } catch { }
        throw ("{0} did not finish within {1} seconds" -f (Split-Path -Leaf $FilePath), $TimeoutSeconds)
    }
    $process.WaitForExit()
    $result = [pscustomobject]@{ ExitCode = $process.ExitCode; StdOut = $stdout.Result; StdErr = $stderr.Result }
    if ($AllowedExitCodes -notcontains $result.ExitCode) {
        $detail = ($result.StdErr + ' ' + $result.StdOut).Trim()
        if ($detail.Length -gt 1500) { $detail = $detail.Substring($detail.Length - 1500) }
        throw ("{0} failed with exit code {1}: {2}" -f (Split-Path -Leaf $FilePath), $result.ExitCode, $detail)
    }
    return $result
}

function Start-ErpDetached {
    <# Starts a background program in a hidden window without inheriting this process's handles; returns the process. #>
    param(
        [Parameter(Mandatory)][string]$FilePath,
        [string[]]$ArgumentList = @(),
        [hashtable]$Environment = @{},
        [string]$WorkingDirectory = (Get-Location).ProviderPath
    )
    $saved = @{}
    foreach ($key in $Environment.Keys) {
        $saved[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, [string]$Environment[$key], 'Process')
    }
    try {
        $arguments = Join-ErpArguments $ArgumentList
        if ($arguments) {
            return Start-Process -FilePath $FilePath -ArgumentList $arguments -WindowStyle Hidden -WorkingDirectory $WorkingDirectory -PassThru
        }
        return Start-Process -FilePath $FilePath -WindowStyle Hidden -WorkingDirectory $WorkingDirectory -PassThru
    } finally {
        foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key], 'Process') }
    }
}

# ---------------------------------------------------------------------------------------------------- secrets and ACLs

function New-ErpSecret {
    <# A random secret: $Bytes random bytes, base64url without padding (URL-, file- and connection-string-safe). #>
    param([int]$Bytes = 32)
    $buffer = New-Object byte[] $Bytes
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($buffer) } finally { $rng.Dispose() }
    return [Convert]::ToBase64String($buffer).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

function New-ErpMfaKey {
    <# The two-step sign-in key (V17): base64 of 32 random bytes. #>
    $buffer = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($buffer) } finally { $rng.Dispose() }
    return [Convert]::ToBase64String($buffer)
}

function Write-ErpSecretFile {
    <# Writes a secret file (UTF-8, no BOM, no newline) unless it exists; returns $true when it wrote one. #>
    param([Parameter(Mandatory)][string]$Path, [Parameter(Mandatory)][string]$Value, [switch]$Overwrite)
    if ((Test-Path -LiteralPath $Path) -and -not $Overwrite) { return $false }
    $dir = Split-Path -Parent $Path
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
    [System.IO.File]::WriteAllText($Path, $Value, (New-Object System.Text.UTF8Encoding $false))
    return $true
}

function Resolve-ErpAccountSid {
    <#
    The SID of an account. "NT SERVICE\<name>" virtual accounts are resolved with "sc.exe showsid", which works
    before the service exists, so folders can be prepared first.
    #>
    param([Parameter(Mandatory)][string]$Account)
    if ($Account -match '^\*?S-1-[\d-]+$') { return $Account.TrimStart('*') }
    if ($Account -match '^(?i)NT SERVICE\\(.+)$') {
        $out = Invoke-ErpNative -FilePath "$env:SystemRoot\System32\sc.exe" -ArgumentList @('showsid', $Matches[1]) -Quiet
        if ($out.StdOut -match '(S-1-5-80-[\d-]+)') { return $Matches[1] }
        throw "Could not resolve the service SID of $Account"
    }
    return (New-Object System.Security.Principal.NTAccount($Account)).Translate([System.Security.Principal.SecurityIdentifier]).Value
}

function Set-ErpAcl {
    <#
    Replaces the access list (DACL) of a folder or file: no inheritance from the parent, SYSTEM and Administrators full
    control, plus the given accounts (Full / Modify / Read), inherited by sub-folders and files. Every other entry is
    removed. Works with SIDs (language-neutral; a service's virtual account before the service exists); only the
    DACL is written, so the owner and audit settings stay as they are.
    #>
    param(
        [Parameter(Mandatory)][string]$Path,
        [string[]]$Full = @(),
        [string[]]$Modify = @(),
        [string[]]$Read = @()
    )
    $item = Get-Item -LiteralPath $Path -Force
    if ($item.PSIsContainer) {
        $acl = New-Object System.Security.AccessControl.DirectorySecurity
        $inherit = [System.Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit'
    } else {
        $acl = New-Object System.Security.AccessControl.FileSecurity
        $inherit = [System.Security.AccessControl.InheritanceFlags]::None
    }
    $acl.SetAccessRuleProtection($true, $false)
    $grants = New-Object System.Collections.Generic.List[object]
    foreach ($sid in @($script:SystemSid, $script:AdministratorsSid)) { $grants.Add(@($sid, 'FullControl')) }
    foreach ($a in $Full) { if ($a) { $grants.Add(@((Resolve-ErpAccountSid $a), 'FullControl')) } }
    foreach ($a in $Modify) { if ($a) { $grants.Add(@((Resolve-ErpAccountSid $a), 'Modify')) } }
    foreach ($a in $Read) { if ($a) { $grants.Add(@((Resolve-ErpAccountSid $a), 'ReadAndExecute')) } }
    foreach ($g in $grants) {
        $rule = New-Object System.Security.AccessControl.FileSystemAccessRule(
            (New-Object System.Security.Principal.SecurityIdentifier($g[0])),
            [System.Security.AccessControl.FileSystemRights]$g[1], $inherit,
            [System.Security.AccessControl.PropagationFlags]::None, [System.Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($rule)
    }
    $item.SetAccessControl($acl)
}

function Test-ErpElevated {
    $principal = New-Object System.Security.Principal.WindowsPrincipal([System.Security.Principal.WindowsIdentity]::GetCurrent())
    return $principal.IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)
}

# ---------------------------------------------------------------------------------------------------- PostgreSQL

function New-ErpScramVerifier {
    <#
    The SCRAM-SHA-256 verifier PostgreSQL stores for a password (RFC 5802/7677, 4096 iterations). Roles are created
    with the verifier, so the plain password never reaches the server, its logs or pg_stat_activity.
    Passwords made by New-ErpSecret are ASCII, for which SASLprep changes nothing.
    #>
    param([Parameter(Mandatory)][string]$Password, [int]$Iterations = 4096)
    $salt = New-Object byte[] 16
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($salt) } finally { $rng.Dispose() }
    $kdf = New-Object System.Security.Cryptography.Rfc2898DeriveBytes(
        [System.Text.Encoding]::UTF8.GetBytes($Password), $salt, $Iterations, [System.Security.Cryptography.HashAlgorithmName]::SHA256)
    try { $salted = $kdf.GetBytes(32) } finally { $kdf.Dispose() }
    $hmac = New-Object System.Security.Cryptography.HMACSHA256 -ArgumentList (, $salted)
    try {
        $clientKey = $hmac.ComputeHash([System.Text.Encoding]::ASCII.GetBytes('Client Key'))
        $serverKey = $hmac.ComputeHash([System.Text.Encoding]::ASCII.GetBytes('Server Key'))
    } finally { $hmac.Dispose() }
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try { $storedKey = $sha.ComputeHash($clientKey) } finally { $sha.Dispose() }
    return ('SCRAM-SHA-256${0}:{1}${2}:{3}' -f $Iterations, [Convert]::ToBase64String($salt),
        [Convert]::ToBase64String($storedKey), [Convert]::ToBase64String($serverKey))
}

function Get-ErpLogin {
    <# Role name and password of superuser | owner | runtime | backup, from the configuration and its secret files. #>
    param([Parameter(Mandatory)]$Config, [Parameter(Mandatory)][ValidateSet('superuser', 'owner', 'runtime', 'backup')][string]$Kind)
    switch ($Kind) {
        'superuser' { $role = Get-ErpValue $Config 'postgres.superuser' 'postgres'; $file = Get-ErpPath $Config 'postgres.superuserPasswordFile' }
        'owner' { $role = Get-ErpValue $Config 'postgres.ownerRole' 'dexlanka_owner'; $file = Get-ErpPath $Config 'postgres.ownerPasswordFile' }
        'runtime' { $role = Get-ErpValue $Config 'postgres.runtimeRole' 'dexlanka_app'; $file = Get-ErpPath $Config 'postgres.runtimePasswordFile' }
        'backup' { $role = Get-ErpValue $Config 'postgres.backupRole' 'dexlanka_backup'; $file = Get-ErpPath $Config 'postgres.backupPasswordFile' }
    }
    return [pscustomobject]@{ Role = $role; Password = (Read-ErpSecretFile $file) }
}

function Invoke-ErpPsql {
    <# Runs SQL (text or a file) with psql as the given login; returns the unaligned output lines. #>
    param(
        [Parameter(Mandatory)]$Config,
        [string]$Database = 'postgres',
        [ValidateSet('superuser', 'owner')][string]$As = 'superuser',
        [string]$Sql = $null,
        [string]$File = $null,
        [hashtable]$Variables = @{},
        # Values the SQL reads with \getenv (secrets such as password verifiers never go on the command line).
        [hashtable]$Environment = @{}
    )
    $login = Get-ErpLogin -Config $Config -Kind $As
    $argv = @('-X', '-q', '-A', '-t', '-v', 'ON_ERROR_STOP=1', '-h', (Get-ErpValue $Config 'postgres.host' '127.0.0.1'),
        '-p', [string](Get-ErpValue $Config 'postgres.port' 5432), '-U', $login.Role, '-d', $Database)
    foreach ($key in $Variables.Keys) { $argv += @('-v', ('{0}={1}' -f $key, $Variables[$key])) }
    $stdin = $null
    if ($File) { $argv += @('-f', $File) } elseif ($Sql) { $stdin = $Sql } else { throw 'Give -Sql or -File' }
    $childEnv = @{ PGPASSWORD = $login.Password; PGAPPNAME = 'dexlanka-scripts'; PGCONNECT_TIMEOUT = '15'; PGCLIENTENCODING = 'UTF8' }
    foreach ($key in $Environment.Keys) { $childEnv[$key] = $Environment[$key] }
    $out = Invoke-ErpNative -FilePath (Get-ErpPgProgram $Config 'psql') -ArgumentList $argv -StandardInput $stdin -Quiet -Environment $childEnv
    return , @($out.StdOut -split "`r?`n" | Where-Object { $_ -ne '' })
}

function Get-ErpRoleNames {
    <# The database and role names, validated (they are used as SQL identifiers). #>
    param([Parameter(Mandatory)]$Config)
    $names = [pscustomobject]@{
        Database = Get-ErpValue $Config 'postgres.database' 'dexlanka'
        Owner    = Get-ErpValue $Config 'postgres.ownerRole' 'dexlanka_owner'
        App      = Get-ErpValue $Config 'postgres.runtimeRole' 'dexlanka_app'
        Backup   = Get-ErpValue $Config 'postgres.backupRole' 'dexlanka_backup'
    }
    foreach ($n in @($names.Database, $names.Owner, $names.App, $names.Backup)) {
        if ($n -notmatch '^[a-z][a-z0-9_]{0,62}$') { throw "Invalid database or role name in the configuration: $n" }
    }
    return $names
}

function Invoke-ErpGrants {
    <# Applies sql\grants.sql to one ERP database (the live one or a restored copy). Idempotent. #>
    param([Parameter(Mandatory)]$Config, [Parameter(Mandatory)][string]$Database)
    $n = Get-ErpRoleNames $Config
    Invoke-ErpPsql -Config $Config -Database $Database -As superuser -File (Join-Path $PSScriptRoot 'sql\grants.sql') `
        -Variables @{ db = $Database; owner = $n.Owner; app = $n.App; backup = $n.Backup } | Out-Null
    Write-ErpLog "Privileges applied to database $Database"
}

function Test-ErpDatabaseExists {
    param([Parameter(Mandatory)]$Config, [Parameter(Mandatory)][string]$Database)
    $r = Invoke-ErpPsql -Config $Config -Sql ("SELECT count(*) FROM pg_database WHERE datname = '{0}';" -f $Database.Replace("'", "''"))
    return ([int]$r[0] -gt 0)
}

function Stop-ErpDatabaseSessions {
    <# Ends every other session on a database (before renaming, copying or dropping it). #>
    param([Parameter(Mandatory)]$Config, [Parameter(Mandatory)][string]$Database)
    Invoke-ErpPsql -Config $Config -Sql ("SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity WHERE datname = '{0}' AND pid <> pg_backend_pid();" -f $Database.Replace("'", "''")) | Out-Null
}

function Test-ErpPostgresReady {
    param([Parameter(Mandatory)]$Config)
    $r = Invoke-ErpNative -FilePath (Get-ErpPgProgram $Config 'pg_isready') -AllowedExitCodes @(0, 1, 2, 3) -Quiet `
        -ArgumentList @('-h', (Get-ErpValue $Config 'postgres.host' '127.0.0.1'), '-p', [string](Get-ErpValue $Config 'postgres.port' 5432))
    return ($r.ExitCode -eq 0)
}

function Wait-ErpPostgres {
    param([Parameter(Mandatory)]$Config, [int]$TimeoutSeconds = 120)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-ErpPostgresReady $Config) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "PostgreSQL did not accept connections within $TimeoutSeconds seconds"
}

function Get-ErpService {
    param([string]$Name)
    if (-not $Name) { return $null }
    return Get-Service -Name $Name -ErrorAction SilentlyContinue
}

function Start-ErpPostgres {
    <# Starts the cluster: the Windows service when it is registered, otherwise pg_ctl (development and drills). #>
    param([Parameter(Mandatory)]$Config)
    if (Test-ErpPostgresReady $Config) { Write-ErpLog 'PostgreSQL is already running'; return }
    $service = Get-ErpService (Get-ErpValue $Config 'postgres.serviceName')
    if ($service) {
        Write-ErpLog "Starting service $($service.Name)"
        Start-Service -Name $service.Name
    } else {
        $data = Get-ErpPath $Config 'postgres.dataDir'
        $logDir = Join-Path (Get-ErpPath $Config 'installation.dataRoot') 'logs\postgresql'
        if (-not (Test-Path -LiteralPath $logDir)) { New-Item -ItemType Directory -Path $logDir -Force | Out-Null }
        Write-ErpLog "Starting PostgreSQL with pg_ctl ($data)"
        $p = Start-ErpDetached -FilePath (Get-ErpPgProgram $Config 'pg_ctl') -ArgumentList @('start', '-D', $data, '-w', '-t', '120', '-l', (Join-Path $logDir 'pg_ctl.log'))
        $p.WaitForExit()
    }
    Wait-ErpPostgres $Config
}

function Stop-ErpPostgres {
    param([Parameter(Mandatory)]$Config)
    $service = Get-ErpService (Get-ErpValue $Config 'postgres.serviceName')
    if ($service) {
        if ($service.Status -ne 'Stopped') { Write-ErpLog "Stopping service $($service.Name)"; Stop-Service -Name $service.Name }
        return
    }
    $data = Get-ErpPath $Config 'postgres.dataDir'
    $status = Invoke-ErpNative -FilePath (Get-ErpPgProgram $Config 'pg_ctl') -ArgumentList @('status', '-D', $data) -AllowedExitCodes @(0, 3, 4) -Quiet
    if ($status.ExitCode -eq 0) {
        Invoke-ErpNative -FilePath (Get-ErpPgProgram $Config 'pg_ctl') -ArgumentList @('stop', '-D', $data, '-m', 'fast', '-w', '-t', '120') | Out-Null
    }
}

# ---------------------------------------------------------------------------------------------------- server tool and API

function Invoke-ErpServerTool {
    <#
    Runs a command of the server tool inside the application jar (lk.dexlanka.erp.backup.ServerTool) and returns its
    JSON result; throws with the tool's message when it reports a failure.
    #>
    param(
        [Parameter(Mandatory)]$Config,
        [Parameter(Mandatory)][string]$Command,
        [string[]]$ArgumentList = @(),
        [string]$StandardInput = $null,
        [string]$AppJar = $null,
        [int]$TimeoutSeconds = 21600
    )
    if (-not $AppJar) { $AppJar = Get-ErpPath $Config 'appJar' }
    if (-not (Test-Path -LiteralPath $AppJar -PathType Leaf)) { throw "Application jar not found: $AppJar" }
    $argv = @('-Xmx384m', '-cp', $AppJar, "-Dloader.main=$($script:ToolMain)", $script:BootLauncher, $Command, '--config', $Config.ConfigFile) + $ArgumentList
    $result = Invoke-ErpNative -FilePath (Get-ErpJava $Config) -ArgumentList $argv -StandardInput $StandardInput `
        -AllowedExitCodes @(0, 1, 2) -TimeoutSeconds $TimeoutSeconds -Quiet `
        -Environment @{ DEXLANKA_CONFIG = $Config.ConfigFile; JAVA_TOOL_OPTIONS = '' }
    foreach ($line in ($result.StdErr -split "`r?`n")) { if ($line.Trim()) { Write-ErpLog ("  tool: " + $line.Trim()) } }
    $json = ($result.StdOut -split "`r?`n" | Where-Object { $_.Trim().StartsWith('{') } | Select-Object -Last 1)
    if (-not $json) { throw "The server tool returned no result (exit $($result.ExitCode)): $($result.StdErr)" }
    $parsed = $json | ConvertFrom-Json
    if (-not $parsed.ok) { throw "Server tool ${Command}: $($parsed.error)" }
    return $parsed
}

function Start-ErpApi {
    <#
    Starts the API: the Windows service (dexlanka.api.serviceName) or, in process mode (dexlanka.api.processMode, or
    -ProcessMode for drills), java -jar in the background with extra Spring arguments (for example another port and
    database). Returns the process in process mode.
    #>
    param(
        [Parameter(Mandatory)]$Config,
        [switch]$ProcessMode,
        [string[]]$SpringArguments = @(),
        [string]$LogFile = $null,
        [string]$AppJar = $null
    )
    $service = Get-ErpService (Get-ErpValue $Config 'api.serviceName')
    if (-not $ProcessMode -and -not (Get-ErpValue $Config 'api.processMode' $false) -and $service) {
        Write-ErpLog "Starting service $($service.Name)"
        Start-Service -Name $service.Name
        return $null
    }
    if (-not $AppJar) { $AppJar = Get-ErpPath $Config 'appJar' }
    $argv = @('-Xmx512m', '-jar', $AppJar) + $SpringArguments
    if ($LogFile) { $argv += "--logging.file.name=$($LogFile.Replace('\', '/'))" }
    Write-ErpLog ("Starting the API in process mode: {0}" -f ($SpringArguments -join ' '))
    $p = Start-ErpDetached -FilePath (Get-ErpJava $Config) -ArgumentList $argv -Environment @{ DEXLANKA_CONFIG = $Config.ConfigFile; JAVA_TOOL_OPTIONS = '' }
    $runDir = Join-Path (Get-ErpPath $Config 'installation.dataRoot') 'run'
    if (-not (Test-Path -LiteralPath $runDir)) { New-Item -ItemType Directory -Path $runDir -Force | Out-Null }
    [System.IO.File]::WriteAllText((Join-Path $runDir 'api.pid'), [string]$p.Id)
    return $p
}

function Stop-ErpApi {
    param([Parameter(Mandatory)]$Config, $Process = $null)
    if ($Process) {
        if (-not $Process.HasExited) { Write-ErpLog "Stopping the API process $($Process.Id)"; Stop-Process -Id $Process.Id -Force; $Process.WaitForExit(30000) | Out-Null }
        return
    }
    $service = Get-ErpService (Get-ErpValue $Config 'api.serviceName')
    if ($service -and -not (Get-ErpValue $Config 'api.processMode' $false)) {
        if ($service.Status -ne 'Stopped') { Write-ErpLog "Stopping service $($service.Name)"; Stop-Service -Name $service.Name }
        return
    }
    $pidFile = Join-Path (Join-Path (Get-ErpPath $Config 'installation.dataRoot') 'run') 'api.pid'
    if (Test-Path -LiteralPath $pidFile) {
        $id = [int]([System.IO.File]::ReadAllText($pidFile).Trim())
        $p = Get-Process -Id $id -ErrorAction SilentlyContinue
        if ($p -and $p.ProcessName -eq 'java') { Write-ErpLog "Stopping the API process $id"; Stop-Process -Id $id -Force; $p.WaitForExit(30000) | Out-Null }
        Remove-Item -LiteralPath $pidFile -Force
    }
}

function Enable-ErpTls12 {
    # Windows PowerShell 5.1 can default to TLS 1.0 for Invoke-WebRequest; the LAN API's Tomcat needs TLS 1.2 or later.
    $protocols = [int][Net.ServicePointManager]::SecurityProtocol
    if ($protocols -ne 0 -and ($protocols -band 3072) -eq 0) {
        [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]($protocols -bor 3072)
    }
}

function Wait-ErpHealth {
    <# Polls GET <url> until {"status":"UP"}; returns the seconds it took. Throws on timeout or when $Process exits. #>
    param([Parameter(Mandatory)][string]$Url, [int]$TimeoutSeconds = 180, $Process = $null)
    Enable-ErpTls12
    $watch = [System.Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
        if ($Process -and $Process.HasExited) { throw "The API process exited (code $($Process.ExitCode)) before it was healthy" }
        try {
            $r = Invoke-RestMethod -Uri $Url -TimeoutSec 5 -UseBasicParsing
            if ($r.status -eq 'UP') { return [math]::Round($watch.Elapsed.TotalSeconds, 1) }
        } catch { }
        Start-Sleep -Milliseconds 1000
    }
    throw "The API did not report healthy at $Url within $TimeoutSeconds seconds"
}

function Assert-ErpPackagedWeb {
    param([Parameter(Mandatory)][string]$HealthUrl)
    Enable-ErpTls12
    $origin = ([Uri]$HealthUrl).GetLeftPart([UriPartial]::Authority)
    $page = Invoke-WebRequest -Uri "$origin/" -UseBasicParsing -TimeoutSec 15 -MaximumRedirection 0
    if ($page.StatusCode -ne 200 -or $page.Headers['Content-Type'] -notlike 'text/html*' -or
        $page.Content -notmatch 'id="root"') {
        throw "The packaged web app did not return its application page at $origin/."
    }
}

Export-ModuleMember -Function *-Erp*
