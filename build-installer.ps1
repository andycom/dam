# DAM 素材管家 · 一键构建安装包
# 前提：JDK17(D:\java\jdk17)、Maven(D:\Tools\apache-maven-3.8.6)、Node/npm
# 产物：dist\DAM-Setup-0.1.0.exe（jpackage，per-user 安装免管理员）
param(
    [string]$Jdk = 'D:\java\jdk17',
    [string]$Maven = 'D:\Tools\apache-maven-3.8.6\bin\mvn.cmd',
    [switch]$SkipFrontend   # 跳过前端构建（前端没改时加速）
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

Write-Host '== [1/5] 前端构建 (Vue 3 + Vite) ==' -ForegroundColor Cyan
if (-not $SkipFrontend) {
    Push-Location "$root\frontend"
    if (-not (Test-Path node_modules)) { npm install --no-audit --no-fund }
    npm run build
    if ($LASTEXITCODE -ne 0) { throw '前端构建失败' }
    Pop-Location
    $static = "$root\src\main\resources\static"
    if (Test-Path $static) { Remove-Item -Recurse -Force $static }
    New-Item -ItemType Directory -Path $static -Force | Out-Null
    Copy-Item "$root\frontend\dist\*" $static -Recurse -Force
} else { Write-Host '  (跳过)' -ForegroundColor DarkGray }

Write-Host '== [2/5] 后端打包 (Spring Boot fat jar) ==' -ForegroundColor Cyan
$env:JAVA_HOME = $Jdk
& $Maven package -q -B -DskipTests
if ($LASTEXITCODE -ne 0) { throw 'Maven 打包失败' }
$jar = "$root\target\dam-server.jar"
if (-not (Test-Path $jar)) { throw 'jar 不存在' }
Copy-Item $jar "$root\build\dam-server.jar" -Force

Write-Host '== [3/5] 生成应用图标 ==' -ForegroundColor Cyan
Add-Type -AssemblyName System.Drawing
$icoPath = "$root\build\dam.ico"
$s = 256
$bmp = New-Object System.Drawing.Bitmap($s, $s)
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = 'AntiAlias'
$g.Clear([System.Drawing.Color]::Transparent)
$rect = [System.Drawing.Rectangle]::new(8, 8, ($s - 16), ($s - 16))
$brush = New-Object System.Drawing.Drawing2D.LinearGradientBrush($rect, [System.Drawing.Color]::FromArgb(47,124,246), [System.Drawing.Color]::FromArgb(90,160,255), [single]45)
$g.FillEllipse($brush, $rect)
$penW = [single]18
$pen = New-Object System.Drawing.Pen([System.Drawing.Color]::White, $penW)
$pen.EndCap = 'Round'; $pen.StartCap = 'Round'
$g.DrawLine($pen, 82, 96, 128, 142)
$g.DrawLine($pen, 128, 142, 174, 96)
$g.DrawLine($pen, 82, 96, 82, 132)
$g.Dispose()
$icon = [System.Drawing.Icon]::FromHandle($bmp.GetHicon())
$fs = [System.IO.File]::Create($icoPath)
$icon.Save($fs)
$fs.Close()
$icon.Dispose(); $bmp.Dispose()


Write-Host '== [4/5] jlink 裁剪运行时 ==' -ForegroundColor Cyan
$runtime = "$root\build\runtime"
if (Test-Path $runtime) { Remove-Item -Recurse -Force $runtime }
$modules = 'java.se,jdk.unsupported,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.localedata,jdk.zipfs,jdk.accessibility,jdk.security.auth,jdk.unsupported.desktop'
& "$Jdk\bin\jlink.exe" --add-modules $modules `
    --include-locales zh,en `
    --output $runtime --strip-debug --no-header-files --no-man-pages --compress 2
if ($LASTEXITCODE -ne 0) { throw 'jlink 失败' }

# jpackage 的 --input 目录会被整目录打入安装包，只放 jar
$appDir = "$root\build\app"
if (Test-Path $appDir) { Remove-Item -Recurse -Force $appDir }
New-Item -ItemType Directory -Path $appDir -Force | Out-Null
Copy-Item "$root\target\dam-server.jar" "$appDir\dam-server.jar" -Force

Write-Host '== [5/5] jpackage 生成安装包 ==' -ForegroundColor Cyan
# exe 安装器需要 WiX 工具（candle/light），用项目内便携版
if (Test-Path "$root\build\wix\candle.exe") {
    $env:Path = "$root\build\wix;$env:Path"
} else {
    throw '缺少 WiX（build\wix\candle.exe）：请下载 wix314-binaries.zip 解压到 build\wix'
}
if (-not (Test-Path "$root\dist")) { New-Item -ItemType Directory -Path "$root\dist" -Force | Out-Null }
& "$Jdk\bin\jpackage.exe" `
    --type exe `
    --input $appDir `
    --main-jar dam-server.jar `
    --main-class com.dam.DamApplication `
    --runtime-image $runtime `
    --name DAM `
    --app-version 0.1.0 `
    --vendor 'DAM Prototype' `
    --icon $icoPath `
    --win-per-user-install `
    --win-dir-chooser `
    --win-shortcut --win-menu `
    --win-menu-group 'DAM' `
    --java-options '-Djava.awt.headless=false' `
    --java-options '-Dfile.encoding=UTF-8' `
    --dest "$root\dist"
if ($LASTEXITCODE -ne 0) { throw 'jpackage 失败' }

Write-Host ''
Write-Host '构建完成：' -ForegroundColor Green
Get-ChildItem "$root\dist\*.exe" | ForEach-Object { Write-Host ("  {0}  ({1:N1} MB)" -f $_.FullName, ($_.Length/1MB)) -ForegroundColor Yellow }
Write-Host '安装：双击 exe（per-user，不需管理员）；首次运行 SmartScreen 提示时选择"仍要运行"。' -ForegroundColor Gray
