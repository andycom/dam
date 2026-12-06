# DAM 素材管家 · 一键构建 Tauri 安装包
# 架构：Tauri 外壳(WebView2 原生窗口) + 内嵌 jlink 精简运行时 + Spring Boot jar 后台进程
# 前提：JDK17、Maven、Node/npm、Rust(MSVC 工具链)、VS Build Tools、Windows SDK
# 产物：dist\DAM-<version>-x64-setup.exe（NSIS，per-user 安装，免管理员）
#
# 用法：
#   .\build-tauri.ps1                  # 完整构建
#   .\build-tauri.ps1 -SkipFrontend    # 前端没改时跳过前端构建
#   .\build-tauri.ps1 -SkipBackend     # 后端没改时跳过 Maven/jlink（仅重打外壳）
param(
    [string]$Jdk = 'D:\java\jdk17',
    [string]$Maven = 'D:\Tools\apache-maven-3.8.6\bin\mvn.cmd',
    [string]$RustRoot = 'D:\rust',
    [switch]$SkipFrontend,
    [switch]$SkipBackend
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

# PowerShell 5.1 下 $ErrorActionPreference='Stop' 会把原生程序写 stderr 当成终止错误。
# Tauri CLI / npm / Maven 都会往 stderr 打进度信息，故原生调用统一走此包装，
# 成败仍由调用方检查 $LASTEXITCODE 判定。
function Invoke-Native([scriptblock]$Block) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { & $Block } finally { $ErrorActionPreference = $prev }
}

# ---- Rust 环境（本机 Rust 装在 D:\rust，不在 PATH，必须显式设置）----
$env:RUSTUP_HOME = Join-Path $RustRoot '.rustup'
$env:CARGO_HOME  = Join-Path $RustRoot '.cargo'
$env:Path        = (Join-Path $RustRoot '.cargo\bin') + ';' + $env:Path
if (-not (Get-Command cargo -ErrorAction SilentlyContinue)) {
    throw "找不到 cargo：请确认 Rust 安装位置（当前 RustRoot=$RustRoot）"
}

# ---- 读取版本号（与 tauri.conf.json 保持一致）----
$conf = Get-Content "$root\src-tauri\tauri.conf.json" -Raw -Encoding UTF8 | ConvertFrom-Json
$version = $conf.version

Write-Host "== [0/6] 环境检查 ==" -ForegroundColor Cyan
Write-Host ("  cargo : " + (cargo --version))
Write-Host ("  node  : " + (node --version))
# 构建产物被运行中的实例占用会导致 makensis 报 os error 32，先清理本工程 target 下的实例
Get-CimInstance Win32_Process -Filter "Name='dam-shell.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.ExecutablePath -like "$root\src-tauri\target*" } |
    ForEach-Object {
        Write-Host "  关闭占用构建产物的实例 pid=$($_.ProcessId)" -ForegroundColor DarkYellow
        Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue
    }
Start-Sleep -Seconds 2

Write-Host "== [1/6] 前端构建 (Vue 3 + Vite) ==" -ForegroundColor Cyan
if (-not $SkipFrontend) {
    Push-Location "$root\frontend"
    if (-not (Test-Path node_modules)) { Invoke-Native { npm install --no-audit --no-fund } }
    Invoke-Native { npm run build }
    if ($LASTEXITCODE -ne 0) { Pop-Location; throw '前端构建失败' }
    Pop-Location
    # 前端产物交给 Spring Boot 作为静态资源提供（窗口直连 http://127.0.0.1:<port>/）
    $static = "$root\src\main\resources\static"
    if (Test-Path $static) { Remove-Item -Recurse -Force $static }
    New-Item -ItemType Directory -Path $static -Force | Out-Null
    Copy-Item "$root\frontend\dist\*" $static -Recurse -Force
} else { Write-Host '  (跳过)' -ForegroundColor DarkGray }

Write-Host "== [2/6] 后端打包 (Spring Boot fat jar) ==" -ForegroundColor Cyan
if (-not $SkipBackend) {
    $env:JAVA_HOME = $Jdk
    Invoke-Native { & $Maven package -q -B -DskipTests }
    if ($LASTEXITCODE -ne 0) { throw 'Maven 打包失败' }
    if (-not (Test-Path "$root\target\dam-server.jar")) { throw 'target\dam-server.jar 不存在' }
} else { Write-Host '  (跳过)' -ForegroundColor DarkGray }

Write-Host "== [3/6] jlink 裁剪运行时 ==" -ForegroundColor Cyan
$runtime = "$root\build\runtime"
if (-not $SkipBackend) {
    if (Test-Path $runtime) { Remove-Item -Recurse -Force $runtime }
    $modules = 'java.se,jdk.unsupported,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.localedata,jdk.zipfs,jdk.accessibility,jdk.security.auth,jdk.unsupported.desktop'
    $jlinkArgs = @('--add-modules', $modules, '--include-locales', 'zh,en',
        '--output', $runtime, '--strip-debug', '--no-header-files', '--no-man-pages', '--compress', '2')
    Invoke-Native { & "$Jdk\bin\jlink.exe" @jlinkArgs }
    if ($LASTEXITCODE -ne 0) { throw 'jlink 失败' }
} else { Write-Host '  (跳过)' -ForegroundColor DarkGray }
if (-not (Test-Path "$runtime\bin\java.exe")) { throw "缺少运行时：$runtime\bin\java.exe" }

Write-Host "== [4/6] 暂存 Tauri 资源 (runtime + jar) ==" -ForegroundColor Cyan
# 资源必须放在 src-tauri\resources 内，tauri.conf.json 的 resources:["resources/"] 才能正确打包
$res = "$root\src-tauri\resources"
if (Test-Path $res) { Remove-Item -Recurse -Force $res }
New-Item -ItemType Directory -Path "$res\app" -Force | Out-Null
Copy-Item $runtime "$res\runtime" -Recurse -Force
Copy-Item "$root\target\dam-server.jar" "$res\app\dam-server.jar" -Force
Write-Host ("  资源文件数：" + (Get-ChildItem $res -Recurse -File | Measure-Object).Count)

Write-Host "== [5/6] Tauri 构建 (NSIS 安装包) ==" -ForegroundColor Cyan
# 关键：必须在工程根目录调用 CLI，在 frontend 下调用会报 "not a Tauri project"
$cli = "$root\frontend\node_modules\@tauri-apps\cli\tauri.js"
if (-not (Test-Path $cli)) { throw "缺少 Tauri CLI：$cli（先在 frontend 执行 npm install）" }
Invoke-Native { node $cli build }
if ($LASTEXITCODE -ne 0) { throw 'Tauri 构建失败' }

Write-Host "== [6/6] 复制产物到 dist ==" -ForegroundColor Cyan
$bundle = "$root\src-tauri\target\release\bundle\nsis\DAM_${version}_x64-setup.exe"
if (-not (Test-Path $bundle)) { throw "找不到安装包：$bundle" }
if (-not (Test-Path "$root\dist")) { New-Item -ItemType Directory -Path "$root\dist" -Force | Out-Null }
$out = "$root\dist\DAM-$version-x64-setup.exe"
Copy-Item $bundle $out -Force

Write-Host ''
Write-Host '构建完成：' -ForegroundColor Green
Write-Host ("  {0}  ({1:N1} MB)" -f $out, ((Get-Item $out).Length / 1MB)) -ForegroundColor Yellow
Write-Host ''
Write-Host '安装说明：' -ForegroundColor Gray
Write-Host '  · 双击安装，per-user 模式，不需要管理员权限'
Write-Host '  · 未做代码签名，SmartScreen 提示时选择"更多信息"→"仍要运行"'
Write-Host '  · 默认安装到 %LOCALAPPDATA%\DAM，与旧 jpackage 版同路径；'
Write-Host '    若装过旧版请先在"设置→应用"里卸载旧 DAM，避免文件混用'
Write-Host '  · 后端日志：%LOCALAPPDATA%\DAM\logs\backend-tauri.log（UTF-8）'