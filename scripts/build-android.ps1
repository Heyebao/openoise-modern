param(
    [switch]$Sign,
    [string]$SigningDirectory
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location -LiteralPath $root
try {
    if (!$env:JAVA_HOME) {
        $projectJdk = Get-ChildItem -LiteralPath .build-tools -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($projectJdk) { $env:JAVA_HOME = $projectJdk.FullName }
    }
    if (!$env:ANDROID_HOME -and (Test-Path -LiteralPath .build-tools/android-sdk)) {
        $env:ANDROID_HOME = (Resolve-Path -LiteralPath .build-tools/android-sdk).Path
    }
    if (!$env:GRADLE_USER_HOME -and (Test-Path -LiteralPath .build-tools/gradle)) {
        $env:GRADLE_USER_HOME = (Resolve-Path -LiteralPath .build-tools/gradle).Path
    }
    if (!$env:ANDROID_USER_HOME -and (Test-Path -LiteralPath .build-tools/android-user)) {
        $env:ANDROID_USER_HOME = (Resolve-Path -LiteralPath .build-tools/android-user).Path
    }
    if (!$env:JAVA_HOME -or !$env:ANDROID_HOME) { throw 'Set JAVA_HOME and ANDROID_HOME before building.' }

    & npm.cmd run build -- --progress=false
    if ($LASTEXITCODE -ne 0) { throw 'Web build failed.' }
    & npx.cmd --no-install cap sync android
    if ($LASTEXITCODE -ne 0) { throw 'Capacitor sync failed.' }
    & android/gradlew.bat -p android :app:testDebugUnitTest :app:assembleRelease --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Android build or tests failed.' }
    if (!$Sign) { return }

    if (!$SigningDirectory) { $SigningDirectory = Join-Path $root '.signing' }
    New-Item -ItemType Directory -Path $SigningDirectory -Force | Out-Null
    $SigningDirectory = (Resolve-Path -LiteralPath $SigningDirectory).Path
    $keyStore = Join-Path $SigningDirectory 'openoise-modern.p12'
    $passwordPath = Join-Path $SigningDirectory 'signing-password.txt'
    if (!(Test-Path -LiteralPath $keyStore) -and !(Test-Path -LiteralPath $passwordPath)) {
        $secret = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        [IO.File]::WriteAllText($passwordPath, $secret + "`n")
        Remove-Variable secret
        $keytool = Join-Path $env:JAVA_HOME 'bin/keytool.exe'
        & $keytool -genkeypair -storetype PKCS12 -keystore $keyStore -storepass:file $passwordPath `
            -alias openoise-modern -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=OpeNoise Modern Local Build'
        if ($LASTEXITCODE -ne 0) { throw 'Local signing key creation failed.' }
    }
    if (!(Test-Path -LiteralPath $keyStore) -or !(Test-Path -LiteralPath $passwordPath)) {
        throw 'The signing key and its password file must both be present.'
    }

    $buildTools = Join-Path $env:ANDROID_HOME 'build-tools/35.0.0'
    $apkDirectory = 'android/app/build/outputs/apk/release'
    $metadata = Get-Content -LiteralPath (Join-Path $apkDirectory 'output-metadata.json') -Raw | ConvertFrom-Json
    $releaseApks = @($metadata.elements)
    if ($releaseApks.Count -ne 1 -or !$releaseApks[0].versionName -or !$releaseApks[0].outputFile) {
        throw 'Expected one versioned release APK in the Gradle output metadata.'
    }
    $apk = $releaseApks[0]
    $unsigned = Join-Path $apkDirectory $apk.outputFile
    $release = Join-Path 'dist' "OpeNoise-Modern-$($apk.versionName).apk"
    $aligned = Join-Path $apkDirectory 'app-release-aligned.apk'
    New-Item -ItemType Directory -Path (Split-Path -Parent $release) -Force | Out-Null
    & (Join-Path $buildTools 'zipalign.exe') -f -p 4 $unsigned $aligned
    if ($LASTEXITCODE -ne 0) { throw 'APK alignment failed.' }
    & (Join-Path $buildTools 'apksigner.bat') sign --ks $keyStore --ks-key-alias openoise-modern --ks-pass "file:$passwordPath" --out $release $aligned
    if ($LASTEXITCODE -ne 0) { throw 'APK signing failed.' }
    & (Join-Path $buildTools 'apksigner.bat') verify --verbose $release
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
    Get-FileHash -Algorithm SHA256 -LiteralPath $release
} finally {
    Pop-Location
}
