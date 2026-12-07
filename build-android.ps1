param(
    [string] $Sdk = $env:ANDROID_HOME,
    [string] $Jdk = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'
if (!$Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (!$Jdk) { $Jdk = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr' }
$java = Join-Path $Jdk 'bin\java.exe'
$javac = Join-Path $Jdk 'bin\javac.exe'
$jar = Join-Path $Jdk 'bin\jar.exe'
$keytool = Join-Path $Jdk 'bin\keytool.exe'
$tools = Join-Path $Sdk 'build-tools\36.0.0'
$androidJar = Join-Path $Sdk 'platforms\android-37.0\android.jar'

function Invoke-BuildTool([string] $Executable, [string[]] $Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Build tool exited with code $LASTEXITCODE`: $Executable" }
}

foreach ($required in @($java, $javac, $jar, $keytool, (Join-Path $tools 'aapt2.exe'), $androidJar)) {
    if (!(Test-Path -LiteralPath $required -PathType Leaf)) { throw "Missing Android SDK or JDK component: $required" }
}

$root = $PSScriptRoot
$src = Join-Path $root 'app\src\main'
$build = Join-Path $root 'build'
$work = Join-Path $build ('apk-' + [guid]::NewGuid().ToString('N'))
$classes = Join-Path $work 'classes'
$generated = Join-Path $work 'generated'
$dex = Join-Path $work 'dex'
New-Item -ItemType Directory -Force -Path $classes, $generated, $dex | Out-Null

$manifest = Join-Path $work 'AndroidManifest.xml'
[xml] $document = Get-Content -Raw -LiteralPath (Join-Path $src 'AndroidManifest.xml')
$document.DocumentElement.SetAttribute('package', 'com.listenmeplay.piano')
$document.Save($manifest)

$resources = Join-Path $work 'resources.zip'
$unsigned = Join-Path $work 'unsigned.apk'
$aapt = Join-Path $tools 'aapt2.exe'
Invoke-BuildTool $aapt @('compile', '--dir', (Join-Path $src 'res'), '-o', $resources)
Invoke-BuildTool $aapt @('link', '--manifest', $manifest, '-I', $androidJar, '--java', $generated,
    '--min-sdk-version', '31', '--target-sdk-version', '36', '--version-code', '7', '--version-name', '1.2.0',
    '-o', $unsigned, $resources)

$sources = @(Get-ChildItem -LiteralPath (Join-Path $src 'java'), $generated -Filter '*.java' -File -Recurse |
    ForEach-Object FullName)
Invoke-BuildTool $javac (@('--release', '17', '-encoding', 'UTF-8', '-classpath', $androidJar, '-d', $classes) + $sources)
$bytecode = Join-Path $work 'classes.jar'
Invoke-BuildTool $jar @('cf', $bytecode, '-C', $classes, '.')
Invoke-BuildTool $java @('-cp', (Join-Path $tools 'lib\d8.jar'), 'com.android.tools.r8.D8',
    '--min-api', '31', '--lib', $androidJar, '--output', $dex, $bytecode)

Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::Open($unsigned, [IO.Compression.ZipArchiveMode]::Update)
try {
    foreach ($file in Get-ChildItem -LiteralPath $dex -Filter 'classes*.dex') {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, $file.Name) | Out-Null
    }
} finally { $archive.Dispose() }

$aligned = Join-Path $work 'aligned.apk'
Invoke-BuildTool (Join-Path $tools 'zipalign.exe') @('-f', '4', $unsigned, $aligned)
$keystore = Join-Path $build 'local-debug.p12'
if (!(Test-Path -LiteralPath $keystore -PathType Leaf)) {
    Invoke-BuildTool $keytool @('-genkeypair', '-keystore', $keystore, '-alias', 'listenmeplay-debug',
        '-storetype', 'PKCS12', '-storepass', 'android', '-keyalg', 'RSA', '-keysize', '2048',
        '-validity', '3650', '-dname', 'CN=Listen Me Play Debug')
}
$signed = Join-Path $work 'ListenMePlay.apk'
$apksigner = Join-Path $tools 'lib\apksigner.jar'
Invoke-BuildTool $java @('-jar', $apksigner, 'sign', '--ks', $keystore, '--ks-pass', 'pass:android',
    '--ks-key-alias', 'listenmeplay-debug', '--v4-signing-enabled', 'false', '--out', $signed, $aligned)
Invoke-BuildTool $java @('-jar', $apksigner, 'verify', '--verbose', $signed)
Copy-Item -LiteralPath $signed -Destination (Join-Path $build 'ListenMePlay.apk') -Force
Write-Output (Join-Path $build 'ListenMePlay.apk')
