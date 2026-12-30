$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$lib = Join-Path $env:ANDROID_HOME 'platforms/android-37.0/android.jar'
$d8 = Join-Path $env:ANDROID_HOME 'build-tools/37.0.0/d8.bat'
$build = New-Item -Type Directory -Force build
javac -encoding UTF-8 --release 11 -cp $lib -d $build.FullName src/HyperDex.java src/ArtFailure.java
if ($LASTEXITCODE) {throw 'javac failed'}
$classes = (Get-ChildItem build/HyperDex*.class,build/ArtFailure.class).FullName
& $d8 --lib $lib --min-api 35 --output build/index.jar $classes
if ($LASTEXITCODE) {throw 'D8 failed'}
python pack.py
if ($LASTEXITCODE) {throw 'packaging failed'}
