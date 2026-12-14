# Builds, tests, R8-optimizes, signs, and verifies Mit3'mr Player Android App Bundle (.aab) and Universal APK (.apk).
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$env:JAVA_HOME = "C:\Users\mohamed.keshka\.jdk\jdk-17.0.20.1+1"
$SDK = "$env:LOCALAPPDATA\Android\Sdk"
$ZIPALIGN = "$SDK\build-tools\36.0.0\zipalign.exe"
$APKSIGNER = "$SDK\build-tools\36.0.0\apksigner.bat"
if (-not (Test-Path $ZIPALIGN)) { $ZIPALIGN = "$SDK\build-tools\35.0.0\zipalign.exe" }
if (-not (Test-Path $APKSIGNER)) { $APKSIGNER = "$SDK\build-tools\35.0.0\apksigner.bat" }

Write-Host "[1/4] Running Gradle Release Build (R8 Full Mode AAB + APK) & Unit Verification Tests..."
& "$PSScriptRoot\gradlew.bat" assembleRelease bundleRelease testReleaseUnitTest --offline --no-daemon
if ($LASTEXITCODE -ne 0) {
    throw "Gradle release build or testReleaseUnitTest failed with exit code $LASTEXITCODE"
}

$BUILT_APK = Get-ChildItem -Path "$PSScriptRoot\build\outputs\apk\release" -Filter "*.apk" | Select-Object -First 1
$BUILT_AAB = Get-ChildItem -Path "$PSScriptRoot\build\outputs\bundle\release" -Filter "*.aab" | Select-Object -First 1
if (-not $BUILT_APK) { throw "Release APK was not found in build/outputs/apk/release" }
if (-not $BUILT_AAB) { throw "Release AAB was not found in build/outputs/bundle/release" }

New-Item -ItemType Directory -Force -Path "$PSScriptRoot\dist" | Out-Null
$OUT_APK = "$PSScriptRoot\dist\Mit3mr-Player-Android-1.0.3.apk"
$OUT_AAB = "$PSScriptRoot\dist\Mit3mr-Player-Android-1.0.3.aab"
Copy-Item -Path $BUILT_APK.FullName -Destination $OUT_APK -Force
Copy-Item -Path $BUILT_AAB.FullName -Destination $OUT_AAB -Force

Write-Host "[2/4] Verifying 16KB Page Zip Alignment (-P 16)..."
& $ZIPALIGN -c -P 16 -v 4 $OUT_APK | Select-Object -Last 20

Write-Host "[3/4] Verifying APK Cryptographic Signature (v2 + v3)..."
& $APKSIGNER verify --verbose $OUT_APK

Write-Host "[4/4] Measuring AFTER R8 DEX, Shrinking, Obfuscation & Mapping Metrics..."
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z = [System.IO.Compression.ZipFile]::OpenRead($OUT_APK)
$dexE = $z.GetEntry("classes.dex")
$ms = New-Object System.IO.MemoryStream
$dexE.Open().CopyTo($ms)
$b = $ms.ToArray()
$methodIds = [BitConverter]::ToUInt32($b, 88)
$classDefs = [BitConverter]::ToUInt32($b, 96)
$fieldIds  = [BitConverter]::ToUInt32($b, 80)
Write-Host ("DEX AFTER R8: size={0:N0} bytes ({1:N2} MB), compressed={2:N0}, methods={3:N0}, classes={4:N0}, fields={5:N0}" -f $dexE.Length, ($dexE.Length / 1MB), $dexE.CompressedLength, $methodIds, $classDefs, $fieldIds)
$z.Dispose()

$mapFile = "$PSScriptRoot\build\outputs\mapping\release\mapping.txt"
if (Test-Path $mapFile) {
    $lines = Get-Content $mapFile
    $clsTotal = 0; $clsObf = 0
    foreach ($ln in $lines) {
        if ($ln -match '^([^\s#].+) -> ([^\s]+):$') {
            $clsTotal++
            if ($Matches[1] -ne $Matches[2]) { $clsObf++ }
        }
    }
    $obfPct = if ($clsTotal -gt 0) { [Math]::Round(($clsObf * 100.0) / $clsTotal, 1) } else { 0 }
    Write-Host ("R8 MAPPING: total kept classes={0}, obfuscated classes={1} ({2}%)" -f $clsTotal, $clsObf, $obfPct)
}

$apkMB = [Math]::Round((Get-Item $OUT_APK).Length / 1MB, 2)
$aabMB = [Math]::Round((Get-Item $OUT_AAB).Length / 1MB, 2)
$apkHash = (Get-FileHash -Algorithm SHA256 $OUT_APK).Hash.ToLower()
$aabHash = (Get-FileHash -Algorithm SHA256 $OUT_AAB).Hash.ToLower()
Write-Host "SUCCESS APK: $OUT_APK ($apkMB MB) | SHA-256: $apkHash"
Write-Host "SUCCESS AAB: $OUT_AAB ($aabMB MB) | SHA-256: $aabHash"
