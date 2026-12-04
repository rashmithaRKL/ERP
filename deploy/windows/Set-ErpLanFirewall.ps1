#Requires -Version 5.1
<#
.SYNOPSIS
    Configures the DexLanka ERP inbound HTTPS rule for an explicitly configured IPv4 LAN (V44).

.DESCRIPTION
    Uses the persistent local policy store, the configured API listen address and port, the bundled Java
    executable and the configured IPv4 CIDR, on Domain and Private profiles. Single-PC mode or -Remove
    removes the installer-owned rule if present. An unrelated rule with the same name is a conflict.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$ConfigFile,
    [switch]$Remove
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force
. (Join-Path $PSScriptRoot 'ErpApiBinding.ps1')

if (-not (Test-ErpElevated)) { throw 'Managing the DexLanka ERP firewall rule requires an elevated PowerShell.' }
$config = Read-ErpConfig $ConfigFile
$binding = if (-not $Remove) { Get-ErpApiBinding $config }
$ruleName = 'DexLankaERP-Api-Https-Lan'
$owner = 'DexLanka ERP installer-managed LAN HTTPS rule.'
$rules = @(Get-NetFirewallRule -PolicyStore PersistentStore | Where-Object { $_.Name -eq $ruleName })
if ($rules.Count -gt 1 -or ($rules.Count -eq 1 -and $rules[0].Description -cne $owner)) {
    throw "Firewall rule $ruleName already exists and is not owned by the DexLanka ERP installer."
}
if ($Remove -or -not $binding.LanSubnet) {
    if ($rules.Count -eq 1) {
        Remove-NetFirewallRule -InputObject $rules[0]
        Write-ErpLog 'Removed the DexLanka ERP LAN firewall rule.'
    }
    return
}

$programRoot = [System.IO.Path]::GetFullPath((Get-ErpPath $config 'installation.programRoot'))
$java = Get-ErpJava $config
if ($java -ne (Join-Path $programRoot 'runtime\bin\java.exe')) {
    throw 'The LAN firewall rule requires the bundled Java runtime under the installation program root.'
}
$rule = @{
    Direction = 'Inbound'
    Action = 'Allow'
    Enabled = 'True'
    Profile = @('Domain', 'Private')
    EdgeTraversalPolicy = 'Block'
    Protocol = 'TCP'
    LocalAddress = $binding.Address
    LocalPort = $binding.Port
    RemoteAddress = $binding.LanSubnet
    Program = $java
}
if ($rules.Count -eq 1) {
    Set-NetFirewallRule -InputObject $rules[0] @rule
} else {
    New-NetFirewallRule -PolicyStore PersistentStore -Name $ruleName -DisplayName 'DexLanka ERP LAN HTTPS' -Description $owner @rule | Out-Null
}
Write-ErpLog "Allowed inbound HTTPS to $($binding.Address):$($binding.Port) from $($binding.LanSubnet) on Domain and Private profiles."
