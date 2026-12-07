param([switch] $Usb)

$ErrorActionPreference = 'Stop'
$jdk = $env:JAVA_HOME
if (!$jdk) { $jdk = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr' }
$java = Join-Path $jdk 'bin\java.exe'
if (!(Test-Path -LiteralPath $java -PathType Leaf)) { throw 'Set JAVA_HOME to JDK 17 or newer.' }

$port = $env:LISTENMEPLAY_PORT
if (!$port) { $port = '8787' }
if ($Usb) {
    $sdk = $env:ANDROID_HOME
    if (!$sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $adb = Join-Path $sdk 'platform-tools\adb.exe'
    if (!(Test-Path -LiteralPath $adb -PathType Leaf)) { throw 'ADB was not found. Set ANDROID_HOME.' }
    $portArg = "tcp:$port"
    & $adb reverse $portArg $portArg
    if ($LASTEXITCODE -ne 0) { throw 'ADB reverse failed. Connect and authorize the Android phone.' }
}

$previousKey = $env:OPENAI_API_KEY
$previousToken = $env:LISTENMEPLAY_TOKEN
try {
    if (!$previousKey) {
        $secure = Read-Host -Prompt 'OpenAI API key' -AsSecureString
        $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
        try { $env:OPENAI_API_KEY = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer) }
        finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer); $secure.Dispose() }
    }
    if (!$previousToken) {
        $tokenFile = Join-Path $PSScriptRoot '.relay-token'
        if (Test-Path -LiteralPath $tokenFile -PathType Leaf) {
            $env:LISTENMEPLAY_TOKEN = (Get-Content -Raw -LiteralPath $tokenFile).Trim()
        } else {
            $bytes = New-Object byte[] 32
            $random = [Security.Cryptography.RandomNumberGenerator]::Create()
            try { $random.GetBytes($bytes) } finally { $random.Dispose() }
            $env:LISTENMEPLAY_TOKEN = [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
            [IO.File]::WriteAllText($tokenFile, $env:LISTENMEPLAY_TOKEN)
        }
    }
    Write-Host "Server URL on the phone: http://127.0.0.1:$port"
    Write-Host "Server connection code: $env:LISTENMEPLAY_TOKEN"
    & $java '-Dfile.encoding=UTF-8' (Join-Path $PSScriptRoot 'relay\CoachRelay.java')
    if ($LASTEXITCODE -ne 0) { throw 'The coaching relay exited with an error.' }
} finally {
    $env:OPENAI_API_KEY = $previousKey
    $env:LISTENMEPLAY_TOKEN = $previousToken
}
