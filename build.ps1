param(
    [ValidateSet("debug", "release", "tv", "phone", "elder", "compat", "all")]
    [string]$Target = "debug"
)

$ErrorActionPreference = "Stop"

$BuildRoot = "C:\dev\android-build"
$env:JAVA_HOME = "$BuildRoot\jdk"
$env:ANDROID_HOME = "$BuildRoot\sdk"
$env:ANDROID_SDK_ROOT = "$BuildRoot\sdk"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"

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

# ---- 签名配置注入（release / all 必须成功，绝不静默回落 debug 签名）----
$NeedsSigning = $Target -in @("release", "tv", "phone", "elder", "all")
if ($NeedsSigning) {
    $ksProps = "$BuildRoot\keystore\keystore.properties"
    if (-not (Test-Path $ksProps)) { throw "缺少签名配置：$ksProps" }
    $kv = @{}
    Get-Content -LiteralPath $ksProps | Where-Object { $_ -match "^\s*[^#].*=" } | ForEach-Object {
        $k, $v = $_ -split "=", 2
        $kv[$k.Trim()] = $v.Trim()
    }
    foreach ($k in @("KEYSTORE_PATH", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD")) {
        if (-not $kv[$k]) { throw "签名配置缺少 $k（$ksProps）" }
    }
    if (-not (Test-Path $kv["KEYSTORE_PATH"])) { throw "keystore 不存在：$($kv["KEYSTORE_PATH"])" }
    $env:KEYSTORE_PATH = $kv["KEYSTORE_PATH"]
    $env:KEYSTORE_PASSWORD = $kv["KEYSTORE_PASSWORD"]
    $env:KEY_ALIAS = $kv["KEY_ALIAS"]
    $env:KEY_PASSWORD = $kv["KEY_PASSWORD"]
}

$javaVer = (& cmd /c "`"$env:JAVA_HOME\bin\java.exe`" -version 2>&1" | Select-Object -First 1)
"JDK:    $javaVer"
"SDK:    $env:ANDROID_HOME"
"工程:   $RepoRoot"
if ($NeedsSigning) { "签名:   $env:KEY_ALIAS @ $env:KEYSTORE_PATH" }
""

$tasks = @()
switch ($Target) {
    "debug"   { $tasks = @(":app:testTvLiteDebugUnitTest", ":app:assembleTvLiteDebug", ":app:assemblePhoneLiteDebug") }
    # release 同时出电视版、手机版、老人专用三个 APK
    "release" { $tasks = @(":app:testTvLiteDebugUnitTest", ":app:assembleTvLiteRelease", ":app:assemblePhoneLiteRelease", ":app:assembleElderLiteRelease") }
    "tv"      { $tasks = @(":app:testTvLiteDebugUnitTest", ":app:assembleTvLiteRelease") }
    "phone"   { $tasks = @(":app:testTvLiteDebugUnitTest", ":app:assemblePhoneLiteRelease") }
    "elder"   { $tasks = @(":app:testTvLiteDebugUnitTest", ":app:assembleElderLiteRelease") }
    "compat"  { $tasks = @(":app:assembleTvCompatDebug", "-PwithCompat=true", "-PcompatAbi=arm64-v8a") }
    "all"     { $tasks = @(":app:testTvLiteDebugUnitTest", ":app:assembleTvLiteDebug", ":app:assemblePhoneLiteDebug", ":app:assembleTvLiteRelease", ":app:assemblePhoneLiteRelease", ":app:assembleElderLiteRelease", ":app:assembleTvCompatDebug", "-PwithCompat=true", "-PcompatAbi=arm64-v8a") }
}

$sw = [Diagnostics.Stopwatch]::StartNew()
& ".\gradlew.bat" @tasks
$code = $LASTEXITCODE
$sw.Stop()

""
if ($code -ne 0) {
    "构建失败，退出码 $code"
    exit $code
}

"构建成功，用时 " + [math]::Round($sw.Elapsed.TotalSeconds, 0) + "s"
$apks = Get-ChildItem "$RepoRoot\app\build\outputs\apk" -Recurse -Filter *.apk -ErrorAction SilentlyContinue
$apks | Select-Object @{n = "APK"; e = { $_.Name } }, @{n = "MB"; e = { [math]::Round($_.Length / 1MB, 2) } }, LastWriteTime |
    Format-Table -AutoSize

# ---- 验签：release 包必须带正式证书，出现 debug 证书即失败 ----
if ($NeedsSigning) {
    $apksigner = "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat"
    $relApks = $apks | Where-Object { $_.FullName -match "\\release\\" -and $_.Name -notmatch "unsigned" }
    if (-not $relApks) { throw "没有找到 release APK" }
    foreach ($a in $relApks) {
        $out = & $apksigner verify --print-certs $a.FullName 2>&1 | Out-String
        if ($out -match "Android Debug") { throw "$($a.Name) 用的是 debug 签名，构建配置有问题" }
        $dn = ($out -split "`n" | Select-String "Signer #1 certificate DN" | Select-Object -First 1).Line.Trim()
        $sha = ($out -split "`n" | Select-String "certificate SHA-256 digest" | Select-Object -First 1).Line.Trim()
        "验签通过: $($a.Name)"
        "    $dn"
        "    $sha"
    }
}
