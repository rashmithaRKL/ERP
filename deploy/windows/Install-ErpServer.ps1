#Requires -Version 5.1
#Requires -RunAsAdministrator
<#
.SYNOPSIS
    Installs or updates DexLanka ERP from a staged Windows package.
.DESCRIPTION
    Single-PC setup listens on loopback. LAN setup uses an explicit IPv4 address, CIDR, and trusted PKCS#12
    certificate. PostgreSQL stays on loopback. The initial password is generated into the protected config tree.
    An owner's public backup key enables encrypted backups and the daily task.

    -ShopServer (V126) installs a shop server instead: the same release, paired with a cloud workspace
    (-CloudUrl, HTTPS) by the one-time code an administrator created there (Point of sale, Setup, Shop servers),
    read from -PairingTokenFile. The code goes to the API's protected config tree, never to the command line or the
    log. The tills of the shop open this computer's address; see docs/deployment/SHOP_SERVER.md.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$BundleRoot,
    [string]$ProgramRoot = (Join-Path $env:ProgramFiles 'DexLanka ERP'),
    [string]$DataRoot = (Join-Path $env:ProgramData 'DexLankaERP'),
    [string]$BootstrapEmail = '',
    [ValidateRange(1, 65535)][int]$ApiPort = 8080,
    [ValidateRange(1, 65535)][int]$PgPort = 5432,
    [string]$BackupPublicKeyFile = '',
    [string]$LanAddress = '',
    [string]$LanSubnet = '',
    [string]$LanHost = '',
    [string]$TlsKeyStoreFile = '',
    [switch]$ShopServer,
    [string]$CloudUrl = '',
    [string]$PairingTokenFile = '',
    [ValidateRange(15, 600)][int]$HealthTimeoutSeconds = 120
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force
. (Join-Path $PSScriptRoot 'ErpApiBinding.ps1')

function Resolve-InstallRoot([string]$Path) {
    $full = [IO.Path]::GetFullPath($Path).TrimEnd('\')
    if ($full -notmatch '^[A-Za-z]:\\.+') { throw "Use a non-root directory on a local Windows drive: $Path" }
    for ($part = $full; $part; $part = Split-Path -Parent $part) {
        $item = Get-Item -LiteralPath $part -Force -ErrorAction SilentlyContinue
        if ($item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Choose a directory without redirected paths: $part"
        }
    }
    return $full
}

function Test-Within([string]$Parent, [string]$Child) {
    return $Parent -eq $Child -or $Child.StartsWith("$Parent\", [StringComparison]::OrdinalIgnoreCase)
}

function Invoke-SetupScript([string]$Root, [string]$Name, [string[]]$Arguments) {
    $path = Join-Path (Join-Path $Root 'scripts') $Name
    $argv = @('-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'RemoteSigned', '-File', $path) + $Arguments
    [void](Invoke-ErpNative -FilePath (Join-Path $PSHOME 'powershell.exe') -ArgumentList $argv)
}

function Invoke-StageScript([string]$Name, [string[]]$Arguments) {
    Invoke-SetupScript $BundleRoot $Name $Arguments
}

function Assert-StagedBundle {
    # Integrity of the extracted payload (authenticity comes from the signed setup executable).
    $manifestFile = Join-Path $BundleRoot 'bundle-manifest.json'
    if (-not (Test-Path -LiteralPath $manifestFile -PathType Leaf)) { throw 'The staged installer is missing bundle-manifest.json.' }
    $manifest = [IO.File]::ReadAllText($manifestFile) | ConvertFrom-Json
    if ($manifest.formatVersion -ne 1) { throw 'The staged installer has an unsupported bundle-manifest.json.' }
    $listed = @{}
    foreach ($entry in @($manifest.files)) {
        $relative = [string]$entry.path
        if ($relative -notmatch '^[A-Za-z0-9_][^\\:*?"<>|]*\z' -or $relative -match '(^|/)\.{1,2}(/|\z)' -or $relative.Contains('//')) {
            throw "bundle-manifest.json lists an unsafe path: $relative"
        }
        $windowsPath = $relative.Replace('/', '\')
        $file = Get-Item -LiteralPath (Join-Path $BundleRoot $windowsPath) -Force -ErrorAction SilentlyContinue
        if (-not $file -or $file.PSIsContainer -or $file.Length -ne [int64]$entry.size -or
            (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash -ne [string]$entry.sha256) {
            throw "The staged installer file $relative does not match bundle-manifest.json."
        }
        $listed[$windowsPath] = $true
    }
    if (@(Get-ChildItem -LiteralPath $BundleRoot -Recurse -Force -File).Count -ne $listed.Count + 1) {
        throw 'The staged installer folder holds files that bundle-manifest.json does not list.'
    }
}

function Set-PackagedWeb($Document) {
    $Document.app | Add-Member -NotePropertyName web -NotePropertyValue @{ enabled = $true } -Force
    $Document.spring | Add-Member -NotePropertyName flyway -NotePropertyValue @{ enabled = $false } -Force
}

# V126: a shop server's own sign-in is never used (the tills sign in to the cloud through it); the layout still needs
# an administrator address for its local database.
$ShopServerAdmin = 'shop-server@localhost.invalid'

function Read-ShopServerSettings {
    if (-not $ShopServer) {
        if ($CloudUrl -or $PairingTokenFile) { throw 'Use -CloudUrl and -PairingTokenFile with -ShopServer.' }
        return $null
    }
    $uri = $null
    if (-not [Uri]::TryCreate($CloudUrl.Trim(), [UriKind]::Absolute, [ref]$uri) -or $uri.Scheme -ne 'https' -or
        $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $uri.AbsolutePath -ne '/') {
        throw 'Give the cloud workspace address as https://host (no path), with -CloudUrl.'
    }
    if (-not $PairingTokenFile -or -not (Test-Path -LiteralPath $PairingTokenFile -PathType Leaf)) {
        throw 'Give the file holding the pairing code from the cloud with -PairingTokenFile.'
    }
    $code = ([IO.File]::ReadAllText((Resolve-Path -LiteralPath $PairingTokenFile).ProviderPath)).Trim()
    if ($code -notmatch '^dlsp1_[A-Za-z0-9_-]{4,200}\.[A-Za-z0-9_-]{40,60}$') {
        throw 'The pairing code file does not hold a shop-server pairing code (it starts with dlsp1_).'
    }
    return @{ Cloud = $uri.GetLeftPart([UriPartial]::Authority); Code = $code }
}

function Set-ShopServer($Document, $Settings) {
    $edgeDir = Join-Path $DataRoot 'edge'
    if (-not (Test-Path -LiteralPath $edgeDir)) { New-Item -ItemType Directory -Path $edgeDir | Out-Null }
    # The device credential and the queue backups live here: the API service writes, nobody else reads.
    Set-ErpAcl -Path $edgeDir -Modify @('NT SERVICE\dexlanka-api')
    $Document.app | Add-Member -NotePropertyName edge -NotePropertyValue @{
        enabled = $true
        'cloud-url' = $Settings.Cloud
        'data-dir' = $edgeDir.Replace('\', '/')
    } -Force
    [void](Write-ErpSecretFile -Path (Join-Path $DataRoot 'keys\api\app.edge.pairing-token') -Value $Settings.Code -Overwrite)
    Write-ErpLog "Shop server: pairs with $($Settings.Cloud) when the service starts." 'STEP'
}

function Save-Config($Document) {
    $temporary = "$configFile.v44"
    [IO.File]::WriteAllText($temporary, ($Document | ConvertTo-Json -Depth 12), [Text.UTF8Encoding]::new($false))
    [IO.File]::Replace($temporary, $configFile, [System.Management.Automation.Language.NullString]::Value)
}

function Assert-PostgresOwnership($Config) {
    $service = Get-CimInstance Win32_Service -Filter "Name='dexlanka-postgresql'"
    if (-not $service) {
        $port = Get-ErpValue $Config 'postgres.port'
        $listeners = @(Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue)
        if ($listeners.Count -gt 0) {
            $pidFile = Join-Path (Get-ErpPath $Config 'postgres.dataDir') 'postmaster.pid'
            if (-not (Test-Path -LiteralPath $pidFile -PathType Leaf)) { throw "Port $port is already in use." }
            $processId = 0
            $pg = Get-ErpPgProgram $Config 'postgres'
            if (-not [int]::TryParse((Get-Content -LiteralPath $pidFile -TotalCount 1), [ref]$processId) -or
                $processId -le 0 -or ($listeners | Where-Object OwningProcess -ne $processId) -or
                (Get-Process -Id $processId -ErrorAction Stop).Path -ne $pg) {
                throw "Port $port belongs to another process."
            }
        }
        return
    }
    $binary = [regex]::Escape((Get-ErpPgProgram $Config 'pg_ctl'))
    $cluster = [regex]::Escape((Get-ErpPath $Config 'postgres.dataDir'))
    if ($service.PathName -notmatch ('^"?{0}"?(?:\s|$)' -f $binary) -or
        $service.PathName -notmatch ('(?:^|\s)-D\s+"?{0}"?(?:\s|$)' -f $cluster) -or
        $service.StartName -ne 'NT SERVICE\dexlanka-postgresql') {
        throw 'The PostgreSQL service name belongs to a different installation.'
    }
}

function Enable-Backups($Config) {
    $target = Get-ErpPath $Config 'backup.publicKeyFile'
    $created = $false
    if ($BackupPublicKeyFile) {
        $source = (Resolve-Path -LiteralPath $BackupPublicKeyFile).ProviderPath
        if (Test-Path -LiteralPath $target -PathType Leaf) {
            if ((Get-FileHash -LiteralPath $target).Hash -ne (Get-FileHash -LiteralPath $source).Hash) {
                throw 'The installation has a different backup key. Use the existing key or the documented key custody procedure.'
            }
        } else {
            $pem = [IO.File]::ReadAllText($source)
            if ($pem -notmatch '(?s)\A\s*-----BEGIN PUBLIC KEY-----[A-Za-z0-9+/=\r\n]+-----END PUBLIC KEY-----\s*\z') {
                throw 'Select the PEM public backup key from the owner.'
            }
            $stream = [IO.File]::Open($target, [IO.FileMode]::CreateNew)
            try {
                $bytes = [Text.Encoding]::ASCII.GetBytes($pem)
                $stream.Write($bytes, 0, $bytes.Length)
            } finally { $stream.Dispose() }
            $created = $true
        }
    }
    if (Test-Path -LiteralPath $target -PathType Leaf) {
        try {
            Invoke-StageScript 'Backup-ErpDatabase.ps1' @('-ConfigFile', $configFile, '-Label', 'manual')
        } catch {
            if ($created) { Remove-Item -LiteralPath $target }
            throw
        }
        Invoke-SetupScript $ProgramRoot 'Register-ErpBackupTask.ps1' @('-ConfigFile', $configFile)
    } else {
        Write-ErpLog 'Install the public backup key from the owner to enable daily backups.' 'WARN'
    }
}

function Update-ManagedInstall($Config) {
    $upgradeDir = Get-ErpPath $Config 'upgrades.dir'
    $marker = Join-Path $upgradeDir 'installer-pending.json'
    if (Test-Path -LiteralPath $marker -PathType Leaf) {
        $upgrade = [IO.File]::ReadAllText($marker) | ConvertFrom-Json
        if ($upgrade.id -notmatch '^\d{8}_\d{6}$') { throw 'The pending setup upgrade record is invalid.' }
        $attempt = Join-Path $upgradeDir $upgrade.id
        $rollbackFile = Join-Path $attempt 'rollback.json'
        if ((Test-Path -LiteralPath $rollbackFile) -and
            ([IO.File]::ReadAllText($rollbackFile) | ConvertFrom-Json).result -eq 'SUCCEEDED') {
            Remove-Item -LiteralPath $marker
            $upgrade = $null
        } elseif ($upgrade.hash -ne $releaseHash) {
            throw 'Resume with the same release or complete rollback before starting a different upgrade.'
        }
    } else { $upgrade = $null }
    if (-not $upgrade -and
        (Get-FileHash -LiteralPath (Get-ErpPath $Config 'appJar') -Algorithm SHA256).Hash -ne $releaseHash) {
        $id = (Get-Date).ToString('yyyyMMdd_HHmmss')
        if (Test-Path -LiteralPath (Join-Path $upgradeDir $id)) { throw 'An upgrade already used this timestamp. Retry setup.' }
        $upgrade = @{ id = $id; hash = $releaseHash }
        [IO.File]::WriteAllText("$marker.new", ($upgrade | ConvertTo-Json))
        [IO.File]::Move("$marker.new", $marker)
    }
    if ($upgrade) {
        $stateFile = Join-Path (Join-Path $upgradeDir $upgrade.id) 'state.json'
        if (Test-Path -LiteralPath $stateFile -PathType Leaf) {
            $state = [IO.File]::ReadAllText($stateFile) | ConvertFrom-Json
            if ($state.result -eq 'FAILED' -and $state.done.PSObject.Properties['stop-api']) {
                throw "Complete rollback of upgrade $($upgrade.id) before rerunning setup."
            }
        }
        Invoke-StageScript 'Update-ErpServer.ps1' @('-ConfigFile', $configFile, '-NewAppJar', $jar,
            '-UpgradeId', $upgrade.id, '-HealthTimeoutSeconds', "$HealthTimeoutSeconds", '-RollbackOnFailure', '-VerifyWeb')
    }
    [void](Wait-ErpHealth -Url $Config.api.healthUrl -TimeoutSeconds $HealthTimeoutSeconds)
    Assert-ErpPackagedWeb -HealthUrl $Config.api.healthUrl
    Copy-Item -Path (Join-Path $BundleRoot 'scripts\*') -Destination (Join-Path $ProgramRoot 'scripts') -Recurse -Force
    if ($upgrade) { Remove-Item -LiteralPath $marker }
}

$BundleRoot = Resolve-InstallRoot ((Resolve-Path -LiteralPath $BundleRoot).ProviderPath)
$ProgramRoot = Resolve-InstallRoot $ProgramRoot
$DataRoot = Resolve-InstallRoot $DataRoot
if ((Split-Path -Parent $ProgramRoot) -ne $env:ProgramFiles -or
    (Split-Path -Parent $DataRoot) -ne $env:ProgramData) {
    throw 'Use a direct child of Program Files for the program and of ProgramData for the installation data.'
}
if ((Test-Within $ProgramRoot $DataRoot) -or (Test-Within $DataRoot $ProgramRoot) -or
    (Test-Within $BundleRoot $ProgramRoot) -or (Test-Within $ProgramRoot $BundleRoot) -or
    (Test-Within $BundleRoot $DataRoot) -or (Test-Within $DataRoot $BundleRoot)) {
    throw 'Use separate bundle, program and data folders.'
}
$jar = Join-Path $BundleRoot 'app\erp-api.jar'
$required = @('app\erp-api.jar', 'runtime\bin\java.exe', 'pgsql\bin\pg_ctl.exe', 'service\dexlanka-api.exe',
    'scripts\Install-ErpLayout.ps1', 'scripts\Initialize-ErpPostgres.ps1', 'scripts\Register-ErpApiService.ps1',
    'scripts\ErpApiBinding.ps1', 'scripts\Set-ErpLanFirewall.ps1', 'scripts\Update-ErpServer.ps1',
    'scripts\Register-ErpBackupTask.ps1', 'scripts\Backup-ErpDatabase.ps1')
foreach ($file in $required) {
    if (-not (Test-Path -LiteralPath (Join-Path $BundleRoot $file) -PathType Leaf)) {
        throw "The staged installer is missing $file."
    }
}
function Assert-StagedRuntime {
    $java = Join-Path $BundleRoot 'runtime\bin\java.exe'
    try {
        [void](Invoke-ErpNative -FilePath $java -ArgumentList @('-version') -TimeoutSeconds 20 -Quiet)
        foreach ($binary in 'initdb.exe', 'postgres.exe') {
            $path = Join-Path $BundleRoot "pgsql\bin\$binary"
            [void](Invoke-ErpNative -FilePath $path -ArgumentList @('--version') -TimeoutSeconds 20 -Quiet)
        }
    } catch {
        throw "The bundled runtime could not start. Check the vendor prerequisites, including the Microsoft Visual C++ x64 runtime for PostgreSQL. $($_.Exception.Message)"
    }
}

Assert-StagedBundle
$configFile = Join-Path $DataRoot 'config\dexlanka.json'
$installMarker = Join-Path $ProgramRoot '.dexlanka-installing'
$payloadMarker = Join-Path $ProgramRoot '.dexlanka-payload-ready'
$releaseHash = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
$specifiedApiPort = $PSBoundParameters.ContainsKey('ApiPort')
$specifiedPgPort = $PSBoundParameters.ContainsKey('PgPort')

function Install-ManagedServer {
    $pending = Test-Path -LiteralPath $installMarker -PathType Leaf
    $shop = Read-ShopServerSettings
    if ($shop -and -not $BootstrapEmail) { $script:BootstrapEmail = $ShopServerAdmin }
    $lan = [bool]($LanAddress -or $LanSubnet -or $LanHost -or $TlsKeyStoreFile)

    if ((Test-Path -LiteralPath $configFile -PathType Leaf) -and -not $pending) {
        $config = Read-ErpConfig $configFile
        if ((Resolve-InstallRoot (Get-ErpPath $config 'installation.programRoot')) -ne $ProgramRoot -or
            (Resolve-InstallRoot (Get-ErpPath $config 'installation.dataRoot')) -ne $DataRoot) {
            throw 'Choose the program and data folders from the existing configuration.'
        }
        if ($shop) { throw 'This computer already has an installation. Use Set-ErpShopServer.ps1 to pair it again.' }
        if ($lan -or ($specifiedApiPort -and $ApiPort -ne (Get-ErpValue $config 'api.port')) -or
            ($specifiedPgPort -and $PgPort -ne (Get-ErpValue $config 'postgres.port'))) {
            throw 'Use the existing network settings for an application upgrade.'
        }
        $document = [IO.File]::ReadAllText($configFile) | ConvertFrom-Json
        if (-not $document.app.PSObject.Properties['web'] -or -not $document.app.web.enabled) {
            throw 'Upgrades require an existing managed installation with packaged web hosting.'
        }
        Assert-PostgresOwnership $config
        if (-not (Get-ErpService (Get-ErpValue $config 'api.serviceName')) -or
            -not (Get-ErpService (Get-ErpValue $config 'postgres.serviceName'))) {
            throw 'The managed API and PostgreSQL services must exist before upgrading this installation.'
        }
        Invoke-StageScript 'Register-ErpApiService.ps1' @('-ConfigFile', $configFile, '-CheckOnly')
        if ($BackupPublicKeyFile) { Enable-Backups $config }
        if (-not (Test-Path -LiteralPath (Get-ErpPath $config 'backup.publicKeyFile') -PathType Leaf)) {
            throw 'Install the public backup key from the owner so setup can create an encrypted backup.'
        }
        Update-ManagedInstall $config
        Write-ErpLog 'Application upgrade complete.' 'STEP'
        return
    }

    if ($BootstrapEmail -notmatch '^[^@\s"\\${}\p{Cc}]+@[^@\s"\\${}\p{Cc}]+\z') { throw 'Supply a valid administrator email with -BootstrapEmail.' }
    if ($ApiPort -eq $PgPort) { throw 'Choose different ports for the API and PostgreSQL.' }
    Assert-StagedRuntime
    if ($lan) {
        if (-not $LanAddress -or -not $LanSubnet -or -not $TlsKeyStoreFile) {
            throw 'LAN setup needs -LanAddress, -LanSubnet and -TlsKeyStoreFile.'
        }
        if ($LanAddress -notmatch '^\d{1,3}(\.\d{1,3}){3}$' -or $LanAddress.StartsWith('127.') -or
            -not (Get-NetIPAddress -AddressFamily IPv4 -IPAddress $LanAddress -ErrorAction SilentlyContinue)) {
            throw 'Use an IPv4 address assigned to a LAN interface on this host.'
        }
        $LanSubnet = ConvertTo-ErpLanSubnet $LanSubnet '-LanSubnet'
        if (-not $LanHost) { $LanHost = $LanAddress }
        if ($LanHost -notmatch '^[A-Za-z0-9][A-Za-z0-9.-]{0,252}$' -or
            $LanAddress -notin [Net.Dns]::GetHostAddresses($LanHost).IPAddressToString) {
            throw 'The certificate hostname must resolve to the selected LAN address.'
        }
        $TlsKeyStoreFile = (Resolve-Path -LiteralPath $TlsKeyStoreFile).ProviderPath
    }

    if ($pending) {
        if ([IO.File]::ReadAllText($installMarker) -ne $releaseHash) { throw 'Resume setup with the same staged release.' }
    } else {
        if ((Test-Path -LiteralPath $DataRoot) -or
            ((Test-Path -LiteralPath $ProgramRoot) -and (Get-ChildItem -LiteralPath $ProgramRoot -Force))) {
            throw 'Use new program and data directories for a first installation.'
        }
        if ((Get-ErpService 'dexlanka-api') -or (Get-ErpService 'dexlanka-postgresql')) {
            throw 'A DexLanka service already exists. Use its existing installation configuration.'
        }
        foreach ($port in $PgPort, $ApiPort) {
            if (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue) {
                throw "Port $port is in use. Select another port for the new installation."
            }
        }
        New-Item -ItemType Directory -Path $ProgramRoot -Force | Out-Null
        Set-ErpAcl -Path $ProgramRoot -Read @('NT SERVICE\dexlanka-api', 'NT SERVICE\dexlanka-postgresql')
        [IO.File]::WriteAllText($installMarker, $releaseHash)
    }
    if (-not (Test-Path -LiteralPath $DataRoot)) {
        New-Item -ItemType Directory -Path $DataRoot | Out-Null
        Set-ErpAcl -Path $DataRoot
    }
    if (-not (Test-Path -LiteralPath $payloadMarker -PathType Leaf)) {
        foreach ($folder in 'app', 'runtime', 'pgsql', 'service', 'scripts') {
            Copy-Item -LiteralPath (Join-Path $BundleRoot $folder) -Destination $ProgramRoot -Recurse -Force
        }
        [IO.File]::WriteAllText($payloadMarker, $releaseHash)
    }

    Invoke-StageScript 'Install-ErpLayout.ps1' @('-ProgramRoot', $ProgramRoot, '-DataRoot', $DataRoot,
        '-BootstrapEmail', $BootstrapEmail, '-ApiPort', "$ApiPort", '-PgPort', "$PgPort")
    $config = Read-ErpConfig $configFile
    Assert-PostgresOwnership $config
    $document = [IO.File]::ReadAllText($configFile) | ConvertFrom-Json
    if ($config.api.port -ne [string]$ApiPort -or $config.postgres.port -ne [string]$PgPort -or
        $document.app.'bootstrap-email' -ne $BootstrapEmail) {
        throw 'Resume setup with the original API and PostgreSQL ports and administrator email.'
    }
    Set-PackagedWeb $document
    if ($shop) { Set-ShopServer $document $shop }
    $document.server | Add-Member -NotePropertyName servlet -NotePropertyValue @{
        session = @{ cookie = @{ secure = $lan } }
    } -Force

    if ($lan) {
        $p12 = Join-Path $DataRoot 'config\api-tls.p12'
        $passwordFile = Join-Path $DataRoot 'keys\api\server.ssl.key-store-password'
        if (-not (Test-Path -LiteralPath $p12 -PathType Leaf)) {
            Copy-Item -LiteralPath $TlsKeyStoreFile -Destination $p12
        } elseif ((Get-FileHash -LiteralPath $p12).Hash -ne (Get-FileHash -LiteralPath $TlsKeyStoreFile).Hash) {
            throw 'Resume with the same TLS keystore.'
        }
        if (-not (Test-Path -LiteralPath $passwordFile -PathType Leaf)) {
            $password = Read-Host 'PKCS#12 keystore password' -AsSecureString
            $buffer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($password)
            try {
                $plain = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($buffer)
                if (-not $plain) { throw 'The PKCS#12 keystore needs a password.' }
                [void](Write-ErpSecretFile -Path $passwordFile -Value $plain)
            } finally {
                [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($buffer)
                $plain = $null
                $password.Dispose()
            }
        }
        $document.server.address = $LanAddress
        $document.server | Add-Member -NotePropertyName ssl -NotePropertyValue @{
            enabled = $true
            'key-store' = ([Uri]::new($p12)).AbsoluteUri
            'key-store-type' = 'PKCS12'
        } -Force
        $document.dexlanka.api.healthUrl = "https://$($LanHost):$($config.api.port)/api/health"
        $document.dexlanka.api | Add-Member -NotePropertyName lanSubnet -NotePropertyValue $LanSubnet -Force
    } elseif ($document.server.address -ne '127.0.0.1') {
        throw 'Resume this installation using its LAN and TLS settings.'
    }
    Save-Config $document

    $bootstrapPath = Join-Path $DataRoot 'keys\api\app.bootstrap-password'
    [void](Write-ErpSecretFile -Path $bootstrapPath -Value (New-ErpSecret))
    Invoke-StageScript 'Initialize-ErpPostgres.ps1' @('-ConfigFile', $configFile, '-Migrate', '-ManagedInstall')
    if (Get-ErpService 'dexlanka-api') {
        Invoke-StageScript 'Register-ErpApiService.ps1' @('-ConfigFile', $configFile, '-CheckOnly')
        Stop-ErpApi -Config $config
    }
    Invoke-StageScript 'Register-ErpApiService.ps1' @('-ConfigFile', $configFile)
    $config = Read-ErpConfig $configFile
    Start-Service -Name 'dexlanka-api'
    [void](Wait-ErpHealth -Url $config.api.healthUrl -TimeoutSeconds $HealthTimeoutSeconds)
    Assert-ErpPackagedWeb -HealthUrl $config.api.healthUrl
    Enable-Backups $config
    Invoke-StageScript 'Set-ErpLanFirewall.ps1' @('-ConfigFile', $configFile)
    Set-Service -Name 'dexlanka-api' -StartupType Automatic
    Remove-Item -LiteralPath $installMarker, $payloadMarker
    if ($shop) {
        Write-ErpLog 'Shop server setup complete. Check pairing and the cloud link on /edge/status.' 'STEP'
    } else {
        Write-ErpLog "Setup complete. The initial password file is $bootstrapPath (administrator access)." 'STEP'
    }
    Write-ErpLog ("Open {0}" -f ([Uri]$config.api.healthUrl).GetLeftPart([UriPartial]::Authority))
}

$lock = [Threading.Mutex]::new($false, 'Global\DexLankaERP-Setup')
$locked = $false
try {
    try { $locked = $lock.WaitOne(0) } catch [Threading.AbandonedMutexException] { $locked = $true }
    if (-not $locked) { throw 'Another DexLanka ERP setup is already running.' }
    Install-ManagedServer
} finally {
    if ($locked) { $lock.ReleaseMutex() }
    $lock.Dispose()
}
