param(
    [Parameter(Mandatory=$true)][string]$JavaHome,
    [Parameter(Mandatory=$true)][string]$BuildTools,
    [Parameter(Mandatory=$true)][string]$AndroidJar,
    [string]$ProjectRoot = '',
    [string]$BuildDirectory = '',
    [string]$OutputApk = '',
    [string]$SigningKeystore = ''
)
$ErrorActionPreference = 'Stop'
if (-not $ProjectRoot) { $ProjectRoot = $PSScriptRoot }
if (-not $ProjectRoot) { throw 'Pass -ProjectRoot when invoking as an inline ScriptBlock' }
$ProjectRoot = (Resolve-Path -LiteralPath $ProjectRoot).Path
if (-not $BuildDirectory) { $BuildDirectory = Join-Path $ProjectRoot 'build' }
$manifestRaw = Get-Content -LiteralPath (Join-Path $ProjectRoot 'AndroidManifest.xml') -Raw -Encoding UTF8
$verMatch = [regex]::Match($manifestRaw, 'android:versionName="([^"]+)"')
$verName = if ($verMatch.Success) { $verMatch.Groups[1].Value } else { '0.1.802' }
$coreRaw = Get-Content -LiteralPath (Join-Path $ProjectRoot 'src/org/magnetscope/app/SearchCore.java') -Raw -Encoding UTF8
if ($coreRaw -notmatch [regex]::Escape("MagnetScope/$verName ")) {
    throw "Version mismatch: AndroidManifest.xml versionName=$verName does not match SearchCore.USER_AGENT"
}
if (-not $OutputApk) {
    $OutputApk = Join-Path $ProjectRoot ("..\MagnetScope-" + $verName + "-debug.apk")
} elseif ($OutputApk -match 'MagnetScope-([0-9]+\.[0-9]+\.[0-9]+)-' -and $Matches[1] -ne $verName) {
    throw "Version mismatch: OutputApk expects $($Matches[1]) but AndroidManifest.xml has $verName"
}
$JavaHome = (Resolve-Path -LiteralPath $JavaHome).Path
$BuildTools = (Resolve-Path -LiteralPath $BuildTools).Path
$AndroidJar = (Resolve-Path -LiteralPath $AndroidJar).Path
$env:JAVA_HOME = $JavaHome
$build = [IO.Path]::GetFullPath($BuildDirectory)
$classesDir = Join-Path $build 'classes'
$dexDir = Join-Path $build 'dex'
$stagedAssets = Join-Path $build 'assets'
foreach ($dir in @($classesDir, $dexDir, $stagedAssets)) {
    if (Test-Path -LiteralPath $dir) { Remove-Item -LiteralPath $dir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
}
foreach ($staleFile in @('classes.jar', 'compiled-res.zip', 'unsigned.apk', 'aligned.apk')) {
    $stalePath = Join-Path $build $staleFile
    if (Test-Path -LiteralPath $stalePath) { Remove-Item -LiteralPath $stalePath -Force }
}
$jar = Join-Path $ProjectRoot 'lib/jsoup-1.18.3.jar'
if (!(Test-Path -LiteralPath $jar)) { throw 'Missing lib/jsoup-1.18.3.jar. See README.' }
function Check-Exit { if ($LASTEXITCODE -ne 0) { throw "Build command failed: $LASTEXITCODE" } }

# Stage clean assets recursively: exclude any *.bak* backups so dead files never bloat the APK.
$assetsRoot = (Resolve-Path -LiteralPath "$ProjectRoot/assets").Path
Get-ChildItem -LiteralPath $assetsRoot -Recurse -File | Where-Object { $_.Name -notlike '*.bak*' } | ForEach-Object {
    $rel = $_.FullName.Substring($assetsRoot.Length).TrimStart('\', '/')
    $dest = Join-Path $stagedAssets $rel
    New-Item -ItemType Directory -Force -Path ([IO.Path]::GetDirectoryName($dest)) | Out-Null
    Copy-Item -LiteralPath $_.FullName -Destination $dest -Force
}

$sources = Get-ChildItem -LiteralPath "$ProjectRoot/src" -Recurse -Filter '*.java' | ForEach-Object { $_.FullName.Replace('\','/') }
$argFile = Join-Path $build 'javac.args'
$lambdaStubs = Join-Path $BuildTools 'core-lambda-stubs.jar'
$bootCp = if (Test-Path -LiteralPath $lambdaStubs) { ($AndroidJar + ';' + $lambdaStubs).Replace('\','/') } else { '' }
$argLines = @('-encoding', 'UTF-8', '-source', '8', '-target', '8')
if ($bootCp) { $argLines += @('-bootclasspath', $bootCp) }
$argLines += @('-classpath', ($AndroidJar + ';' + $jar).Replace('\','/'), '-d', $classesDir.Replace('\','/')) + $sources
[IO.File]::WriteAllLines($argFile, $argLines, (New-Object System.Text.UTF8Encoding($false)))
& "$JavaHome/bin/javac.exe" ("@" + $argFile)
Check-Exit
& "$JavaHome/bin/jar.exe" cf "$build/classes.jar" -C $classesDir .
Check-Exit
& "$BuildTools/d8.bat" --release --lib $AndroidJar --min-api 24 --output $dexDir "$build/classes.jar" $jar
Check-Exit
& "$BuildTools/aapt2.exe" compile --dir "$ProjectRoot/res" -o "$build/compiled-res.zip"
Check-Exit
$linkArgs = @('link', '-o', "$build/unsigned.apk", '--manifest', "$ProjectRoot/AndroidManifest.xml", '-I', $AndroidJar, '-A', $stagedAssets, '--min-sdk-version', '24', '--target-sdk-version', '35')
if ($OutputApk -like '*-debug.apk') { $linkArgs += '--debug-mode' }
$linkArgs += "$build/compiled-res.zip"
& "$BuildTools/aapt2.exe" @linkArgs
Check-Exit
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open("$build/unsigned.apk", [IO.Compression.ZipArchiveMode]::Update)
try {
    Get-ChildItem -LiteralPath $dexDir -Filter '*.dex' | ForEach-Object {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $_.FullName, $_.Name, [IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally { $zip.Dispose() }
& "$BuildTools/zipalign.exe" -f -p 4 "$build/unsigned.apk" "$build/aligned.apk"
Check-Exit
$key = if ($SigningKeystore) { (Resolve-Path -LiteralPath $SigningKeystore).Path } else { "$build/debug.keystore" }
if (!(Test-Path -LiteralPath $key)) {
    & "$JavaHome/bin/keytool.exe" -genkeypair -keystore $key -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=MagnetScope Development,O=Local,C=CN'
    Check-Exit
}
$apk = [IO.Path]::GetFullPath($OutputApk)
New-Item -ItemType Directory -Force -Path ([IO.Path]::GetDirectoryName($apk)) | Out-Null
& "$BuildTools/apksigner.bat" sign --ks $key --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out $apk "$build/aligned.apk"
Check-Exit
& "$BuildTools/apksigner.bat" verify --verbose --print-certs $apk
Check-Exit
$sha256 = [System.Security.Cryptography.SHA256]::Create()
$apkStream = [IO.File]::OpenRead($apk)
try {
    $hashHex = ([BitConverter]::ToString($sha256.ComputeHash($apkStream))).Replace('-', '')
} finally {
    $apkStream.Dispose()
    $sha256.Dispose()
}
Write-Output ("APK_READY path=$apk bytes=" + (Get-Item -LiteralPath $apk).Length + " sha256=$hashHex")
