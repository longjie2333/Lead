#requires -Version 7.3
param(
    [Parameter(Mandatory)][string]$Domain,
    [string]$OutputDirectory = (Join-Path $HOME 'Lead-Private'),
    [switch]$BlockSelfControl,
    [ValidateSet('gost','cloudflare')][string]$Provider = 'gost'
)
$ErrorActionPreference = 'Stop'
$Domain = $Domain.Trim().ToLowerInvariant()
if ($Domain -notmatch '^(?=.{3,235}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$') {
    throw 'Expected a base DNS domain, without a scheme or port.'
}
$directory = [IO.Path]::GetFullPath($OutputDirectory, $PWD.Path)
$root = [IO.Path]::GetFullPath((Split-Path -Parent $PSScriptRoot))
if ($directory -eq $root -or $directory.StartsWith($root + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Choose a private directory outside the repository.'
}
if (Test-Path -LiteralPath $directory) { throw 'Choose a new output folder to preserve existing keys.' }
if ($Provider -eq 'cloudflare') {
    $config = Get-Content (Join-Path $PSScriptRoot 'lead.cloudflare.example.json') -Raw | ConvertFrom-Json
    $config.tunnelToken = (Read-Host 'Cloudflare Tunnel Token' -MaskInput).Trim()
    if (-not $config.tunnelToken) { throw 'Tunnel Token is required.' }
} else {
    $config = Get-Content (Join-Path $PSScriptRoot 'lead.example.json') -Raw | ConvertFrom-Json
    $yaml = Get-Content (Join-Path $PSScriptRoot 'gost.example.yaml') -Raw
    $yaml = $yaml.Replace($config.tunnelID, ($config.tunnelID = [guid]::NewGuid().ToString()))
    $yaml = $yaml.Replace($config.mediaID, ($config.mediaID = [guid]::NewGuid().ToString()))
    $password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    $yaml = $yaml.Replace($config.password,$password).Replace('media.lead.example.com',"lead-media.$Domain").Replace('lead.example.com',"lead.$Domain")
    $config.password = $password
    $config.serverName = "lead-tunnel.$Domain"
    $config.server = "$($config.serverName):8443"
}
$config.blockSelfControl = $BlockSelfControl.IsPresent
$config.origin = "https://lead.$Domain"
$config.mediaOrigin = "https://lead-media.$Domain"
New-Item -ItemType Directory -Path $directory | Out-Null
if ($Provider -eq 'gost') {
    $yaml | Set-Content (Join-Path $directory 'gost-lead.yaml') -Encoding utf8NoBOM
}
$config | ConvertTo-Json | Set-Content (Join-Path $directory 'lead.json') -Encoding utf8NoBOM
Write-Output "Created private files in $directory"
