#Requires -Version 5.1
<#
.SYNOPSIS
    Creates the owner's backup key pair (V35): the public key encrypts backups on the server, the private key (kept
    offline by the owner) is the only thing that can restore them.

.DESCRIPTION
    Generates a 4096-bit RSA key pair with the server tool (JDK cryptography only) and writes
      <OutputDirectory>\dexlanka-backup-<key id>.public.pem   (give to the server: keys\backup-public.pem)
      <OutputDirectory>\dexlanka-backup-<key id>.private.json (passphrase-protected: PBKDF2-HMAC-SHA256, AES-256-GCM)
    Run it on the owner's own computer or on the server with -OutputDirectory on a removable drive, never into the
    ERP data folder. The passphrase (at least 16 characters) is asked twice and never shown or stored.

    Custody (see docs/deployment/OPERATIONS.md, "Key custody"): keep the private key file and its passphrase apart,
    in at least two offline places (for example two USB drives in two locked locations, plus the passphrase in a
    sealed envelope or the company's password manager). Losing both the private key or its passphrase makes every
    backup unreadable; anyone holding both can read every backup.

.PARAMETER InstallPublicKey
    Also copy the public key to the server's dexlanka.backup.publicKeyFile (needs -ConfigFile).

.PARAMETER PassphraseFile
    Non-interactive use (tests and drills only): read the passphrase from this file.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$OutputDirectory,
    [string]$ConfigFile = $(if ($env:DEXLANKA_CONFIG) { $env:DEXLANKA_CONFIG } else { Join-Path $env:ProgramData 'DexLankaERP\config\dexlanka.json' }),
    [switch]$InstallPublicKey,
    [string]$PassphraseFile = $null
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'DexLankaErp.psm1') -Force

$config = Read-ErpConfig $ConfigFile
$dataRoot = Get-ErpPath $config 'installation.dataRoot'
$out = (New-Item -ItemType Directory -Path $OutputDirectory -Force).FullName
if ($out.StartsWith($dataRoot, [StringComparison]::OrdinalIgnoreCase) -and -not $PassphraseFile) {
    throw "Do not create the private key inside the ERP data folder ($dataRoot); use a removable drive"
}
$stamp = (Get-Date).ToString('yyyyMMdd-HHmmss')
$public = Join-Path $out "dexlanka-backup-$stamp.public.pem"
$private = Join-Path $out "dexlanka-backup-$stamp.private.json"

$toolArgs = @('--public-out', $public, '--private-out', $private)
$stdin = $null
if ($PassphraseFile) {
    $toolArgs += @('--passphrase-file', $PassphraseFile)
} else {
    $a = Read-Host -AsSecureString 'Passphrase for the backup private key (at least 16 characters)'
    $b = Read-Host -AsSecureString 'Repeat the passphrase'
    $pa = [Runtime.InteropServices.Marshal]::PtrToStringBSTR([Runtime.InteropServices.Marshal]::SecureStringToBSTR($a))
    $pb = [Runtime.InteropServices.Marshal]::PtrToStringBSTR([Runtime.InteropServices.Marshal]::SecureStringToBSTR($b))
    if ($pa -cne $pb) { throw 'The passphrases do not match' }
    $toolArgs += '--passphrase-stdin'
    $stdin = $pa + "`n"
    $pa = $null; $pb = $null
}
$r = Invoke-ErpServerTool -Config $config -Command keygen -ArgumentList $toolArgs -StandardInput $stdin
$stdin = $null
$keyId = [string]$r.keyId
$finalPublic = Join-Path $out ("dexlanka-backup-{0}.public.pem" -f $keyId.Substring(0, 16))
$finalPrivate = Join-Path $out ("dexlanka-backup-{0}.private.json" -f $keyId.Substring(0, 16))
Move-Item -LiteralPath $public -Destination $finalPublic
Move-Item -LiteralPath $private -Destination $finalPrivate
Write-ErpLog "Backup key pair created. Key id: $keyId" 'STEP'
Write-ErpLog "  public key : $finalPublic"
Write-ErpLog "  private key: $finalPrivate  (offline custody; never on the server)"

if ($InstallPublicKey) {
    $target = Get-ErpPath $config 'backup.publicKeyFile'
    if (Test-Path -LiteralPath $target) {
        $old = Invoke-ErpServerTool -Config $config -Command key-id -ArgumentList @('--public-key', $target)
        Write-ErpLog "Replacing the server's backup public key (old key id $($old.keyId)); backups made with it still need the OLD private key" 'WARN'
        Copy-Item -LiteralPath $target -Destination ("$target.{0}.previous" -f $old.keyId.Substring(0, 16)) -Force
    }
    Copy-Item -LiteralPath $finalPublic -Destination $target -Force
    Write-ErpLog "Installed as $target; the next backup uses key $($keyId.Substring(0, 16))"
}
