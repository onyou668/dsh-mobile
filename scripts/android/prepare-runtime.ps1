param(
    [ValidateSet("arm64-v8a", "x86_64")][string]$Abi = "arm64-v8a",
    [string]$RuntimeApk,
    [string]$RuntimeApkSha256
)

$ErrorActionPreference = "Stop"
$projectPath = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$runtimePath = Join-Path $projectPath $(if ($Abi -eq "x86_64") { ".nsh/runtime/x86_64" } else { ".nsh/runtime-arm64" })
if ($RuntimeApk) {
    if ($Abi -ne "arm64-v8a" -or $RuntimeApkSha256 -notmatch "^[a-fA-F0-9]{64}$") {
        throw "RuntimeApk requires ARM64 and the APK SHA-256 from its release manifest."
    }
    & python (Join-Path $PSScriptRoot "stage_android_runtime.py") $RuntimeApk $runtimePath --sha256 $RuntimeApkSha256
    if ($LASTEXITCODE) { throw "Runtime preparation failed." }
}
$manifestPath = Join-Path $runtimePath "assets/runtime/manifest.json"
if (!(Test-Path -LiteralPath $manifestPath)) { throw "Runtime inputs are missing at $runtimePath." }
$manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
if ($manifest.abi -ne $Abi) { throw "Runtime ABI differs from requested ABI $Abi." }
$jniDirectory = if ($Abi -eq "x86_64") { "jniLibs" } else { "jni" }
if (!(Test-Path -LiteralPath (Join-Path $runtimePath "$jniDirectory/$Abi/libproot.so"))) {
    throw "Runtime launcher is missing for $Abi."
}
if ($Abi -eq "x86_64" -and !(Test-Path -LiteralPath (Join-Path $runtimePath "assets/runtime/$($manifest.rootfs)"))) {
    throw "The emulator build requires its matching runtime archive."
}
