# Sign and sideload a release APK on Windows

Use Android Studio's bundled JDK 17 or a local JDK 17 and Android SDK 34. Keep the signing key under your control. A release APK or production private key is not included in this submission.

## Create a key once

In PowerShell, from the android/ folder, choose a private folder outside the project. This example stores the key under your Windows user profile. Keytool prompts for passwords and the certificate name. Keep an encrypted backup of the key and its password. Future updates require the same signing identity.

~~~powershell
$keyDir = Join-Path $env:USERPROFILE 'FamilyGuard-signing'
New-Item -ItemType Directory -Force -Path $keyDir | Out-Null
$env:FG_KEYSTORE = Join-Path $keyDir 'familyguard-release.jks'
$env:FG_KEY_ALIAS = 'familyguard'
keytool -genkeypair -keystore $env:FG_KEYSTORE -storetype JKS -alias $env:FG_KEY_ALIAS -keyalg RSA -keysize 3072 -validity 10000
~~~

## Supply credentials for this build

The Gradle signing configuration reads four process environment variables. PowerShell masks password entry. The signing process needs the plaintext values temporarily. Use the actual HTTPS URL copied from your Render service for the optional build-time origin.

~~~powershell
$env:FG_STORE_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'Keystore password' -AsSecureString)).Password
$env:FG_KEY_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'Key password' -AsSecureString)).Password
$env:FG_BACKEND_ORIGIN = (Read-Host 'Actual Render HTTPS origin').Trim().TrimEnd('/')
try {
    .\gradlew.bat :app:assembleRelease
    if ($LASTEXITCODE -ne 0) { throw 'Release build failed' }
} finally {
    Remove-Item Env:FG_STORE_PASSWORD,Env:FG_KEY_PASSWORD -ErrorAction SilentlyContinue
}
~~~

The output is app/build/outputs/apk/release/app-release.apk. Verify the APK signature with the installed Android SDK Build Tools, then record the SHA-256 digest and signing certificate fingerprint in your submission.

~~~powershell
$sdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$apk = 'app/build/outputs/apk/release/app-release.apk'
& (Join-Path $sdkRoot 'build-tools\34.0.0\apksigner.bat') verify --verbose --print-certs $apk
Get-FileHash $apk -Algorithm SHA256
adb devices
adb install -r $apk
~~~

Android Studio also supports Build → Generate Signed Bundle / APK → APK. Use the same keystore, alias and release variant. For this project's command-line signing checks configure the four signing variables when launching Studio or build with the PowerShell procedure above.

**Manual sideload.** Copy the signed APK to the phone. Open it with the selected Files app. When Android prompts, enable “Allow from this source” for that installer, finish the install, then turn that permission off. Open FamilyGuard from its launcher icon. An ADB install requires authorized USB debugging. A debug build and a release build usually have different signatures. On a disposable phone release Device Owner, confirm it is gone, then uninstall the debug build before installing the release. Uninstalling clears local pairing, queue and recovery-verification state. Pair again and repeat owner-release verification before kiosk tests.

[Android app signing](https://developer.android.com/studio/publish/app-signing) · [ADB](https://developer.android.com/tools/adb)
