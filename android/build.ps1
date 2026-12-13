# Compila el APK de Tier list BTD6 sin Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner
# Uso: .\build.ps1 -Tools <carpeta con jdk\ y sdk\> -KeyDir <carpeta de la firma> -VersionCode 2 -VersionName 1.1
param(
  [Parameter(Mandatory)] [string]$Tools,
  [Parameter(Mandatory)] [string]$KeyDir,
  [Parameter(Mandatory)] [int]$VersionCode,
  [Parameter(Mandatory)] [string]$VersionName,
  [string]$Out = "$PSScriptRoot\out"
)
$ErrorActionPreference = 'Stop'
$jdk = Get-ChildItem "$Tools\jdk" -Directory | Select-Object -First 1
$env:JAVA_HOME = $jdk.FullName; $env:Path = "$env:JAVA_HOME\bin;$env:Path"
$BT = "$Tools\sdk\build-tools\34.0.0"
$AJ = "$Tools\sdk\platforms\android-34\android.jar"
$P  = $PSScriptRoot
$O  = $Out
if (Test-Path $O) { Remove-Item $O -Recurse -Force -Confirm:$false }
New-Item -ItemType Directory -Force "$O\gen", "$O\classes", "$O\dex", "$O\assets\www" | Out-Null

function Run($exe, [string[]]$a) {
  $ErrorActionPreference = 'Continue'
  & $exe @a 2>&1 | ForEach-Object { "$_" }
  if ($LASTEXITCODE -ne 0) { throw "Fallo: $exe" }
}

Write-Output '1/7 web'
Copy-Item "$P\..\web\*" "$O\assets\www\" -Recurse
$html = [IO.File]::ReadAllText("$O\assets\www\index.html")
$shim = [IO.File]::ReadAllText("$P\shim.html")
$anchor = '<script src="fonts.js"></script>'
if (-not $html.Contains($anchor)) { throw 'index.html no tiene fonts.js' }
$html = $html.Replace($anchor, $shim + $anchor).Replace('src="map_imgs.js?v=2"', 'src="map_imgs.js"')
[IO.File]::WriteAllText("$O\assets\www\index.html", $html, (New-Object Text.UTF8Encoding $false))

Write-Output '2/7 recursos'
Run "$BT\aapt2.exe" @('compile', '--dir', "$P\res", '-o', "$O\res.zip")
Run "$BT\aapt2.exe" @('link', '-o', "$O\base.apk", '-I', $AJ, '--manifest', "$P\AndroidManifest.xml",
    '--java', "$O\gen", '--min-sdk-version', '29', '--target-sdk-version', '34',
    '--replace-version', '--version-code', "$VersionCode", '--version-name', $VersionName, "$O\res.zip")

Write-Output '3/7 java'
$srcs = @(Get-ChildItem "$P\src", "$O\gen" -Recurse -Filter *.java | ForEach-Object FullName)
Run "javac.exe" (@('-nowarn', '-Xlint:-options', '-source', '8', '-target', '8', '-encoding', 'UTF-8', '-bootclasspath', $AJ, '-classpath', $AJ, '-d', "$O\classes") + $srcs)

Write-Output '4/7 dex'
$classes = @(Get-ChildItem "$O\classes" -Recurse -Filter *.class | ForEach-Object FullName)
Run "$BT\d8.bat" (@('--release', '--min-api', '29', '--lib', $AJ, '--output', "$O\dex") + $classes)

Write-Output '5/7 empaquetar'
Push-Location "$O\dex"; Run "jar.exe" @('uf', "$O\base.apk", 'classes.dex'); Pop-Location
Run "jar.exe" @('uf', "$O\base.apk", '-C', "$O", 'assets')
Run "$BT\zipalign.exe" @('-p', '-f', '4', "$O\base.apk", "$O\aligned.apk")

Write-Output '6/7 firma'
$ks = "$KeyDir\tierlist-btd6.keystore"; $pwFile = "$KeyDir\clave-de-la-firma.txt"
if (-not (Test-Path $ks)) { throw "No encuentro la firma en $KeyDir (sin ella no se puede actualizar la app instalada)" }
$pw = Get-Content $pwFile -Raw
Run "$BT\apksigner.bat" @('sign', '--ks', $ks, '--ks-key-alias', 'tierlist', '--ks-pass', "pass:$pw", '--key-pass', "pass:$pw", '--out', "$O\TierListBTD6.apk", "$O\aligned.apk")

Write-Output '7/7 verificar'
Run "$BT\apksigner.bat" @('verify', "$O\TierListBTD6.apk")
Get-Item "$O\TierListBTD6.apk" | Select-Object Name, Length
