#Requires -Version 5.1
<#
.SYNOPSIS
    Stages the DexLanka ERP API Windows service under its virtual account (V44).

.DESCRIPTION
    Writes the WinSW XML next to the bundled dexlanka-api.exe and registers it with the Windows Service Control
    Manager. The installer starts the API after the database has been migrated, then enables automatic startup
    after verification. To repair an existing registration, first stop the installer-owned service.

.PARAMETER CheckOnly
    Verifies ownership without changing the service. Returns true if the installation owns the registration,
    false if the service is absent, or raises an error if the name or XML file is in use by another installation.

.PARAMETER Remove
    Stops and removes the installer-owned service and its WinSW XML. The installed configuration, logs and
    database remain available.
#>
[CmdletBinding(DefaultParameterSetName = 'Register')]
param(
    [Parameter(Mandatory)][string]$ConfigFile,
    [Parameter(Mandatory, ParameterSetName = 'Remove')][switch]$Remove,
    [Parameter(Mandatory, ParameterSetName = 'CheckOnly')][switch]$CheckOnly
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force
. (Join-Path $PSScriptRoot 'ErpApiBinding.ps1')

if (-not (Test-ErpElevated)) { throw 'Managing the DexLanka ERP service requires an elevated PowerShell.' }
$config = Read-ErpConfig $ConfigFile
$serviceName = 'dexlanka-api'
$account = "NT SERVICE\$serviceName"
$postgresService = 'dexlanka-postgresql'
$postgresAccount = "NT SERVICE\$postgresService"
if ((Get-ErpValue $config 'api.serviceName' $serviceName) -ne $serviceName -or
    (Get-ErpValue $config 'api.serviceAccount' $account) -ne $account -or
    (Get-ErpValue $config 'api.processMode' $false)) {
    throw "The V44 API service must use $serviceName under $account with processMode disabled."
}

$programRoot = Get-ErpPath $config 'installation.programRoot'
if ($programRoot -notmatch '^[A-Za-z]:\\') { throw 'The program root must be an absolute path on a local drive.' }
$programRoot = [System.IO.Path]::GetFullPath($programRoot)
$wrapper = Join-Path $programRoot 'service\dexlanka-api.exe'
$imagePath = '"' + $wrapper + '"'
$xmlPath = [System.IO.Path]::ChangeExtension($wrapper, '.xml')
$displayName = 'DexLanka ERP API'
$description = 'DexLanka ERP API (managed by the DexLanka ERP installer)'
$sc = Join-Path $env:SystemRoot 'System32\sc.exe'

$service = Get-CimInstance -ClassName Win32_Service -Filter "Name = '$serviceName'"
if ($service -and ($service.PathName -ne $imagePath -or $service.StartName -ne $account)) {
    throw "Service $serviceName already exists and is not registered to $wrapper under $account."
}
$hasXml = Test-Path -LiteralPath $xmlPath
if ($hasXml) {
    $readerSettings = New-Object System.Xml.XmlReaderSettings
    $readerSettings.DtdProcessing = 'Prohibit'
    $reader = [System.Xml.XmlReader]::Create($xmlPath, $readerSettings)
    try {
        $xml = New-Object System.Xml.XmlDocument
        $xml.Load($reader)
    } finally {
        $reader.Close()
    }
    $configNode = $xml.SelectSingleNode("/service[id='$serviceName' and description='$description']/env[@name='DEXLANKA_CONFIG']")
    if (-not $configNode -or $configNode.GetAttribute('value') -ne $config.ConfigFile) {
        throw "WinSW configuration $xmlPath belongs to a different installation."
    }
}

if ($CheckOnly) { return [bool]$service }
if ($Remove) {
    if ($service) {
        if ($service.State -ne 'Stopped') { Stop-Service -Name $serviceName }
        Invoke-ErpNative -FilePath $sc -ArgumentList @('delete', $serviceName) | Out-Null
    }
    if ($hasXml) { Remove-Item -LiteralPath $xmlPath }
    return
}

if ($service -and $service.State -ne 'Stopped') { throw "Stop $serviceName before staging it." }
if ((Get-ErpValue $config 'postgres.serviceName' $postgresService) -ne $postgresService -or
    (Get-ErpValue $config 'postgres.serviceAccount' $postgresAccount) -ne $postgresAccount) {
    throw "The V44 API service requires $postgresService under $postgresAccount."
}
$databaseService = Get-CimInstance -ClassName Win32_Service -Filter "Name = '$postgresService'"
if (-not $databaseService -or $databaseService.StartName -ne $postgresAccount) {
    throw "Initialize the V35 PostgreSQL service $postgresService before staging the API service."
}

$binding = Get-ErpApiBinding $config
$java = Get-ErpJava $config
$appJar = Get-ErpPath $config 'appJar'
if ($java -ne (Join-Path $programRoot 'runtime\bin\java.exe') -or
    $appJar -ne (Join-Path $programRoot 'app\erp-api.jar')) {
    throw 'The API service requires the Java runtime and API jar under the installation program root.'
}
$logDir = Join-Path (Get-ErpPath $config 'installation.dataRoot') 'logs\api'
foreach ($file in @($wrapper, $appJar)) {
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { throw "Required bundled file missing: $file" }
}
if (-not (Test-Path -LiteralPath $logDir -PathType Container)) { throw 'Prepare the V35 data layout before staging the API.' }
# WinSW expands Windows environment references in XML values. Reject paths that it would interpret rather than use.
foreach ($path in @($java, $appJar, $logDir, $config.ConfigFile)) {
    if ($path -match '%[^%]+%') { throw "Paths for the API service cannot contain environment references: $path" }
}

$tls = $binding.Tls.ToString().ToLowerInvariant()
$arguments = Join-ErpArguments @(
    '-Xmx512m', '-jar', $appJar, '--spring.profiles.active=production', '--spring.flyway.enabled=false',
    "--server.address=$($binding.Address)", "--server.port=$($binding.Port)", "--server.ssl.enabled=$tls"
)
$settings = New-Object System.Xml.XmlWriterSettings
$settings.Indent = $true
$settings.Encoding = New-Object System.Text.UTF8Encoding $false
$tempXml = "$xmlPath.$([Guid]::NewGuid()).tmp"
$created = $false
try {
    $writer = [System.Xml.XmlWriter]::Create($tempXml, $settings)
    try {
        $writer.WriteStartDocument()
        $writer.WriteStartElement('service')
        $writer.WriteElementString('id', $serviceName)
        $writer.WriteElementString('name', $displayName)
        $writer.WriteElementString('description', $description)
        $writer.WriteElementString('executable', $java)
        $writer.WriteElementString('arguments', $arguments)
        $writer.WriteElementString('workingdirectory', (Split-Path -Parent $appJar))
        $writer.WriteElementString('logpath', $logDir)
        $writer.WriteStartElement('log')
        $writer.WriteAttributeString('mode', 'roll-by-size')
        $writer.WriteElementString('sizeThreshold', '10240')
        $writer.WriteElementString('keepFiles', '8')
        $writer.WriteEndElement()
        $writer.WriteElementString('stoptimeout', '45 sec')
        $environment = [ordered]@{
            DEXLANKA_CONFIG = $config.ConfigFile
            SPRING_FLYWAY_ENABLED = 'false'
            JAVA_TOOL_OPTIONS = ''
            JDK_JAVA_OPTIONS = ''
            _JAVA_OPTIONS = ''
        }
        foreach ($name in $environment.Keys) {
            $writer.WriteStartElement('env')
            $writer.WriteAttributeString('name', $name)
            $writer.WriteAttributeString('value', $environment[$name])
            $writer.WriteEndElement()
        }
        $writer.WriteEndElement()
        $writer.WriteEndDocument()
    } finally {
        $writer.Close()
    }

    # CreateService requires a null password for virtual accounts. Omitting password= passes no credential.
    if ($service) {
        Invoke-ErpNative -FilePath $sc -ArgumentList @('config', $serviceName, 'start=', 'demand', 'depend=', $postgresService) | Out-Null
    } else {
        Invoke-ErpNative -FilePath $sc -ArgumentList @(
            'create', $serviceName, 'type=', 'own', 'start=', 'demand', 'binpath=', $imagePath,
            'obj=', $account, 'depend=', $postgresService, 'displayname=', $displayName
        ) | Out-Null
        $created = $true
    }
    $registered = Get-CimInstance -ClassName Win32_Service -Filter "Name = '$serviceName'"
    if (-not $registered -or $registered.PathName -ne $imagePath -or $registered.StartName -ne $account) {
        throw 'Service Control Manager did not register the intended API executable and virtual account.'
    }
    Invoke-ErpNative -FilePath $sc -ArgumentList @('description', $serviceName, $description) | Out-Null
    Invoke-ErpNative -FilePath $sc -ArgumentList @(
        'failure', $serviceName, 'reset=', '86400', 'actions=', 'restart/60000/restart/60000/restart/300000'
    ) | Out-Null
    Invoke-ErpNative -FilePath $sc -ArgumentList @('failureflag', $serviceName, '1') | Out-Null
    if (-not [System.Diagnostics.EventLog]::SourceExists($serviceName)) {
        [System.Diagnostics.EventLog]::CreateEventSource($serviceName, 'Application')
    }
    if ($hasXml) {
        [System.IO.File]::Replace($tempXml, $xmlPath, [System.Management.Automation.Language.NullString]::Value)
    } else {
        [System.IO.File]::Move($tempXml, $xmlPath)
    }
} catch {
    if ($created) {
        try { Invoke-ErpNative -FilePath $sc -ArgumentList @('delete', $serviceName) | Out-Null }
        catch { Write-Warning "The stopped service $serviceName needs removal before retrying: $($_.Exception.Message)" }
    }
    throw
} finally {
    if (Test-Path -LiteralPath $tempXml) { Remove-Item -LiteralPath $tempXml }
}
Write-ErpLog "Staged $serviceName under $account for the installer to start." 'STEP'
