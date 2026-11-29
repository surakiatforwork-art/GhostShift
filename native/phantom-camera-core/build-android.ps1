$ErrorActionPreference = 'Stop'
$env:Path = "$env:USERPROFILE\.cargo\bin;$env:Path"
Set-Location $PSScriptRoot
$sdk = $env:ANDROID_HOME
if (!$sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$ndk = Get-ChildItem (Join-Path $sdk 'ndk') -Directory | Where-Object {
    Test-Path (Join-Path $_.FullName 'toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe')
} | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1 -ExpandProperty FullName
if (!$ndk) { throw 'No complete Android NDK' }
$clang = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe'
$targets = @(
    @{ abi='arm64-v8a'; rust='aarch64-linux-android'; clang='aarch64-linux-android26' },
    @{ abi='armeabi-v7a'; rust='armv7-linux-androideabi'; clang='armv7a-linux-androideabi26' },
    @{ abi='x86_64'; rust='x86_64-linux-android'; clang='x86_64-linux-android26' },
    @{ abi='x86'; rust='i686-linux-android'; clang='i686-linux-android26' }
)
foreach ($t in $targets) {
    $key = 'CARGO_TARGET_' + $t.rust.ToUpper().Replace('-','_')
    [Environment]::SetEnvironmentVariable($key + '_LINKER', $clang)
    [Environment]::SetEnvironmentVariable($key + '_RUSTFLAGS', "-C link-arg=--target=$($t.clang) -C link-arg=-Wl,-z,max-page-size=16384")
    & cargo +stable-x86_64-pc-windows-gnu build --release --locked --offline --target $t.rust --color never
    if ($LASTEXITCODE -ne 0) { throw "Rust build failed: $($t.abi)" }
    $out = Join-Path $PSScriptRoot ("jniLibs\" + $t.abi)
    New-Item -ItemType Directory -Force $out | Out-Null
    Copy-Item "target\$($t.rust)\release\libphantom_camera_core.so" $out -Force
    Get-Item (Join-Path $out 'libphantom_camera_core.so') | Select-Object FullName,Length
}
