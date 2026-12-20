# ============================================================
# Gatta Core PC Agent 开机自启脚本
# 1) 若端口未监听，启动服务（优先 pythonw + pc_agent.py，其次 pc_agent.exe）
# 2) 服务就绪后弹出监听地址窗口（show_pc_agent_endpoint.ps1）
# 3) 全程写入 logs\autostart.log 方便排查
# 用法：powershell -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File autostart_pc_agent.ps1
# ============================================================
param([int]$DelaySeconds = 8)

$ErrorActionPreference = 'SilentlyContinue'
$script:BaseDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$LogDir = Join-Path $script:BaseDir 'logs'
if (-not (Test-Path $LogDir)) { New-Item -ItemType Directory -Path $LogDir -Force | Out-Null }
$script:LogFile = Join-Path $LogDir 'autostart.log'

function Write-Log([string]$msg) {
    try {
        Add-Content -Path $script:LogFile -Value ('[{0}] {1}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $msg) -Encoding UTF8
    } catch {}
}

$Port = 8765
$Token = ''
try {
    $cfg = Get-Content (Join-Path $script:BaseDir 'pc_agent_config.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($cfg.port) { $Port = [int]$cfg.port }
    if ($cfg.token) { $Token = [string]$cfg.token }
} catch {}

function Test-ServicePort([int]$p) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $t = $client.BeginConnect('127.0.0.1', $p, $null, $null)
        if ($t.AsyncWaitHandle.WaitOne(500)) { $client.EndConnect($t); return $true }
        return $false
    } catch { return $false } finally { $client.Close() }
}

function Get-IPs {
    $ips = @()
    try {
        foreach ($ni in [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
            if ($ni.OperationalStatus -ne 'Up') { continue }
            if ($ni.NetworkInterfaceType -eq 'Loopback') { continue }
            foreach ($ua in $ni.GetIPProperties().UnicastAddresses) {
                if ($ua.Address.AddressFamily -eq 'InterNetwork') {
                    $ip = $ua.Address.IPAddressToString
                    if ($ip -notlike '127.*' -and $ip -notlike '169.254.*' -and $ips -notcontains $ip) { $ips += $ip }
                }
            }
        }
    } catch {}
    return $ips
}

Write-Log ('autostart 开始（DelaySeconds=' + $DelaySeconds + '）')
if ($DelaySeconds -gt 0) { Start-Sleep -Seconds $DelaySeconds }

if (Test-ServicePort $Port) {
    Write-Log ('服务已在运行（端口 ' + $Port + '），跳过启动')
} else {
    Write-Log ('端口 ' + $Port + ' 未监听，开始启动服务')
    $pyw = Join-Path $env:LOCALAPPDATA 'Programs\Python\Python312\pythonw.exe'
    $py  = Join-Path $script:BaseDir 'pc_agent.py'
    $exe = Join-Path $script:BaseDir 'pc_agent.exe'
    if ((Test-Path $py) -and (Test-Path $pyw)) {
        Start-Process -FilePath $pyw -ArgumentList ('"' + $py + '"') -WorkingDirectory $script:BaseDir
        Write-Log '已启动 pythonw pc_agent.py'
    } elseif (Test-Path $exe) {
        Start-Process -FilePath $exe -WorkingDirectory $script:BaseDir
        Write-Log '已启动 pc_agent.exe'
    } else {
        Write-Log '失败：找不到 pc_agent.py/pythonw 或 pc_agent.exe'
    }
    for ($i = 0; $i -lt 40; $i++) {
        Start-Sleep -Milliseconds 500
        if (Test-ServicePort $Port) { break }
    }
}

if (Test-ServicePort $Port) {
    Write-Log ('服务就绪：端口 ' + $Port + '，IP: ' + ((Get-IPs) -join ', '))
} else {
    Write-Log ('警告：等待 20 秒后端口 ' + $Port + ' 仍未监听')
}

$show = Join-Path $script:BaseDir 'show_pc_agent_endpoint.ps1'
if (Test-Path $show) {
    Start-Process -FilePath 'powershell.exe' -ArgumentList ('-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "' + $show + '"') -WorkingDirectory $script:BaseDir
    Write-Log '已拉起监听地址窗口'
} else {
    Write-Log '找不到 show_pc_agent_endpoint.ps1，未弹窗'
}
