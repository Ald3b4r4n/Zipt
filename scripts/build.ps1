<#
.SYNOPSIS
  Compila o Zipt (Android via Gradle + Windows), roda os testes, copia os pacotes para dist\
  e apaga todos os resíduos de build. Ao final fica só a build atual em dist\.

.EXAMPLE
  .\scripts\build.ps1                 # versão do gradle.properties
  .\scripts\build.ps1 -Version 1.1.0
#>
param(
    [string]$Version
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not $Version) {
    $Version = (Select-String -Path gradle.properties -Pattern '^zipt\.version=(.+)$').Matches[0].Groups[1].Value.Trim()
}
if (-not (Test-Path keystore.properties) -and -not $env:ZIPT_KEYSTORE_PATH) {
    throw 'keystore.properties não encontrado: o APK de release precisa ser assinado.'
}
Write-Host "==> Zipt $Version" -ForegroundColor Cyan

# Somente a build atual fica em dist\.
if (Test-Path dist) { Remove-Item dist -Recurse -Force }
New-Item -ItemType Directory dist | Out-Null

# Começa limpo: o empacotamento do Compose reaproveitaria imagens antigas do app.
$residue = @('.gradle', '.kotlin', 'build', 'core\build', 'desktop\build', 'android\build', 'android\.cxx', 'core\.kotlin', 'desktop\.kotlin', 'android\.kotlin')
foreach ($r in $residue) { if (Test-Path $r) { Remove-Item $r -Recurse -Force } }

try {
    # Menu do Windows 11 (DLL + MSIX assinado), embutido nos pacotes do Windows.
    & (Join-Path $PSScriptRoot 'build-winshell.ps1') -Version $Version

    $gradleArgs = @("-Pzipt.version=$Version", '--console=plain', '--no-configuration-cache')
    & .\gradlew.bat @gradleArgs :core:test :android:assembleRelease :desktop:packageExe :desktop:packageMsi :desktop:createDistributable
    if ($LASTEXITCODE -ne 0) { throw 'Falha na build do Gradle.' }

    $apk = Get-ChildItem android\build\outputs\apk\release -Filter *.apk | Select-Object -First 1
    Copy-Item $apk.FullName "dist\Zipt-$Version-android.apk"
    Copy-Item "desktop\build\compose\binaries\main\exe\Zipt-$Version.exe" "dist\Zipt-$Version-windows-setup.exe"
    Copy-Item "desktop\build\compose\binaries\main\msi\Zipt-$Version.msi" "dist\Zipt-$Version-windows.msi"
    Compress-Archive -Path desktop\build\compose\binaries\main\app\Zipt -DestinationPath "dist\Zipt-$Version-windows-portable.zip" -CompressionLevel Optimal

    Get-ChildItem dist | ForEach-Object {
        $hash = (Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLower()
        "$hash  $($_.Name)"
    } | Set-Content dist\SHA256SUMS.txt -Encoding ascii
}
finally {
    # Limpeza: para os daemons e remove todo resíduo de build do projeto (mesmo se a build falhar).
    & .\gradlew.bat --stop | Out-Null
    foreach ($r in $residue) { if (Test-Path $r) { Remove-Item $r -Recurse -Force } }
    Get-ChildItem -Recurse -Include 'hs_err_pid*.log', 'replay_pid*.log' -File | Remove-Item -Force
}

Write-Host "`n==> Pacotes em dist\:" -ForegroundColor Green
Get-ChildItem dist | Format-Table Name, @{ n = 'MB'; e = { [math]::Round($_.Length / 1MB, 1) } } -AutoSize
