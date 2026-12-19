<#
  在 Windows 上零预装环境自动准备构建依赖并打包生成独立安装程序 EXE：
  输出：.\dist\GattaCore-PCAgent-Setup.exe
#>

param(
    [string]$OutName = "GattaCore-PCAgent-Setup"
)

$ErrorActionPreference = "Stop"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Here

$CacheDir = Join-Path $Here ".build_cache"
$UvExe = Join-Path $CacheDir "uv.exe"
New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null

function Get-Uv {
    if (Get-Command uv -ErrorAction SilentlyContinue) {
        return (Get-Command uv).Source
    }
    if (-not (Test-Path $UvExe)) {
        Write-Host "[1/3] 下载便携构建工具 uv.exe ..."
        $url = "https://github.com/astral-sh/uv/releases/latest/download/uv-x86_64-pc-windows-msvc.zip"
        $zipPath = Join-Path $CacheDir "uv.zip"
        Invoke-WebRequest -Uri $url -OutFile $zipPath -UseBasicParsing
        Expand-Archive -Path $zipPath -DestinationPath $CacheDir -Force
        $found = Get-ChildItem -Path $CacheDir -Filter "uv.exe" -Recurse | Select-Object -First 1
        if ($found -and $found.FullName -ne $UvExe) {
            Copy-Item $found.FullName $UvExe -Force
        }
    }
    return $UvExe
}

$uv = Get-Uv
$SvcDist = Join-Path $CacheDir "svc_dist"
$SvcWork = Join-Path $CacheDir "svc_build"
New-Item -ItemType Directory -Force -Path $SvcDist | Out-Null

Write-Host "[2/4] 把服务本体打包成独立 exe（免 Python 运行）..."
& $uv run --python 3.12 --with pyinstaller pyinstaller `
    --noconfirm `
    --onefile `
    --console `
    --name pc_agent `
    --distpath $SvcDist `
    --workpath $SvcWork `
    --specpath $SvcWork `
    pc_agent.py

$SvcExe = Join-Path $SvcDist "pc_agent.exe"
if (-not (Test-Path $SvcExe)) { throw "pc_agent.exe 未生成，无法继续打包安装向导" }

Write-Host "[3/4] 打包安装向导（内嵌 pc_agent.exe）..."
& $uv run --python 3.12 --with pyinstaller pyinstaller `
    --noconfirm `
    --onefile `
    --windowed `
    --name $OutName `
    --add-data "$SvcExe;." `
    --add-data "pc_agent.py;." `
    --add-data "act_layer.py;." `
    --add-data "pty_layer.py;." `
    installer_wizard.py

Write-Host "[4/4] 打包完成！安装程序位于: $(Join-Path $Here "dist\$OutName.exe")"
