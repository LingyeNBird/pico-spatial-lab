# Builds pico-cam-bridge.exe + virtualcam_mf.dll into .\dist (Windows, Rust MSVC toolchain).
# Usage:  powershell -ExecutionPolicy Bypass -File tools\pico-cam-bridge\build.ps1
$ErrorActionPreference = 'Stop'
$rev  = '7916dc867b05a1922d101693f7efd27c532437fc'   # User0x0100/virtualcam
$root = $PSScriptRoot
$vc   = Join-Path $root 'target\virtualcam-src'

if (-not (Test-Path (Join-Path $vc '.git'))) {
    git clone --quiet https://github.com/User0x0100/virtualcam.git $vc
    if ($LASTEXITCODE) { throw 'git clone failed' }
}
git -C $vc checkout --quiet $rev
if ($LASTEXITCODE) { git -C $vc fetch --quiet origin; git -C $vc checkout --quiet $rev }
if ($LASTEXITCODE) { throw "cannot check out virtualcam $rev" }

cargo build --release -p virtualcam-mf --manifest-path (Join-Path $vc 'Cargo.toml')
if ($LASTEXITCODE) { throw 'virtualcam-mf build failed' }
cargo build --release --locked --manifest-path (Join-Path $root 'Cargo.toml')
if ($LASTEXITCODE) { throw 'pico-cam-bridge build failed' }

$dist = Join-Path $root 'dist'
New-Item -ItemType Directory -Force $dist | Out-Null
Copy-Item (Join-Path $root 'target\release\pico-cam-bridge.exe') $dist -Force
Copy-Item (Join-Path $vc 'target\release\virtualcam_mf.dll') $dist -Force
Copy-Item (Join-Path $vc 'LICENSE') (Join-Path $dist 'virtualcam-LICENSE.txt') -Force
Write-Host "OK -> $dist"
