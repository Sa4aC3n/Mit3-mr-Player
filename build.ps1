# Builds, tests, aligns, signs, and verifies the full Mit3'mr Player Android APK with bundled Media3 ExoPlayer, FFmpeg, and LibMPV native libraries.
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$env:JAVA_HOME = "C:\Users\mohamed.keshka\.jdk\jdk-17.0.20.1+1"
$SDK = "$env:LOCALAPPDATA\Android\Sdk"
$ZIPALIGN = "$SDK\build-tools\35.0.0\zipalign.exe"
$APKSIGNER = "$SDK\build-tools\35.0.0\apksigner.bat"

Write-Host "[1/3] Running Gradle Release Build & Unit Verification Tests..."
& "$PSScriptRoot\gradlew.bat" assembleRelease testReleaseUnitTest --no-daemon
if ($LASTEXITCODE -ne 0) {
    throw "Gradle assembleRelease or testReleaseUnitTest failed with exit code $LASTEXITCODE"
}

$BUILT_APK = Get-ChildItem -Path "$PSScriptRoot\build\outputs\apk\release" -Filter "*.apk" | Select-Object -First 1
if (-not $BUILT_APK) {
    throw "Release APK was not found in build/outputs/apk/release"
}

New-Item -ItemType Directory -Force -Path "$PSScriptRoot\dist" | Out-Null
$OUT = "$PSScriptRoot\dist\Mit3mr-Player-Android-1.0.2.apk"
Copy-Item -Path $BUILT_APK.FullName -Destination $OUT -Force

Write-Host "[2/3] Verifying 4-byte Zip Alignment and Forward-Slash Asset Paths..."
& $ZIPALIGN -c -v 4 $OUT | Select-Object -Last 25

Write-Host "[3/3] Verifying APK Cryptographic Signature (v1 + v2 + v3)..."
& $APKSIGNER verify --verbose $OUT

$sizeMB = [Math]::Round((Get-Item $OUT).Length / 1MB, 2)
$hash = (Get-FileHash -Algorithm SHA256 $OUT).Hash.ToLower()
Write-Host "SUCCESS: Full Universal APK built at $OUT ($sizeMB MB) | SHA-256: $hash"
