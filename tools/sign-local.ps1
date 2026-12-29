# Signs a local build. Signing credentials stay in the Windows account (DPAPI).
$ErrorActionPreference = "Stop"
$base = Join-Path $env:LOCALAPPDATA 'ZavisBuild\signing'
$null = New-Item -ItemType Directory -Path $base -Force
$store = Join-Path $base 'zavis-relay.p12'
$secret = Join-Path $base 'watchrelay-key.dpapi'
$inputApk = Join-Path $PSScriptRoot '..\app\build\outputs\apk\release\app-release-unsigned.apk'
$outputDir = Join-Path $PSScriptRoot '..\..\dist'
$null = New-Item -ItemType Directory -Force -Path $outputDir
$metadata = Get-Content -LiteralPath (Join-Path (Split-Path $inputApk) 'output-metadata.json') -Raw | ConvertFrom-Json
$version = $metadata.elements[0].versionName
if ($metadata.applicationId -ne 'kr.zavis.watchrelay' -or $metadata.variantName -ne 'release' -or
    $metadata.elements[0].outputFile -ne 'app-release-unsigned.apk' -or $version -notmatch '^\d+\.\d+\.\d+$') {
    throw 'Unexpected release metadata'
}
$outputApk = Join-Path $outputDir "ZAVIS-Relay-$version.apk"
$tool = Join-Path $env:ANDROID_HOME 'build-tools\37.0.0\apksigner.bat'
if (!(Test-Path $inputApk) -or !(Test-Path $tool)) { throw 'Build the unsigned APK and install Android Build Tools 37.0.0 first.' }
if ((Test-Path $store) -ne (Test-Path $secret)) { throw 'Keep the original key. Restore the matching credentials before signing.' }
if (!(Test-Path $secret)) {
    $buffer = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    $random.GetBytes($buffer)
    $random.Dispose()
    $password = ConvertTo-SecureString ([Convert]::ToBase64String($buffer)) -AsPlainText -Force
    ConvertFrom-SecureString $password | Set-Content -LiteralPath $secret -Encoding ascii
}
$credential = [PSCredential]::new('signer', (Get-Content -LiteralPath $secret | ConvertTo-SecureString))
try {
    $env:ZAVIS_LOCAL_SIGN_PW = $credential.GetNetworkCredential().Password
    if (!(Test-Path $store)) {
        & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore $store -alias zavis -storetype PKCS12 -storepass:env ZAVIS_LOCAL_SIGN_PW -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=ZAVIS Personal Relay'
        if ($LASTEXITCODE) { throw 'Key creation failed' }
    }
    & $tool sign --ks $store --ks-key-alias zavis --ks-pass env:ZAVIS_LOCAL_SIGN_PW --v4-signing-enabled false --out $outputApk $inputApk
    if ($LASTEXITCODE) { throw 'Signing failed' }
    & $tool verify --verbose --print-certs $outputApk
    if ($LASTEXITCODE) { throw 'Signature verification failed' }
    Get-FileHash -LiteralPath $outputApk
} finally {
    Remove-Item -LiteralPath Env:\ZAVIS_LOCAL_SIGN_PW -ErrorAction SilentlyContinue
}
