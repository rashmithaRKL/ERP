#Requires -Version 5.1
#Requires -RunAsAdministrator
<#
.SYNOPSIS
    Pairs an installed DexLanka ERP shop server again (V126).

.DESCRIPTION
    After the old shop server was revoked in the cloud (Point of sale, Setup, Shop servers, Revoke), an administrator
    creates a new one there and copies its one-time pairing code into a file. This script puts the code in the API's
    protected config tree and restarts the service, which pairs on start. Sales the old pairing still held stay in
    the queue backups under <DataRoot>\edge\queue-backups. A shop server that is not revoked keeps its pairing:
    revoke it in the cloud first.

.EXAMPLE
    .\Set-ErpShopServer.ps1 -PairingTokenFile C:\Users\owner\Desktop\pairing.txt
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$PairingTokenFile,
    [string]$DataRoot = (Join-Path $env:ProgramData 'DexLankaERP'),
    [ValidateRange(15, 600)][int]$HealthTimeoutSeconds = 120
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force

$configFile = Join-Path $DataRoot 'config\dexlanka.json'
$config = Read-ErpConfig $configFile
$document = [IO.File]::ReadAllText($configFile) | ConvertFrom-Json
if (-not $document.app.PSObject.Properties['edge'] -or -not $document.app.edge.enabled) {
    throw 'This installation is not a shop server. Install one with the shop-server option.'
}
if (-not (Test-Path -LiteralPath $PairingTokenFile -PathType Leaf)) { throw 'Give the file holding the pairing code.' }
$code = ([IO.File]::ReadAllText((Resolve-Path -LiteralPath $PairingTokenFile).ProviderPath)).Trim()
if ($code -notmatch '^dlsp1_[A-Za-z0-9_-]{4,200}\.[A-Za-z0-9_-]{40,60}$') {
    throw 'The file does not hold a shop-server pairing code (it starts with dlsp1_).'
}
[void](Write-ErpSecretFile -Path (Join-Path $DataRoot 'keys\api\app.edge.pairing-token') -Value $code -Overwrite)
$code = $null
Stop-ErpApi -Config $config
Start-Service -Name (Get-ErpValue $config 'api.serviceName' 'dexlanka-api')
[void](Wait-ErpHealth -Url $config.api.healthUrl -TimeoutSeconds $HealthTimeoutSeconds)
Write-ErpLog ("Shop server restarted with the new pairing code. Check {0}/edge/status." -f `
    ([Uri]$config.api.healthUrl).GetLeftPart([UriPartial]::Authority)) 'STEP'
