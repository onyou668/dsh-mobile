param(
    [ValidateSet("kotlin", "nsh", "all")][string]$App = "all",
    [Parameter(Mandatory)][string]$Serial,
    [ValidateSet("arm64-v8a", "x86_64")][string]$Abi = "x86_64",
    [string]$BuildTools = "37.0.0"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$variants = if ($App -eq "all") { @("kotlin", "nsh") } else { @($App) }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
$aapt = Join-Path $sdk "build-tools/$BuildTools/aapt.exe"
$output = if ($Abi -eq "x86_64") { "build/emulator/outputs/apk" } else { "build/outputs/apk" }
$version = (Select-String -LiteralPath "$root/android/gradle.properties" -Pattern "^mobileVersionName=(.+)$").Matches[0].Groups[1].Value
$deviceAbis = (adb -s $Serial shell getprop ro.product.cpu.abilist).Trim().Split(",")
if ($LASTEXITCODE -or $Abi -notin $deviceAbis) { throw "Device does not support $Abi." }

foreach ($variant in $variants) {
    $id = if ($variant -eq "kotlin") { "dev.nativeapps.dshmobile" } else { "dev.nativeapps.dshmobile.nsh" }
    $apk = "$root/android/app-$variant/$output/debug/app-$variant-debug.apk"
    $metadata = & $aapt dump badging $apk
    if ($LASTEXITCODE -or !($metadata -match "^package: name='$([regex]::Escape($id))' .*versionName='$([regex]::Escape($version))'") -or
        !($metadata -match "^native-code:.*'$Abi'")) { throw "Unexpected APK metadata for $variant." }
    adb -s $Serial install -r $apk
    if ($LASTEXITCODE) { throw "Installation failed for $variant." }
}

foreach ($variant in $variants) {
    $id = if ($variant -eq "kotlin") { "dev.nativeapps.dshmobile" } else { "dev.nativeapps.dshmobile.nsh" }
    adb -s $Serial shell pm path $id
    if ($LASTEXITCODE) { throw "$id is missing after installation." }
}

if ("kotlin" -in $variants) {
    adb -s $Serial install -r "$root/android/app-kotlin/$output/androidTest/debug/app-kotlin-debug-androidTest.apk"
    if ($LASTEXITCODE) { throw "Could not install the Kotlin instrumentation APK." }
    $runner = "dev.nativeapps.dshmobile.test/dev.nativeapps.dshmobile.EngineSmoke"
    foreach ($mode in @("browserOnly", "notificationOnly", "engine")) {
        $argument = if ($mode -eq "engine") { @() } else { @("-e", $mode, "true") }
        $result = adb -s $Serial shell am instrument -w -r @argument $runner
        $result
        if ($LASTEXITCODE -or !($result -match "^INSTRUMENTATION_CODE: -1$")) { throw "Kotlin test failed: $mode." }
    }
}

Write-Output "Both package identity and install checks passed for: $App. Follow the UI checklist in README.md."
