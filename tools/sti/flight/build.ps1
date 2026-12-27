# JDK 21 and Gradle from the checkout. Never bundles private ROMs or recorded data.
param([Parameter(Mandatory)][string]$Destination, [switch]$Offline)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../..')).Path
$out = [IO.Path]::GetFullPath($Destination)
$target = Join-Path $out 'Atlas Flight Recorder'
if (Test-Path -LiteralPath $target) { throw "Choose a fresh destination. Target exists at $target" }
$jdk = $env:JAVA_HOME
if (-not $jdk) { throw 'Set JAVA_HOME to a Windows JDK 21 installation.' }
$build = Join-Path $root 'java'
Push-Location -LiteralPath $build
try {
    $options = @('installDist','--console=plain')
    if ($Offline) { $options += '--offline' }
    & .\gradlew.bat @options
    if ($LASTEXITCODE -ne 0) { throw 'Gradle installDist failed.' }
    $lib = (Resolve-Path -LiteralPath '.\build\install\atlas\lib').Path
    $main = Get-ChildItem -LiteralPath $lib -Filter 'atlas-*.jar'
    if (@($main).Count -ne 1) { throw 'Expected exactly one Atlas application JAR.' }
    $icon = Join-Path $build 'build\flight.ico'
    & "$jdk\bin\java.exe" (Join-Path $PSScriptRoot 'FlightIcon.java') $icon
    if ($LASTEXITCODE -ne 0) { throw 'Icon generation failed.' }
    $editor = 'Atlas-STI=' + (Join-Path $PSScriptRoot 'atlas.properties')
    $package = @('--type','app-image','--name','Atlas Flight Recorder','--app-version','1.0.0',
        '--dest',$out,'--input',$lib,'--main-jar',$main.Name,
        '--main-class','com.github.manevolent.atlas.ui.component.sti.flight.FlightRecorder',
        '--icon',$icon,'--add-launcher',$editor,'--java-options','-Djava.awt.headless=false')
    & "$jdk\bin\jpackage.exe" @package
    if ($LASTEXITCODE -ne 0) { throw 'jpackage failed.' }
    Copy-Item -LiteralPath (Join-Path $root 'LICENSE') -Destination $target
    Write-Output $target
} finally { Pop-Location }
