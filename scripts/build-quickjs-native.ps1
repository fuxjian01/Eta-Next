<#
.SYNOPSIS
    从 QuickJS-NG 上游源码与本地 JNI 桥接源码编译 arm64-v8a 产物的构建脚本。
    libeta_quickjs.so 由 https://github.com/quickjs-ng/quickjs (commit 6ec23107805f2bec02cd06d70eceee037c6095b9)
    与 scripts/native/quickjs/eta_quickjs_jni.c 编译生成，便于遵循 GPL-3.0 复现构建。
#>
param(
    [string]$NdkPath = $env:ANDROID_NDK_HOME,
    [string]$QuickJsDir = (Join-Path (Split-Path -Parent $PSScriptRoot) '.analysis\quickjs-ng'),
    [string]$OutputDir = (Join-Path (Split-Path -Parent $PSScriptRoot) 'app\src\main\jniLibs\arm64-v8a')
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($NdkPath)) {
    throw '请通过 -NdkPath 参数或 ANDROID_NDK_HOME 环境变量指定 Android NDK 根目录'
}

$toolchainBin = Join-Path $NdkPath 'toolchains\llvm\prebuilt\windows-x86_64\bin'
$cc = Join-Path $toolchainBin 'aarch64-linux-android34-clang.cmd'
$strip = Join-Path $toolchainBin 'llvm-strip.exe'
$readelf = Join-Path $toolchainBin 'llvm-readelf.exe'

if (-not (Test-Path $cc)) {
    throw "未找到 NDK Clang 编译器: $cc"
}
if (-not (Test-Path $QuickJsDir)) {
    throw "未找到 QuickJS-NG 源码目录: $QuickJsDir"
}

$repoRoot = Split-Path -Parent $PSScriptRoot
$jniSource = Join-Path $PSScriptRoot 'native\quickjs\eta_quickjs_jni.c'
if (-not (Test-Path $jniSource)) {
    $jniSource = Join-Path $repoRoot 'scripts\native\quickjs\eta_quickjs_jni.c'
}

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$outSo = Join-Path $OutputDir 'libeta_quickjs.so'

$sources = @(
    (Join-Path $QuickJsDir 'quickjs.c'),
    (Join-Path $QuickJsDir 'dtoa.c'),
    (Join-Path $QuickJsDir 'libregexp.c'),
    (Join-Path $QuickJsDir 'libunicode.c'),
    $jniSource
)

$cflags = @(
    '-O2',
    '-fPIC',
    '-shared',
    '-std=gnu11',
    '-D_GNU_SOURCE',
    '-fvisibility=hidden',
    '-Wno-sign-compare',
    '-Wno-missing-field-initializers',
    '-Wno-unused-parameter',
    '-Wno-implicit-fallthrough',
    "-I$QuickJsDir",
    '-o', $outSo
)

Write-Host "正在编译 libeta_quickjs.so (arm64-v8a, API 34)..."
& $cc @cflags @sources -lm -llog
if ($LASTEXITCODE -ne 0) {
    throw "Clang 编译失败，退出码 $LASTEXITCODE"
}

Write-Host "正在 strip 调试符号..."
& $strip --strip-unneeded $outSo
if ($LASTEXITCODE -ne 0) {
    throw "llvm-strip 失败，退出码 $LASTEXITCODE"
}

$licenseSrc = Join-Path $QuickJsDir 'LICENSE'
$licenseDst = Join-Path $repoRoot 'app\src\main\assets\licenses\quickjs-ng-MIT.txt'
if (Test-Path $licenseSrc) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $licenseDst) | Out-Null
    Copy-Item -Path $licenseSrc -Destination $licenseDst -Force
}

$sizeBytes = (Get-Item $outSo).Length
Write-Host ("编译成功: {0} ({1:N0} bytes / {2:N2} KB)" -f $outSo, $sizeBytes, ($sizeBytes / 1024))
& $readelf -h $outSo | Select-String -Pattern 'Machine:|Class:'
& $readelf --dyn-syms -W $outSo | Select-String -Pattern 'Java_com_next_agent_apps_agent_plugin_js_QuickJsNativeBridge'

# nm/readelf 只能证明符号名存在, 不能证明 linker 能按 .gnu.hash 查到;
# 用校验脚本模拟 bionic 查找, 防止二进制改名后哈希未同步的问题复发。
$verifyScript = Join-Path $PSScriptRoot 'native\quickjs\verify_jni_symbols.py'
$python = Get-Command python -ErrorAction SilentlyContinue
if ($python -and (Test-Path $verifyScript)) {
    & $python.Source $verifyScript $outSo
    if ($LASTEXITCODE -ne 0) {
        throw 'JNI 符号 .gnu.hash 校验失败, 产物不可用'
    }
} else {
    Write-Warning '未找到 python, 跳过 JNI 符号 .gnu.hash 校验'
}
