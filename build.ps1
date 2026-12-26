# PowerShell 7.3+. Run from any directory. Only local files are built.
#requires -Version 7.3
param(
    [ValidateRange(1,2100000000)][int]$VersionCode,
    [string]$VersionName = $env:VERSION_NAME
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$originalPath = $env:Path
$originalJava = $env:JAVA_HOME
$originalSdk = $env:ANDROID_HOME
$originalNdk = $env:ANDROID_NDK_HOME
Push-Location $PSScriptRoot
try {
    if (-not $VersionName) { $VersionName = (Get-Content -Raw VERSION).Trim() }
    if (-not (Test-Path app/signing.properties)) { throw 'Create app/signing.properties for a signed release.' }
    if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA/Android/Sdk" }
    if (-not $env:ANDROID_NDK_HOME) { $env:ANDROID_NDK_HOME = "$env:ANDROID_HOME/ndk/28.2.13676358" }
    if (-not (Test-Path "$env:ANDROID_NDK_HOME/meta/platforms.json")) { throw 'Missing Android NDK' }
    $env:Path = "$env:JAVA_HOME/bin;$env:Path"
    $bin = go env GOBIN
    if (-not $bin) { $bin = Join-Path (go env GOPATH) bin }
    $env:Path = "$bin;$env:Path"
    npm.cmd ci --prefix web --no-audit --no-fund
    npm.cmd run build --prefix web
    Set-Location core
    go test ./...
    go vet ./...
    $mobile = 'v0.0.0-20261210021432-8278c22f72ca'
    go install "golang.org/x/mobile/cmd/gomobile@$mobile"
    go install "golang.org/x/mobile/cmd/gobind@$mobile"
    gomobile init
    gomobile bind '-target=android/arm64,android/arm,android/amd64' -androidapi 26 -ldflags '-s -w' -o lead.aar .
    Set-Location ../app
    $tasks = @(':app:assembleRelease',':app:lintRelease',"-PversionName=$VersionName")
    if ($PSBoundParameters.ContainsKey('VersionCode')) { $tasks += "-PversionCode=$VersionCode" }
    if ($env:GRADLE_HOME) { & "$env:GRADLE_HOME/bin/gradle.bat" @tasks }
    else { ./gradlew.bat @tasks }
    $apk = Get-Item "app/build/outputs/apk/release/LeadRemoteAssist-$VersionName.apk"
    & "$env:ANDROID_HOME/build-tools/35.0.0/apksigner.bat" verify $apk.FullName
    & "$env:ANDROID_HOME/build-tools/35.0.0/zipalign.exe" -c -P 16 4 $apk.FullName
    $hash = (Get-FileHash $apk.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  $($apk.Name)" | Set-Content -Encoding ascii "$($apk.FullName).sha256"
    Write-Output $apk.FullName
} finally {
    Pop-Location
    $env:Path = $originalPath
    $env:JAVA_HOME = $originalJava
    $env:ANDROID_HOME = $originalSdk
    $env:ANDROID_NDK_HOME = $originalNdk
}
