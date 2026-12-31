param(
    [ValidateSet("debug", "release")]
    [string]$Variant = "release",
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$AndroidJar = "",
    [string]$BuildTools = "",
    [string]$OutputDir = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$app = Join-Path $root "app"
$build = Join-Path $root "build\$Variant"
$localToolchain = Join-Path $env:USERPROFILE "Documents\deepseek-harness\default-workspace\toolchain"

if (-not $JdkHome -and (Test-Path (Join-Path $localToolchain "jdk-17.0.20.1+1"))) {
    $JdkHome = Join-Path $localToolchain "jdk-17.0.20.1+1"
}
if (-not $AndroidJar) {
    $candidates = @()
    if ($env:ANDROID_HOME) {
        $candidates += (Join-Path $env:ANDROID_HOME "platforms\android-31\android.jar")
    }
    $candidates += (Join-Path $localToolchain "plat\android-12\android.jar")
    $AndroidJar = $candidates | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
}
if (-not $BuildTools) {
    $candidates = @()
    if ($env:ANDROID_HOME) {
        $candidates += (Join-Path $env:ANDROID_HOME "build-tools\34.0.0")
    }
    $candidates += (Join-Path $localToolchain "bt\android-14")
    $BuildTools = $candidates | Where-Object { $_ -and (Test-Path (Join-Path $_ "aapt2.exe")) } | Select-Object -First 1
}
if (-not $OutputDir) { $OutputDir = Join-Path $root "dist" }
if (-not $JdkHome -or -not (Test-Path (Join-Path $JdkHome "bin\javac.exe"))) {
    throw "JDK 17 not found. Pass -JdkHome or set JAVA_HOME."
}
if (-not $AndroidJar -or -not (Test-Path $AndroidJar)) {
    throw "android.jar not found. Pass -AndroidJar pointing at an API 31+ platform jar."
}
if (-not $BuildTools -or -not (Test-Path (Join-Path $BuildTools "aapt2.exe")) -or
    -not (Test-Path (Join-Path $BuildTools "d8.bat"))) {
    throw "Android build-tools not found. Pass -BuildTools (needs aapt2, d8, zipalign, apksigner)."
}

$java = Join-Path $JdkHome "bin\java.exe"
$javac = Join-Path $JdkHome "bin\javac.exe"
$jarTool = Join-Path $JdkHome "bin\jar.exe"
$keytool = Join-Path $JdkHome "bin\keytool.exe"
$aapt2 = Join-Path $BuildTools "aapt2.exe"
$d8 = Join-Path $BuildTools "d8.bat"
$zipalign = Join-Path $BuildTools "zipalign.exe"
$apksigner = Join-Path $BuildTools "apksigner.bat"
$env:JAVA_HOME = $JdkHome
$env:Path = (Join-Path $JdkHome "bin") + ";" + $BuildTools + ";" + $env:Path

$versionCode = "1"
$versionName = "1.0.0"
$versionSuffix = if ($Variant -eq "debug") { "debug" } else { "release" }
$apkName = "DoubaoWake-$versionName-$versionSuffix.apk"
$libs = @(Get-ChildItem (Join-Path $app "libs") -Filter "*.jar" | Sort-Object Name)
$sherpa = $libs | Where-Object { $_.Name -like "sherpa-onnx-*" } | Select-Object -First 1
$kotlin = $libs | Where-Object { $_.Name -like "kotlin-stdlib-*" } | Select-Object -First 1
if (-not $sherpa -or -not $kotlin) { throw "Missing app/libs sherpa-onnx or kotlin-stdlib jar." }

Write-Host "== DoubaoWake $Variant build =="
Write-Host "JDK: $JdkHome"
Write-Host "android.jar: $AndroidJar"
Write-Host "build-tools: $BuildTools"

if (Test-Path $build) { Remove-Item -LiteralPath $build -Recurse -Force }
New-Item -ItemType Directory -Force -Path $build, (Join-Path $build "gen"),
    (Join-Path $build "classes"), (Join-Path $build "dex"), (Join-Path $build "assets") | Out-Null
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

# 1. Merge assets. License files are stored inside the APK under assets/licenses.
Copy-Item -Path (Join-Path $app "src\main\assets\*") -Destination (Join-Path $build "assets") -Recurse -Force
$licensesDir = Join-Path $build "assets\licenses"
New-Item -ItemType Directory -Force -Path $licensesDir | Out-Null
Copy-Item (Join-Path $root "licenses\*") -Destination $licensesDir -Recurse -Force
if ($Variant -eq "debug") {
    $debugAssets = Join-Path $app "src\debug\assets"
    if (Test-Path $debugAssets) {
        Copy-Item -Path (Join-Path $debugAssets "*") -Destination (Join-Path $build "assets") -Recurse -Force
    }
}

# 2. Generate a per-variant manifest. Debug-only receiver never exists in release.
$manifest = [IO.File]::ReadAllText((Join-Path $app "src\main\AndroidManifest.xml"))
if ($Variant -eq "debug") {
    $manifest = $manifest.Replace('android:debuggable="false"', 'android:debuggable="true"')
    $receiver = @'
        <receiver
            android:name=".DebugReceiver"
            android:exported="true">
            <intent-filter>
                <action android:name="com.desmond.doubowake.DEBUG" />
            </intent-filter>
        </receiver>
'@
    $manifest = $manifest.Replace("<!-- DEBUG_RECEIVER -->", $receiver)
} else {
    $manifest = $manifest.Replace("<!-- DEBUG_RECEIVER -->", "")
}
$manifestPath = Join-Path $build "AndroidManifest.xml"
[IO.File]::WriteAllText($manifestPath, $manifest, (New-Object Text.UTF8Encoding($false)))

# 3. aapt2 compile + link.
$resZip = Join-Path $build "resources.zip"
$baseApk = Join-Path $build "base-unaligned.apk"
$genDir = Join-Path $build "gen"
$relBuild = "build\$Variant"
Push-Location $root
try {
    # aapt2 2.19 cannot open absolute paths containing non-ASCII characters. Running it with
    # paths relative to the project root works even when the workspace itself has CJK folders.
    & $aapt2 compile --dir "app\src\main\res" -o "$relBuild\resources.zip"
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
    $extraResArgs = @()
    if ($Variant -eq "debug" -and (Test-Path (Join-Path $app "src\debug\res"))) {
        & $aapt2 compile --dir "app\src\debug\res" -o "$relBuild\resources-debug.zip"
        if ($LASTEXITCODE -ne 0) { throw "aapt2 debug resource compile failed" }
        $extraResArgs += @("-R", "$relBuild\resources-debug.zip")
    }
    & $aapt2 link -o "$relBuild\base-unaligned.apk" -I $AndroidJar `
        --manifest "$relBuild\AndroidManifest.xml" -R "$relBuild\resources.zip" @extraResArgs `
        -A "$relBuild\assets" --java "$relBuild\gen" `
        --min-sdk-version 31 --target-sdk-version 31 `
        --version-code $versionCode --version-name $versionName --auto-add-overlay
    if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }
} finally {
    Pop-Location
}

# 4. javac. The project intentionally has no third-party UI framework.
$sourceRoots = @(
    (Join-Path $app "src\main\java"),
    $genDir
)
if ($Variant -eq "debug") {
    $debugSrc = Join-Path $app "src\debug\java"
    if (Test-Path $debugSrc) { $sourceRoots += $debugSrc }
}
$sources = @()
foreach ($sr in $sourceRoots) {
    $sources += @(Get-ChildItem $sr -Recurse -Filter "*.java" | ForEach-Object { $_.FullName })
}
if ($sources.Count -eq 0) { throw "No Java sources found." }
$classpath = (@($AndroidJar, $sherpa.FullName, $kotlin.FullName) -join ";")
$classesDir = Join-Path $build "classes"
& $javac -encoding UTF-8 -source 17 -target 17 -Xlint:-options -classpath $classpath `
    -d $classesDir @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

# 5. d8. Include the Kotlin runtime because the sherpa-onnx API jar is Kotlin-compiled.
$classesJar = Join-Path $build "classes.jar"
& $jarTool cf $classesJar -C $classesDir .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }
$dexDir = Join-Path $build "dex"
$d8Args = @("--release", "--min-api", "31", "--lib", $AndroidJar, "--output", $dexDir,
    $classesJar, $sherpa.FullName, $kotlin.FullName)
& $d8 @d8Args
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

# 6. Add classes*.dex and native libraries into the resource APK.
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($baseApk,
    [System.IO.Compression.ZipArchiveMode]::Update)
try {
    # aapt2 2.19 on Windows writes asset entry names with backslashes. Android's AssetManager
    # expects forward slashes, so rewrite the whole assets tree ourselves.
    foreach ($entry in @($zip.Entries) | Where-Object {
            $_.FullName -like "assets/*" -or $_.FullName -like "assets\*" }) {
        $entry.Delete()
    }
    $assetRoot = (Join-Path $build "assets").TrimEnd("\") + "\"
    foreach ($assetFile in Get-ChildItem (Join-Path $build "assets") -Recurse -File) {
        $relative = $assetFile.FullName.Substring($assetRoot.Length).Replace("\", "/")
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $assetFile.FullName,
            "assets/" + $relative, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
    foreach ($dex in Get-ChildItem $dexDir -Filter "classes*.dex" | Sort-Object Name) {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dex.FullName,
            $dex.Name, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
    foreach ($so in Get-ChildItem (Join-Path $app "src\main\jniLibs\arm64-v8a") -Filter "*.so") {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $so.FullName,
            "lib/arm64-v8a/" + $so.Name, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally {
    $zip.Dispose()
}
$checkZip = [System.IO.Compression.ZipFile]::OpenRead($baseApk)
try {
    foreach ($entry in $checkZip.Entries) {
        if ($entry.FullName.Contains("\")) {
            throw "Backslash in APK entry name: $($entry.FullName)"
        }
    }
} finally {
    $checkZip.Dispose()
}

$aligned = Join-Path $build "aligned.apk"
& $zipalign -f -p 4 $baseApk $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

# 7. Stable local test signing key. Included so updates can be installed over this build.
$signingDir = Join-Path $root "signing"
New-Item -ItemType Directory -Force -Path $signingDir | Out-Null
$keystore = Join-Path $signingDir "doubowake-release.jks"
$ksPass = "doubowake2026"
$keyAlias = "doubowake"
if (-not (Test-Path $keystore)) {
    & $keytool -genkeypair -keystore $keystore -storepass $ksPass -keypass $ksPass `
        -alias $keyAlias -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=DoubaoWake,O=Local,C=CN" -noprompt
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}
$outApk = Join-Path $OutputDir $apkName
$signArgs = @("sign", "--ks", $keystore, "--ks-key-alias", $keyAlias,
    "--ks-pass", "pass:$ksPass", "--key-pass", "pass:$ksPass",
    "--min-sdk-version", "31", "--v1-signing-enabled", "false",
    "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
    "--out", $outApk, $aligned)
& $apksigner @signArgs
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }
& $apksigner verify --verbose --print-certs --min-sdk-version 31 $outApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Host ("APK: " + $outApk)
Get-FileHash -Algorithm SHA256 $outApk | Format-List
