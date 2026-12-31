param(
    [ValidateSet("kotlin", "nsh", "all")][string]$App = "all",
    [ValidateSet("Debug", "Release")][string]$BuildType = "Release",
    [ValidateSet("arm64-v8a", "x86_64")][string]$Abi = "arm64-v8a",
    [string]$Gradle = "gradle",
    [string]$KeyStore,
    [string]$KeyAlias = "dsh-mobile",
    [string]$BuildTools = "37.0.0"
)

$ErrorActionPreference = "Stop"
$projectPath = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$variants = if ($App -eq "all") { @("kotlin", "nsh") } else { @($App) }
if ($BuildType -eq "Release" -and (!$KeyStore -or !$env:DSH_MOBILE_SIGN_PASS)) {
    throw "Release builds require -KeyStore and DSH_MOBILE_SIGN_PASS."
}
if ($KeyStore) { $KeyStore = (Resolve-Path -LiteralPath $KeyStore).Path }
& "$PSScriptRoot/prepare-runtime.ps1" -Abi $Abi
Push-Location $projectPath
try {
    $tasks = @($variants | ForEach-Object { ":app-${_}:assemble$BuildType" })
    $gradleArgs = @($tasks)
    if ($Abi -eq "x86_64") { $gradleArgs = @("-PemulatorRuntime=true") + $gradleArgs }
    Push-Location android
    try {
        & $Gradle @gradleArgs
        if ($LASTEXITCODE) { throw "Gradle build failed ($LASTEXITCODE)." }
    } finally {
        Pop-Location
    }
    $version = (Select-String -LiteralPath "android/gradle.properties" -Pattern "^mobileVersionName=(.+)$").Matches[0].Groups[1].Value
    $output = "build/outputs/apk"
    if ($Abi -eq "x86_64") { $output = "build/emulator/outputs/apk" }
    $type = $BuildType.ToLowerInvariant()
    $architecture = if ($Abi -eq "arm64-v8a") { "arm64" } else { $Abi }
    New-Item -ItemType Directory -Force dist | Out-Null
    foreach ($variant in $variants) {
        $baseName = "dsh-mobile-$version-$variant-$architecture"
        $unsigned = "android/app-$variant/$output/$type/app-$variant-$type"
        if ($BuildType -eq "Debug") {
            Copy-Item -LiteralPath "$unsigned.apk" -Destination "dist/$baseName-debug.apk" -Force
            continue
        }
        $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
        $toolsPath = Join-Path $sdk "build-tools/$BuildTools"
        $apk = "dist/$baseName.apk"
        & "$toolsPath/apksigner.bat" sign --ks $KeyStore --ks-key-alias $KeyAlias --ks-pass env:DSH_MOBILE_SIGN_PASS --v4-signing-enabled false --out $apk "$unsigned-unsigned.apk"
        if ($LASTEXITCODE) { throw "Signing failed for $variant." }
        & "$toolsPath/apksigner.bat" verify $apk
        if ($LASTEXITCODE) { throw "Signature verification failed for $variant." }
        & "$toolsPath/zipalign.exe" -c -P 16 4 $apk
        if ($LASTEXITCODE) { throw "ZIP alignment verification failed for $variant." }
        $digest = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
        "$digest  $baseName.apk" | Set-Content -LiteralPath "dist/$baseName.sha256" -Encoding ascii
        Write-Output $apk
    }
} finally {
    Pop-Location
}
