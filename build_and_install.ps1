param(
    [string]$Device = $env:ADB_DEVICE
)

$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Build = Join-Path $Root 'build'

$Sdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) |
    Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $Sdk) { throw 'Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT.' }

$BuildToolsDir = Get-ChildItem -Path (Join-Path $Sdk 'build-tools') -Directory -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
if (-not $BuildToolsDir) { throw "No Android build-tools found under $Sdk\build-tools" }

$AndroidJar = Get-ChildItem -Path (Join-Path $Sdk 'platforms\android-*\android.jar') -ErrorAction SilentlyContinue |
    Sort-Object { $_.Directory.Name } -Descending | Select-Object -First 1 -ExpandProperty FullName
if (-not $AndroidJar) { throw "android.jar not found under $Sdk\platforms" }

function Resolve-JdkTool([string]$ToolName) {
    if ($env:JAVA_HOME) {
        $candidate = Join-Path $env:JAVA_HOME ("bin\$ToolName")
        if (Test-Path $candidate) { return $candidate }
    }
    $cmd = Get-Command $ToolName -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source
    if ($cmd) { return $cmd }
    $searchRoots = @(
        (Join-Path ${env:ProgramFiles} 'Eclipse Adoptium'),
        (Join-Path ${env:ProgramFiles} 'Java'),
        (Join-Path ${env:ProgramFiles} 'Android\Android Studio\jbr')
    )
    foreach ($sr in $searchRoots) {
        if ($sr -and (Test-Path $sr)) {
            $hit = Get-ChildItem -Path $sr -Recurse -Filter $ToolName -ErrorAction SilentlyContinue |
                Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
            if ($hit) { return $hit }
        }
    }
    throw "JDK tool not found: $ToolName. Set JAVA_HOME or add JDK bin to PATH."
}

$Aapt2 = Join-Path $BuildToolsDir 'aapt2.exe'
$D8 = Join-Path $BuildToolsDir 'd8.bat'
$ZipAlign = Join-Path $BuildToolsDir 'zipalign.exe'
$ApkSigner = Join-Path $BuildToolsDir 'apksigner.bat'
$DexDump = Join-Path $BuildToolsDir 'dexdump.exe'
$Javac = Resolve-JdkTool 'javac.exe'
$Jar = Resolve-JdkTool 'jar.exe'
$Keytool = Resolve-JdkTool 'keytool.exe'

$adbArgs = if ($Device) { @('-s', $Device) } else { @() }

$Keystore = Join-Path $Build 'debug.jks'
if (Test-Path $Build) {
    Get-ChildItem $Build -Exclude 'debug.jks' | Remove-Item -Recurse -Force
} else {
    New-Item -ItemType Directory -Path $Build | Out-Null
}

$GenDir = Join-Path $Build 'gen'
$ProvidedClasses = Join-Path $Build 'provided-classes'
$AppClasses = Join-Path $Build 'app-classes'
$DexDir = Join-Path $Build 'dex'
New-Item -ItemType Directory -Path $GenDir, $ProvidedClasses, $AppClasses, $DexDir -Force | Out-Null

Write-Host '[1/6] Compiling resources with aapt2...'
$ResZip = Join-Path $Build 'res.zip'
& $Aapt2 compile --dir (Join-Path $Root 'res') -o $ResZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed ($LASTEXITCODE)" }

$UnsignedApk = Join-Path $Build 'unsigned.apk'
& $Aapt2 link `
    -o $UnsignedApk `
    -I $AndroidJar `
    --manifest (Join-Path $Root 'AndroidManifest.xml') `
    -A (Join-Path $Root 'assets') `
    --java $GenDir `
    --auto-add-overlay `
    $ResZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed ($LASTEXITCODE)" }

Write-Host '[2/6] Compiling compile-only Xposed stubs...'
$ProvidedFiles = (Get-ChildItem -Path (Join-Path $Root 'provided') -Recurse -Filter '*.java').FullName
& $Javac -encoding UTF-8 --release 11 -cp $AndroidJar -d $ProvidedClasses @ProvidedFiles
if ($LASTEXITCODE -ne 0) { throw "javac provided stubs failed ($LASTEXITCODE)" }

Write-Host '[3/6] Compiling module sources...'
$SrcFiles = @()
$SrcFiles += (Get-ChildItem -Path (Join-Path $Root 'src') -Recurse -Filter '*.java').FullName
$SrcFiles += (Get-ChildItem -Path $GenDir -Recurse -Filter '*.java').FullName
$Cp = "$AndroidJar;$ProvidedClasses"
& $Javac -encoding UTF-8 --release 11 -Xlint:deprecation -cp $Cp -d $AppClasses @SrcFiles
if ($LASTEXITCODE -ne 0) { throw "javac app sources failed ($LASTEXITCODE)" }

Write-Host '[4/6] Dexing with d8 (excluding provided Xposed stubs)...'
$AppJar = Join-Path $Build 'app-classes.jar'
& $Jar cf $AppJar -C $AppClasses .
if ($LASTEXITCODE -ne 0) { throw "jar packaging failed ($LASTEXITCODE)" }
& $D8 --min-api 31 --lib $AndroidJar --output $DexDir $AppJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed ($LASTEXITCODE)" }

$DexFile = Join-Path $DexDir 'classes.dex'
if (-not (Test-Path $DexFile)) { throw "classes.dex missing at $DexFile" }

# Verify de/robv/android/xposed is NOT inside classes.dex
if (Test-Path $DexDump) {
    $dexSummary = & $DexDump -f $DexFile 2>&1
    $leaked = $dexSummary | Select-String -Pattern 'Class descriptor\s*:\s*''Lde/robv/android/xposed/'
    if ($leaked) {
        throw "Compile-only Xposed stub leaked into classes.dex: $leaked"
    }
}

Write-Host '[5/6] Packaging, zipaligning, and signing APK...'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($UnsignedApk, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $zip, $DexFile, 'classes.dex', [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    $entries = $zip.Entries | Select-Object -ExpandProperty FullName
    if ($entries -notcontains 'assets/xposed_init') { throw 'assets/xposed_init missing in APK' }
    if ($entries -notcontains 'assets/b9x_hero.png') { throw 'assets/b9x_hero.png missing in APK' }
} finally {
    $zip.Dispose()
}

$AlignedApk = Join-Path $Build 'aligned.apk'
& $ZipAlign -f -p 4 $UnsignedApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed ($LASTEXITCODE)" }

if (-not (Test-Path $Keystore)) {
    & $Keytool -genkeypair -v `
        -keystore $Keystore `
        -storepass android `
        -keypass android `
        -alias androiddebugkey `
        -keyalg RSA `
        -keysize 2048 `
        -validity 10000 `
        -dname 'CN=Pomelo,O=B9xFusion,C=CN'
    if ($LASTEXITCODE -ne 0) { throw "keytool failed ($LASTEXITCODE)" }
}

$OutApk = Join-Path $Build 'b9x-fusion.apk'
& $ApkSigner sign `
    --ks $Keystore `
    --ks-pass pass:android `
    --key-pass pass:android `
    --ks-key-alias androiddebugkey `
    --out $OutApk `
    $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed ($LASTEXITCODE)" }

& $ApkSigner verify --print-certs $OutApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed ($LASTEXITCODE)" }

$targetLabel = if ($Device) { $Device } else { 'default adb target' }
Write-Host "[6/6] Installing APK onto $targetLabel..."
& adb @adbArgs push $OutApk /data/local/tmp/b9x-fusion.apk | Out-Null
if ($LASTEXITCODE -ne 0) { throw "adb push failed ($LASTEXITCODE)" }
& adb @adbArgs shell 'su -c "pm install -r /data/local/tmp/b9x-fusion.apk" ; rm -f /data/local/tmp/b9x-fusion.apk'
if ($LASTEXITCODE -ne 0) { throw "pm install failed ($LASTEXITCODE)" }

$pmPath = & adb @adbArgs shell pm path com.pomelo.b9xfusion
if (-not $pmPath) { throw "pm path check returned empty for com.pomelo.b9xfusion" }
Write-Host "Installed: $pmPath"
Write-Host "BUILD_AND_INSTALL_OK"
