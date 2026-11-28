param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Output = (Join-Path $PSScriptRoot 'build/direct-apk')
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if (!$Sdk) { throw 'Set ANDROID_HOME or supply -Sdk.' }
$tools = Join-Path $Sdk 'build-tools/35.0.0'
$platform = Join-Path $Sdk 'platforms/android-36/android.jar'
if (!(Test-Path $platform) -or !(Test-Path "$tools/aapt2.exe")) {
    throw 'Install Android SDK Platform 36 and Build Tools 35.0.0.'
}
New-Item -ItemType Directory -Force $Output | Out-Null
$Output = (Resolve-Path $Output).Path
$classes = Join-Path $Output 'classes'
$dex = Join-Path $Output 'dex'
New-Item -ItemType Directory -Force $classes,$dex | Out-Null
$sources = Get-ChildItem "$PSScriptRoot/app/src/main/java" -Filter '*.java' -Recurse |
    ForEach-Object FullName
javac --release 17 -Xlint:all,-deprecation -classpath $platform -d $classes @sources
jar --create --file "$Output/classes.jar" -C $classes .
& "$tools/d8.bat" --min-api 26 --lib $platform --output $dex "$Output/classes.jar"

$manifest = Get-Content "$PSScriptRoot/app/src/main/AndroidManifest.xml" -Raw
$manifest.Replace('<manifest ', '<manifest package="org.digitaldost" ') |
    Set-Content -Encoding utf8 "$Output/AndroidManifest.xml"
& "$tools/aapt2.exe" link --manifest "$Output/AndroidManifest.xml" -I $platform --min-sdk-version 26 --target-sdk-version 35 --version-code 1 --version-name 1.0 -o "$Output/unsigned.apk"
jar --update --file "$Output/unsigned.apk" -C $dex classes.dex
& "$tools/zipalign.exe" -f 4 "$Output/unsigned.apk" "$Output/aligned.apk"
if (!(Test-Path "$Output/debug.keystore")) {
    keytool -genkeypair -keystore "$Output/debug.keystore" -storepass android -keypass android -alias digitaldost-debug -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=DigitalDost Debug'
}
& "$tools/apksigner.bat" sign --ks "$Output/debug.keystore" --ks-pass pass:android --key-pass pass:android --out "$Output/DigitalDost-debug.apk" "$Output/aligned.apk"
& "$tools/apksigner.bat" verify --verbose "$Output/DigitalDost-debug.apk"
