# Windows build using the Android SDK directly. No Gradle or network access required.
param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$BuildTools = '36.0.0',
    [string]$Keystore = (Join-Path $PSScriptRoot 'build\debug.jks')
)
$ErrorActionPreference = 'Stop'

function Invoke-LoopBuildStep {
    $tool = $args[0]
    $params = $args[1..($args.Count-1)]
    & $tool @params
    if ($LASTEXITCODE -ne 0) { throw "Build step failed in $tool" }
}

if (!$Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (!$Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$bt = Join-Path $Sdk "build-tools\$BuildTools"
$android = Join-Path $Sdk 'platforms\android-36\android.jar'
if (!(Test-Path -LiteralPath $android) -or !(Test-Path -LiteralPath "$bt\aapt2.exe")) {
    throw "Install SDK Platform 36 and Build Tools $BuildTools or pass -Sdk with the SDK root."
}
$here = $PSScriptRoot
$out = Join-Path $here 'build'
$classes = Join-Path $out 'classes'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
# Never package stale bytecode from a previous build.
if (Get-ChildItem -Path "$classes\*" -Force -ErrorAction SilentlyContinue) {
    $classes = Join-Path $out ('classes-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $classes | Out-Null
}
if (!(Test-Path -LiteralPath $Keystore)) {
    if ($PSBoundParameters.ContainsKey('Keystore')) { throw 'Specified signing keystore is missing.' }
    Invoke-LoopBuildStep keytool.exe -genkeypair -keystore $Keystore -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=Loop Live development'
}
Invoke-LoopBuildStep "$bt\aapt2.exe" compile --dir "$here\res" -o "$out\compiled.zip"
Invoke-LoopBuildStep "$bt\aapt2.exe" link -I $android --manifest "$here\AndroidManifest.xml" -o "$out\base.apk" "$out\compiled.zip"
$src = Get-ChildItem -Path "$here\src\*.java" | Select-Object -ExpandProperty FullName
& javac.exe --release 8 -encoding UTF-8 -classpath $android -d $classes @src
if ($LASTEXITCODE -ne 0) { throw 'Java compilation failed' }
Invoke-LoopBuildStep jar.exe cf "$out\app.jar" -C $classes .
Invoke-LoopBuildStep java.exe -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --min-api 33 --lib $android --output $out "$out\app.jar"
Invoke-LoopBuildStep jar.exe uf "$out\base.apk" -C $out classes.dex
Invoke-LoopBuildStep "$bt\zipalign.exe" -f 4 "$out\base.apk" "$out\aligned.apk"
$signing = @('--ks-pass','pass:android','--key-pass','pass:android')
if ($PSBoundParameters.ContainsKey('Keystore') -and $env:LOOPLIVE_STORE_PASS) {
    $signing = @('--ks-pass','env:LOOPLIVE_STORE_PASS','--key-pass','env:LOOPLIVE_STORE_PASS')
}
& java.exe -jar "$bt\lib\apksigner.jar" sign --ks $Keystore @signing --out "$here\LoopLive.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'APK signing failed' }
Invoke-LoopBuildStep java.exe -jar "$bt\lib\apksigner.jar" verify --verbose "$here\LoopLive.apk"
Get-Item -LiteralPath "$here\LoopLive.apk" | Select-Object Name,Length
