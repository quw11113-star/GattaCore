<#
  在 Windows 上零预装环境自动准备构建依赖并打包生成独立安装程序 EXE：
  默认输出：.\build\pc-agent-dist\GattaCore-PCAgent-Setup.exe（不污染 APK assets）
#>

param(
    [string]$OutName = "GattaCore-PCAgent-Setup",
    [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Here

if (-not $OutDir) {
    $RepoRoot = (Resolve-Path (Join-Path $Here "..\..\..\..\..")).Path
    $OutDir = Join-Path $RepoRoot "build\pc-agent-dist"
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$CacheDir = Join-Path $env:TEMP "gatta-pc-agent-build-cache"
$UvExe = Join-Path $CacheDir "uv.exe"
New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null

function Get-Uv {
    if (Get-Command uv -ErrorAction SilentlyContinue) {
        return (Get-Command uv).Source
    }
    if (Test-Path $UvExe) { return $UvExe }
    Write-Host "[1/4] 下载便携构建工具 uv.exe ..."
    $url = "https://github.com/astral-sh/uv/releases/latest/download/uv-x86_64-pc-windows-msvc.zip"
    $zipPath = Join-Path $CacheDir "uv.zip"
    try {
        Invoke-WebRequest -Uri $url -OutFile $zipPath -UseBasicParsing
        Expand-Archive -Path $zipPath -DestinationPath $CacheDir -Force
        $found = Get-ChildItem -Path $CacheDir -Filter "uv.exe" -Recurse | Select-Object -First 1
        if ($found -and $found.FullName -ne $UvExe) {
            Copy-Item $found.FullName $UvExe -Force
        }
        return $UvExe
    } catch {
        Write-Host "[1/4] uv 获取失败（$($_.Exception.Message)），改用本机 Python + PyInstaller"
        return $null
    }
}

$uv = Get-Uv
$Py = $null
if (-not $uv) {
    $Py = (Get-Command python -ErrorAction SilentlyContinue).Source
    if (-not $Py) { $Py = (Get-Command py -ErrorAction SilentlyContinue).Source }
    if (-not $Py) { throw "既没有 uv 也没有 Python，无法打包" }
    & $Py -c "import PyInstaller" 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "本机 Python 缺少 PyInstaller，请先执行：`"$Py`" -m pip install -i https://mirrors.tuna.tsinghua.edu.cn/pypi/web/simple pyinstaller"
    }
    Write-Host "[1/4] 使用本机 Python: $Py"
}
$SvcDist = Join-Path $CacheDir "svc_dist"
$SvcWork = Join-Path $CacheDir "svc_build"
$WizWork = Join-Path $CacheDir "wiz_build"
New-Item -ItemType Directory -Force -Path $SvcDist | Out-Null
New-Item -ItemType Directory -Force -Path $WizWork | Out-Null

Write-Host "[2/4] 把服务本体打包成独立 exe（免 Python 运行）..."
$svcArgs = @(
    '--noconfirm', '--onefile', '--console', '--name', 'pc_agent',
    '--distpath', $SvcDist, '--workpath', $SvcWork, '--specpath', $SvcWork,
    'pc_agent.py'
)
if ($uv) {
    & $uv run --python 3.12 --with pyinstaller pyinstaller @svcArgs
} else {
    & $Py -m PyInstaller @svcArgs
}
if ($LASTEXITCODE -ne 0) { throw "pc_agent.exe 打包失败 (exit=$LASTEXITCODE)" }

$SvcExe = Join-Path $SvcDist "pc_agent.exe"
if (-not (Test-Path $SvcExe)) { throw "pc_agent.exe 未生成，无法继续打包安装向导" }

Write-Host "[3/4] 打包安装 / 覆盖升级向导（内嵌 pc_agent.exe）..."
$wizArgs = @(
    '--noconfirm', '--onefile', '--windowed', '--name', $OutName,
    '--distpath', $OutDir, '--workpath', $WizWork, '--specpath', $WizWork,
    '--add-data', "$SvcExe;.",
    '--add-data', "$(Join-Path $Here 'pc_agent.py');.",
    '--add-data', "$(Join-Path $Here 'act_layer.py');.",
    '--add-data', "$(Join-Path $Here 'pty_layer.py');.",
    '--add-data', "$(Join-Path $Here 'autostart_pc_agent.ps1');.",
    '--add-data', "$(Join-Path $Here 'show_pc_agent_endpoint.ps1');.",
    '--add-data', "$(Join-Path $Here 'show_pc_agent_endpoint.bat');.",
    '--add-data', "$(Join-Path $Here 'README.txt');.",
    'installer_wizard.py'
)
if ($uv) {
    & $uv run --python 3.12 --with pyinstaller pyinstaller @wizArgs
} else {
    & $Py -m PyInstaller @wizArgs
}
if ($LASTEXITCODE -ne 0) { throw "$OutName.exe 打包失败 (exit=$LASTEXITCODE)" }

Write-Host "[4/4] 打包完成！安装程序位于: $(Join-Path $OutDir "$OutName.exe")"
