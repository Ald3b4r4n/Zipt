<#
.SYNOPSIS
  Compila a DLL do menu do Windows 11 (winshell\ZiptShell.cpp) e monta o pacote MSIX
  esparso assinado. A saída vai para desktop\build\appresources\windows, que o Gradle
  embute em app\resources do instalador.

  Requisitos: llvm-mingw (ZIPT_LLVM_MINGW ou D:\Tools\llvm-mingw-*), Windows SDK
  (makeappx/signtool) e keystore\zipt-shell.pfx + shellPfxPassword em keystore.properties.
#>
param(
    [Parameter(Mandatory)] [string]$Version
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

# ---- ferramentas
$llvm = $env:ZIPT_LLVM_MINGW
if (-not $llvm) {
    $llvm = (Get-ChildItem D:\Tools -Directory -Filter 'llvm-mingw-*-x86_64' -ErrorAction SilentlyContinue | Sort-Object Name | Select-Object -Last 1).FullName
}
if (-not $llvm) { throw 'llvm-mingw não encontrado em D:\Tools: baixe de github.com/mstorsjo/llvm-mingw ou defina ZIPT_LLVM_MINGW.' }
$cxx = Join-Path $llvm 'bin\x86_64-w64-mingw32-clang++.exe'
if (-not (Test-Path $cxx)) { throw "llvm-mingw não encontrado (defina ZIPT_LLVM_MINGW)." }
$sdk = Get-ChildItem 'C:\Program Files (x86)\Windows Kits\10\bin' -Directory -Filter '10.*' | Sort-Object Name | Select-Object -Last 1
$makeappx = Join-Path $sdk.FullName 'x64\makeappx.exe'
$signtool = Join-Path $sdk.FullName 'x64\signtool.exe'
if (-not (Test-Path $makeappx)) { throw 'Windows SDK (makeappx.exe) não encontrado.' }

$props = @{}
Get-Content keystore.properties | Where-Object { $_ -match '^\s*([^#=]+)=(.*)$' } | ForEach-Object { $props[$Matches[1].Trim()] = $Matches[2].Trim() }
$pfx = Join-Path $root $props['shellPfx']
if (-not (Test-Path $pfx)) { throw 'keystore\zipt-shell.pfx não encontrado.' }
$cer = Join-Path $root 'winshell\zipt-shell.cer'
$publisher = (New-Object System.Security.Cryptography.X509Certificates.X509Certificate2 $cer).Subject

# ---- saída
$out = Join-Path $root 'desktop\build\appresources\windows'
$stage = Join-Path $root 'desktop\build\winshell-stage'
foreach ($d in $out, $stage) { if (Test-Path $d) { Remove-Item $d -Recurse -Force }; New-Item -ItemType Directory $d | Out-Null }

# ---- DLL
& $cxx -std=c++17 -O2 -shared -static -municode -Wall -o (Join-Path $out 'ZiptShell.dll') `
    winshell\ZiptShell.cpp winshell\ZiptShell.def -lole32 -lshell32 -lshlwapi -luuid -luser32 '-Wl,--strip-all'
if ($LASTEXITCODE -ne 0) { throw 'Falha ao compilar ZiptShell.dll.' }

# ---- MSIX esparso (x.y.z -> x.y.z.0)
$v = ($Version -split '[^0-9]+' | Where-Object { $_ } | Select-Object -First 3)
while ($v.Count -lt 3) { $v += '0' }
$msixVersion = ($v -join '.') + '.0'
(Get-Content winshell\AppxManifest.xml -Raw).Replace('@VERSION@', $msixVersion).Replace('@PUBLISHER@', $publisher) |
    Set-Content (Join-Path $stage 'AppxManifest.xml') -Encoding utf8
Copy-Item winshell\Assets (Join-Path $stage 'Assets') -Recurse
$msix = Join-Path $out 'Zipt-ExplorerMenu.msix'
& $makeappx pack /o /nv /d $stage /p $msix | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Falha no makeappx.' }
& $signtool sign /q /fd SHA256 /f $pfx /p $props['shellPfxPassword'] $msix
if ($LASTEXITCODE -ne 0) { throw 'Falha ao assinar o MSIX.' }
Copy-Item $cer (Join-Path $out 'zipt-shell.cer')
Remove-Item $stage -Recurse -Force

Write-Host "==> Menu do Windows 11: ZiptShell.dll + Zipt-ExplorerMenu.msix ($msixVersion)" -ForegroundColor Cyan
