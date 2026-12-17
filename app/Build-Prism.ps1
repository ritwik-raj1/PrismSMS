# Run from this workspace with PowerShell 7. Keep credentials out of the script.
[CmdletBinding()]
param(
    [string]$Workspace = (Join-Path $PSScriptRoot '../../..'),
    [string]$Keystore,
    [string]$Baseline
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$workspacePath = (Resolve-Path -LiteralPath $Workspace).Path
$project = Join-Path $workspacePath 'outputs/PrismSMS'
$src = Join-Path $project 'app/src/main'
$toolsPath = Join-Path $workspacePath 'work/android-15'
$platform = Join-Path $workspacePath 'work/android-35/android.jar'
$buildPath = Join-Path $workspacePath ('work/prism-optimized-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path "$buildPath/classes","$buildPath/dex","$buildPath/generated" | Out-Null
Write-Output "Build directory $buildPath"
$gradle = Get-Content -Raw -LiteralPath "$project/app/build.gradle"
$code = [regex]::Match($gradle,'versionCode\s+(\d+)').Groups[1].Value
$version = [regex]::Match($gradle,"versionName\s+'([^']+)'").Groups[1].Value
$minimum = [regex]::Match($gradle,'minSdk\s+(\d+)').Groups[1].Value
if (!$code -or !$version -or !$minimum) { throw 'Missing Android version settings' }
& "$toolsPath/aapt2.exe" compile --dir "$src/res" -o "$buildPath/res.zip"
& "$toolsPath/aapt2.exe" link -I $platform --manifest "$src/AndroidManifest.xml" --java "$buildPath/generated" --proguard "$buildPath/manifest.pro" --version-code $code --version-name $version -o "$buildPath/package.apk" "$buildPath/res.zip"
$sources = @(Get-ChildItem "$src/java","$buildPath/generated" -Recurse -File -Filter '*.java' | ForEach-Object FullName)
javac.exe --release 8 -encoding UTF-8 -classpath $platform -d "$buildPath/classes" $sources
jar.exe cf "$buildPath/program.jar" -C "$buildPath/classes" .
java.exe -cp "$toolsPath/lib/d8.jar" com.android.tools.r8.R8 --release --min-api $minimum --lib $platform --pg-conf "$buildPath/manifest.pro" --pg-conf "$PSScriptRoot/release.pro" --pg-map-output "$buildPath/mapping.txt" --output "$buildPath/dex" "$buildPath/program.jar"
jar.exe uf "$buildPath/package.apk" -C "$buildPath/dex" classes.dex
& "$toolsPath/zipalign.exe" -f 4 "$buildPath/package.apk" "$buildPath/aligned.apk"
if (!$Keystore) {
    Write-Output "Unsigned output $buildPath/aligned.apk"
    return
}
$signer = "$toolsPath/lib/apksigner.jar"
$target = "$buildPath/PrismSMS-v$version.apk"
# The minimum supported Android release is 10. Use v2/v3 signing.
java.exe --enable-native-access=ALL-UNNAMED -jar $signer sign --ks $Keystore --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false --out $target "$buildPath/aligned.apk"
& "$toolsPath/zipalign.exe" -c 4 $target
$cert = java.exe --enable-native-access=ALL-UNNAMED -jar $signer verify --print-certs $target | Select-String 'certificate SHA-256 digest:' | ForEach-Object Line
if (!$cert) { throw 'Missing signer' }
if ($Baseline) {
    $before = java.exe --enable-native-access=ALL-UNNAMED -jar $signer verify --print-certs $Baseline | Select-String 'certificate SHA-256 digest:' | ForEach-Object Line
    if (!$before -or ($before -join ',') -ne ($cert -join ',')) { throw 'Signer changed' }
}
Get-Item -LiteralPath $target | Select-Object FullName,Length | Format-List
Get-FileHash -LiteralPath $target -Algorithm SHA256 | Format-List
