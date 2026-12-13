<#
.SYNOPSIS
  Publica os pacotes de dist\ como release no GitHub (requer gh autenticado).
  Rode .\scripts\build.ps1 antes. O auto updater do app lê esta release
  (APK no Android, -windows-setup.exe no Windows, conferidos pelo SHA256SUMS.txt).
#>
param(
    [string]$Version,
    [string]$Notes = ''
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
if (-not $Version) {
    $Version = (Select-String -Path gradle.properties -Pattern '^zipt\.version=(.+)$').Matches[0].Groups[1].Value.Trim()
}
$files = Get-ChildItem dist -File | ForEach-Object { $_.FullName }
if (-not $files) { throw 'dist\ está vazio: rode .\scripts\build.ps1 primeiro.' }
$tag = "v$Version"
if (-not $Notes) { $Notes = "Zipt $Version para Android e Windows." }
gh release create $tag @files --title "Zipt $Version" --notes $Notes --latest
if ($LASTEXITCODE -ne 0) { throw 'Falha ao criar a release.' }
