$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$lib = Join-Path $env:ANDROID_HOME 'platforms/android-37.0/android.jar'
$d8 = Join-Path $env:ANDROID_HOME 'build-tools/37.0.0/d8.bat'
$build = New-Item -Type Directory -Force build
javac -encoding UTF-8 --release 11 -cp $lib -d $build.FullName src/HyperDex.java src/ArtFailure.java
if ($LASTEXITCODE) {throw 'javac failed'}
$classes = (Get-ChildItem build/HyperDex.class,build/ArtFailure.class).FullName
& $d8 --lib $lib --min-api 35 --output build/index.jar $classes
if ($LASTEXITCODE) {throw 'D8 failed'}
foreach ($arch in @("aarch64", "x86_64")) {
    zig cc -target "$arch-linux-musl" -static -Oz -s "-Wl,-z,max-page-size=16384" src/watch.c -o "build/hyperdex-$arch"
    if ($LASTEXITCODE) {throw "watcher build failed: $arch"}
}
python pack.py
if ($LASTEXITCODE) {throw 'packaging failed'}
