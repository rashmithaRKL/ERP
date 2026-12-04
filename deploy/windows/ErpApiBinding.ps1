#Requires -Version 5.1
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'

function ConvertTo-ErpIpv4Address {
    param([string]$Value, [string]$Setting)

    $address = $null
    if ($Value -notmatch '^(0|[1-9][0-9]{0,2})(\.(0|[1-9][0-9]{0,2})){3}$' -or
        -not [System.Net.IPAddress]::TryParse($Value, [ref]$address)) {
        throw "$Setting must be a dotted-decimal IPv4 address."
    }
    return $address
}

function Get-ErpApiBinding {
    param([Parameter(Mandatory)]$Config)

    # Read-ErpConfig returns the dexlanka section. Spring's server settings are at the root of the same file.
    $root = [System.IO.File]::ReadAllText($Config.ConfigFile) | ConvertFrom-Json
    $address = ConvertTo-ErpIpv4Address (Get-ErpValue $root 'server.address' '127.0.0.1') 'server.address'
    $apiPort = [string](Get-ErpValue $Config 'api.port' 8080)
    $serverPort = [string](Get-ErpValue $root 'server.port' '${dexlanka.api.port}')
    if ($apiPort -notmatch '^[1-9][0-9]{0,4}$' -or [int]$apiPort -gt 65535) {
        throw 'dexlanka.api.port must be an integer from 1 through 65535.'
    }
    if ($serverPort -ne '${dexlanka.api.port}' -and $serverPort -ne $apiPort) {
        throw 'server.port must match dexlanka.api.port.'
    }
    if ([int]$apiPort -eq [int](Get-ErpValue $Config 'postgres.port' 5432)) {
        throw 'The API and PostgreSQL must use different ports.'
    }

    $tls = $false
    if (-not [bool]::TryParse([string](Get-ErpValue $root 'server.ssl.enabled' $false), [ref]$tls)) {
        throw 'server.ssl.enabled must be true or false.'
    }
    $lanSubnet = [string](Get-ErpValue $Config 'api.lanSubnet' '')
    $isLoopback = [System.Net.IPAddress]::IsLoopback($address)
    if ($lanSubnet) {
        $firstOctet = $address.GetAddressBytes()[0]
        if (-not $tls -or $isLoopback -or $firstOctet -eq 0 -or $firstOctet -ge 224) {
            throw 'LAN mode requires server.ssl.enabled=true and an explicit non-loopback IPv4 unicast address.'
        }
        if ($lanSubnet -notmatch '^([^/]+)/([1-9]|[12][0-9]|3[0-2])$') {
            throw 'dexlanka.api.lanSubnet must specify one IPv4 CIDR with a prefix from /1 through /32.'
        }
        $prefix = [int]$Matches[2]
        $network = ConvertTo-ErpIpv4Address $Matches[1] 'dexlanka.api.lanSubnet'
        $networkBytes = $network.GetAddressBytes()
        $hostBits = 32 - $prefix
        for ($octet = 3; $octet -ge 0 -and $hostBits -gt 0; $octet--) {
            $bitsToClear = [Math]::Min($hostBits, 8)
            $networkBytes[$octet] = ($networkBytes[$octet] -shr $bitsToClear) -shl $bitsToClear
            $hostBits -= $bitsToClear
        }
        $networkAddress = [System.Net.IPAddress]::new($networkBytes)
        $lanSubnet = "$networkAddress/$prefix"
    } elseif (-not $isLoopback) {
        throw 'Single-PC mode requires an IPv4 loopback address. Configure a LAN subnet and TLS for LAN mode.'
    }
    return [pscustomobject]@{ Address = $address.ToString(); Port = [int]$apiPort; Tls = $tls; LanSubnet = $lanSubnet }
}
