# Safe Compose instrumented-test runner for the app.
#
# What this script does:
#   1. Build app/androidTest APKs without installing them.
#   2. Update-install them with `adb install -r -t`, which preserves app data.
#   3. Temporarily allow the MIUI background-activity op if needed.
#   4. Run tests directly with `am instrument`.
#   5. Restore the MIUI op.
#
# It NEVER calls adb uninstall, pm clear, or Gradle connectedDebugAndroidTest.
# Those flows can uninstall the target package and erase its private data
# (databases, preferences, etc.).
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File scripts\run-ui-tests.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\run-ui-tests.ps1 -TestClass *SearchOverlayTest*
param(
    [switch]$SkipBuild,
    [string]$TestClass
)

$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$pkg = 'io.github.universalprogressions.nexus'
$testPkg = "$pkg.test"
$appApk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
$testApk = Join-Path $root 'app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk'

if (-not (Test-Path -LiteralPath $adb)) {
    throw "adb not found: $adb"
}

if (-not $SkipBuild) {
    Push-Location $root
    try {
        & (Join-Path $root 'gradlew.bat') ':app:assembleDebug' ':app:assembleDebugAndroidTest' '--console=plain'
        if ($LASTEXITCODE -ne 0) { throw "Gradle build failed (exit $LASTEXITCODE)" }
    } finally {
        Pop-Location
    }
}

foreach ($apk in @($appApk, $testApk)) {
    if (-not (Test-Path -LiteralPath $apk)) { throw "APK not found: $apk" }
}

$devices = & $adb devices | Select-String -Pattern "`tdevice$"
if (-not $devices) { throw 'No adb device is connected.' }

function Install-ApkPreservingData([string]$apk) {
    # -r keeps app data; -t also allows test-only APKs. Do not use
    # adb install -r without -t for the test package on this MIUI device.
    $result = (& $adb install -r -t $apk 2>&1 | Out-String).Trim()
    if ($result -notmatch 'Success') { throw "Install failed: $result" }
    Write-Host "Update-installed (data preserved): $(Split-Path $apk -Leaf)"
}

Install-ApkPreservingData $appApk
Install-ApkPreservingData $testApk

# MIUI blocks instrumentation from starting its test Activity. Change only
# this one op, and restore it when the run finishes.
$opOutput = (& $adb shell appops get --user 0 $pkg 10021 2>&1 | Out-String)
$op = [regex]::Match($opOutput, 'MIUIOP\(10021\):\s*(\w+)')
$changedOp = $false
$originalOp = $null
if ($op.Success -and $op.Groups[1].Value -ne 'allow') {
    $originalOp = $op.Groups[1].Value
    & $adb shell appops set --user 0 $pkg 10021 allow | Out-Null
    $changedOp = $true
    Write-Host "Temporarily allowed MIUIOP(10021) (was: $originalOp)"
}

try {
    $instrumentArgs = @('shell', 'am', 'instrument', '-w', '-r')
    if ($TestClass) { $instrumentArgs += @('-e', 'class', $TestClass) }
    $instrumentArgs += "$testPkg/androidx.test.runner.AndroidJUnitRunner"

    $output = (& $adb @instrumentArgs 2>&1 | Out-String)
    Write-Host $output
    if ($output -notmatch '(?m)^OK \(\d+ tests?\)') {
        throw 'Compose instrumented tests failed; see the am instrument output above.'
    }
    Write-Host 'Compose instrumented tests passed.'
} finally {
    if ($changedOp) {
        & $adb shell appops set --user 0 $pkg 10021 $originalOp | Out-Null
        Write-Host "Restored MIUIOP(10021) to $originalOp"
    }
}
