

param(
    [ValidateSet("debug", "release", "compat", "all")]
    [string]$Target = "debug"
)

$ErrorActionPreference = "Stop"

$BuildRoot = "C:\dev\android-build"
$env:JAVA_HOME = "$BuildRoot\jdk"
$env:ANDROID_HOME = "$BuildRoot\sdk"
$env:ANDROID_SDK_ROOT = "$BuildRoot\sdk"

if (-not (Test-Path "$env:JAVA_HOME\bin\java.exe")) {
    throw "JDK 未找到：$env:JAVA_HOME"
}
if (-not (Test-Path "$env:ANDROID_HOME\platforms\android-35")) {
    throw "Android SDK 缺少 platforms;android-35：$env:ANDROID_HOME"
}

$RepoRoot = $PSScriptRoot
if (-not $RepoRoot) { $RepoRoot = (Get-Location).Path }
Set-Location $RepoRoot
Set-Content -LiteralPath "$RepoRoot\local.properties" -Value "sdk.dir=C\:\\dev\\android-build\\sdk" -Encoding ascii

$javaVer = (& cmd /c "`"$env:JAVA_HOME\bin\java.exe`" -version 2>&1" | Select-Object -First 1)
"JDK:    $javaVer"
"SDK:    $env:ANDROID_HOME"
"工程:   $RepoRoot"
""

$tasks = @()
switch ($Target) {
    "debug"   { $tasks = @(":app:testLiteDebugUnitTest", ":app:assembleLiteDebug") }
    "release" { $tasks = @(":app:testLiteDebugUnitTest", ":app:assembleLiteRelease") }
    "compat"  { $tasks = @(":app:assembleCompatDebug", "-PcompatAbi=arm64-v8a") }
    "all"     { $tasks = @(":app:testLiteDebugUnitTest", ":app:assembleLiteDebug", ":app:assembleLiteRelease", ":app:assembleCompatDebug", "-PcompatAbi=arm64-v8a") }
}

$sw = [Diagnostics.Stopwatch]::StartNew()
& ".\gradlew.bat" @tasks
$code = $LASTEXITCODE
$sw.Stop()

""
if ($code -eq 0) {
    "构建成功，用时 " + [math]::Round($sw.Elapsed.TotalSeconds, 0) + "s"
    Get-ChildItem "$RepoRoot\app\build\outputs\apk" -Recurse -Filter *.apk -ErrorAction SilentlyContinue |
        Select-Object @{n = "APK"; e = { $_.Name } }, @{n = "MB"; e = { [math]::Round($_.Length / 1MB, 2) } }, LastWriteTime |
        Format-Table -AutoSize
} else {
    "构建失败，退出码 $code"
    exit $code
}
