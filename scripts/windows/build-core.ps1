# 构建共享媒体库核心 dvplayer_media.dll（Windows）。
#
# 要点：
#  - 用 rustup 的 stable-x86_64-pc-windows-gnu 工具链，默认装到 D:\dvplayer\tools
#    （可用环境变量 DVPLAYER_TOOLS 指到别的盘，例如 C:\dvplayer\tools）；
#  - PATH 里不要放任何 gcc，否则 rustc 会选 gcc 当 linker 并且找不到 mingw 的库；
#    Rust 1.82+ 的 windows-gnu 自带 rust-lld + self-contained 的 mingw 库。
#  - 但 rustc 生成 raw-dylib 的 import library 时要 dlltool；Rust 自带的
#    self-contained\dlltool.exe（GNU 版）会调用 as.exe 而失败，所以替换成
#    llvm-mingw 的 llvm-dlltool.exe。
#  - 部分依赖的 build script 要编 C（如 reqwest zstd 特性带的 zstd-sys），
#    cc-rs 默认在 PATH 里找 gcc——本脚本 PATH 里故意没有 gcc（见上），所以
#    用 CC 环境变量把 cc-rs 指到 llvm-mingw 的 gcc；该目录不进 PATH，
#    rustc 的链接器选择（rust-lld + self-contained mingw 库）不受影响。
#    编完 C 的归档工具（ar/ranlib）同理，用 AR/RANLIB 指到 llvm-mingw。
#
# 一次性准备（见 docs/BUILD-WINDOWS.md）：
#   rustup-init2.exe -y --profile minimal --default-toolchain stable-x86_64-pc-windows-gnu
#   替换 <toolchain>\lib\rustlib\x86_64-pc-windows-gnu\bin\self-contained\dlltool.exe
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\windows\build-core.ps1
$ErrorActionPreference = 'Stop'

# 工具根目录默认 D:\dvplayer\tools；换机器时用 DVPLAYER_TOOLS 覆盖
# （例如 C:\dvplayer\tools），不需要改脚本。
$tools = if ($env:DVPLAYER_TOOLS) { $env:DVPLAYER_TOOLS } else { 'D:\dvplayer\tools' }
$cargoHome = Join-Path $tools 'cargo'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$core = Join-Path $repo 'core'

$env:CARGO_HOME = $cargoHome
$env:RUSTUP_HOME = Join-Path $tools 'rust'

# dlltool：新增依赖（如 native-tls → schannel → windows-sys）触发重编时，
# rustc 要调用它生成 raw-dylib 的 import library。
#
# 用独立目录 <tools>\dlltool：里面是 llvm-dlltool.exe（改名 dlltool.exe）
# 和它的运行时 dll。**不能**把 llvm-mingw\bin 整个放进 PATH——那里有 gcc.exe，
# rustc 会改用它当 linker，然后找不到 -lgcc。见 docs/BUILD-WINDOWS.md §2。
$dlltool = Join-Path $tools 'dlltool'
$env:PATH = "$cargoHome\bin;$dlltool;$env:SystemRoot\System32;$env:SystemRoot"

# 需要编 C 的依赖（如 reqwest zstd 特性带的 zstd-sys）：cc-rs 默认在 PATH 里
# 找 gcc，而上面的 PATH 故意没有 gcc（rustc 会改用 PATH 里的 gcc 当链接器）。
# 用 CC 环境变量把 cc-rs 指到 llvm-mingw 的 gcc（clang 的 gcc 驱动模式，单
# 二进制、能真编 C）；它不进 PATH，rustc 的链接器选择（rust-lld +
# self-contained mingw 库）不受影响。注意工具链 self-contained 里那个
# x86_64-w64-mingw32-gcc.exe 只能当链接器（见其目录里的 GCC-WARNING.txt），
# 编不了 C，不能拿它当 CC。
$mingwGcc = Join-Path $tools 'llvm-mingw\bin\x86_64-w64-mingw32-gcc.exe'
$mingwAr = Join-Path $tools 'llvm-mingw\bin\x86_64-w64-mingw32-ar.exe'
$mingwRanlib = Join-Path $tools 'llvm-mingw\bin\x86_64-w64-mingw32-ranlib.exe'
if (Test-Path $mingwGcc) {
    # cc-rs 依次找 CC_<target>（带连字符）、CC_<target 下划线形>、CC。
    $env:CC = $mingwGcc
    $env:CC_x86_64_pc_windows_gnu = $mingwGcc
    Set-Item -Path 'Env:CC_x86_64-pc-windows-gnu' -Value $mingwGcc
} else {
    Write-Warning '未找到 llvm-mingw 的 gcc：需要编 C 的依赖（如 zstd-sys）可能编译失败'
}

# 编完 C 还要归档成 .a（zstd-sys 等）：cc-rs 用 AR/RANLIB 找归档工具，
# 同样不在 PATH 里（PATH 没有 ar），所以也用环境变量指到 llvm-mingw 的
# ar/ranlib。查找顺序与 CC 相同：AR_<target>、AR_<target 下划线形>、
# HOST_AR、AR（RANLIB 同理）。
if (Test-Path $mingwAr) {
    $env:AR = $mingwAr
    $env:AR_x86_64_pc_windows_gnu = $mingwAr
    Set-Item -Path 'Env:AR_x86_64-pc-windows-gnu' -Value $mingwAr
    # cargo 带 --target 时会设 TARGET，cc-rs 会按 HOST_/TARGET_ 前缀找；
    # 两种都设上，无论命中哪个都是同一个工具。
    $env:HOST_AR = $mingwAr
    $env:TARGET_AR = $mingwAr
} else {
    Write-Warning '未找到 llvm-mingw 的 ar：需要归档 .a 的依赖可能编译失败'
}
if (Test-Path $mingwRanlib) {
    $env:RANLIB = $mingwRanlib
    $env:RANLIB_x86_64_pc_windows_gnu = $mingwRanlib
    Set-Item -Path 'Env:RANLIB_x86_64-pc-windows-gnu' -Value $mingwRanlib
    $env:HOST_RANLIB = $mingwRanlib
    $env:TARGET_RANLIB = $mingwRanlib
} else {
    Write-Warning '未找到 llvm-mingw 的 ranlib：需要 ranlib 的依赖可能编译失败'
}

& "$cargoHome\bin\cargo.exe" build --manifest-path (Join-Path $core 'Cargo.toml') `
    -p dvplayer-media --release --target x86_64-pc-windows-gnu | Out-Host
if ($LASTEXITCODE -ne 0) { throw "build failed: cargo exit $LASTEXITCODE" }

$dll = Join-Path $core 'target\x86_64-pc-windows-gnu\release\dvplayer_media.dll'
if (-not (Test-Path $dll)) { throw "build failed: $dll not found" }
"built: $dll"
