# ============================================================
# Gatta Core PC Agent - 监听地址窗口
# 用途：把本机所有局域网 IP 对应的 http://IP:端口 地址直观列出来，
#       热点/换网后 IP 变了也能一眼看到该在手机里填哪个地址。
# 打开方式：双击 show_pc_agent_endpoint.bat，或自启时由
#           autostart_pc_agent.ps1 / pc_agent.py 自动弹出。
# ============================================================
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

$ErrorActionPreference = 'SilentlyContinue'
$script:BaseDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$script:ConfigFile = Join-Path $script:BaseDir 'pc_agent_config.json'
$script:Port = 8765
$script:Token = ''

# 单实例：同一会话只允许开一个地址窗口
try {
    $script:Mutex = New-Object System.Threading.Mutex($false, 'Local\GattaCorePCAgentEndpointWindow')
    if (-not $script:Mutex.WaitOne(0)) { exit 0 }
} catch {}

function Read-Config {
    try {
        $cfg = Get-Content $script:ConfigFile -Raw -Encoding UTF8 | ConvertFrom-Json
        if ($cfg.port) { $script:Port = [int]$cfg.port }
        if ($cfg.token) { $script:Token = [string]$cfg.token }
    } catch {}
}

function Get-LocalIPv4 {
    $items = @()
    try {
        foreach ($ni in [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
            if ($ni.OperationalStatus -ne 'Up') { continue }
            if ($ni.NetworkInterfaceType -eq 'Loopback') { continue }
            foreach ($ua in $ni.GetIPProperties().UnicastAddresses) {
                if ($ua.Address.AddressFamily -eq 'InterNetwork') {
                    $ip = $ua.Address.IPAddressToString
                    if ($ip -notlike '127.*' -and $ip -notlike '169.254.*') { $items += $ip }
                }
            }
        }
    } catch {}
    if (-not $items -or $items.Count -eq 0) {
        try {
            $s = New-Object System.Net.Sockets.Socket ([System.Net.Sockets.AddressFamily]::InterNetwork), ([System.Net.Sockets.SocketType]::Dgram), ([System.Net.Sockets.ProtocolType]::Udp)
            $s.Connect('8.8.8.8', 80)
            $items += $s.LocalEndPoint.Address.IPAddressToString
            $s.Close()
        } catch {}
    }
    $items = @($items | Select-Object -Unique)
    # 排序：家用/热点常见的私有网段优先（192.168.x → 10.x → 172.16-31.x），其余排后面
    $private = @(); $rest = @()
    foreach ($ip in $items) {
        if ($ip -like '192.168.*' -or $ip -like '10.*' -or $ip -match '^172\.(1[6-9]|2\d|3[01])\.') { $private += $ip }
        else { $rest += $ip }
    }
    return @($private + $rest)
}

function Test-Service {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $task = $client.BeginConnect('127.0.0.1', $script:Port, $null, $null)
        if ($task.AsyncWaitHandle.WaitOne(400)) { $client.EndConnect($task); return $true }
        return $false
    } catch { return $false } finally { $client.Close() }
}

function Copy-Text([string]$text) {
    try {
        [System.Windows.Forms.Clipboard]::SetText($text)
        return $true
    } catch { return $false }
}

Read-Config

# ---------------- 窗口 ----------------
$form = New-Object System.Windows.Forms.Form
$form.Text = 'Gatta Core PC Agent 监听地址'
$form.Width = 500
$form.Height = 360
$form.MinimumSize = New-Object System.Drawing.Size(500, 360)
$form.FormBorderStyle = 'FixedSingle'
$form.MaximizeBox = $false
$form.TopMost = $true
$form.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 9)
$form.BackColor = [System.Drawing.Color]::FromArgb(249, 249, 251)
$area = [System.Windows.Forms.Screen]::PrimaryScreen.WorkingArea
$form.StartPosition = 'Manual'
$form.Location = New-Object System.Drawing.Point(($area.Right - 524), ($area.Top + 24))

$lblStatus = New-Object System.Windows.Forms.Label
$lblStatus.AutoSize = $false
$lblStatus.Size = New-Object System.Drawing.Size(456, 26)
$lblStatus.Location = New-Object System.Drawing.Point(16, 12)
$lblStatus.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 10.5, [System.Drawing.FontStyle]::Bold)
$lblStatus.Text = '● 正在检查服务状态…'
$form.Controls.Add($lblStatus)

$lblHint = New-Object System.Windows.Forms.Label
$lblHint.AutoSize = $false
$lblHint.Size = New-Object System.Drawing.Size(456, 20)
$lblHint.Location = New-Object System.Drawing.Point(16, 40)
$lblHint.ForeColor = [System.Drawing.Color]::FromArgb(96, 96, 105)
$lblHint.Text = '手机端：设置 → 电脑端控制 → 电脑端地址，填下面任意一条：'
$form.Controls.Add($lblHint)

$panelAddr = New-Object System.Windows.Forms.FlowLayoutPanel
$panelAddr.Location = New-Object System.Drawing.Point(16, 64)
$panelAddr.Size = New-Object System.Drawing.Size(456, 128)
$panelAddr.FlowDirection = 'TopDown'
$panelAddr.WrapContents = $false
$panelAddr.AutoScroll = $true
$panelAddr.BackColor = [System.Drawing.Color]::White
$panelAddr.BorderStyle = 'FixedSingle'
$form.Controls.Add($panelAddr)

# 令牌区
$lblToken = New-Object System.Windows.Forms.Label
$lblToken.Location = New-Object System.Drawing.Point(16, 202)
$lblToken.Size = New-Object System.Drawing.Size(70, 24)
$lblToken.Text = '访问令牌：'
$form.Controls.Add($lblToken)

$txtToken = New-Object System.Windows.Forms.TextBox
$txtToken.Location = New-Object System.Drawing.Point(88, 200)
$txtToken.Size = New-Object System.Drawing.Size(272, 24)
$txtToken.ReadOnly = $true
$txtToken.UseSystemPasswordChar = $true
$txtToken.BackColor = [System.Drawing.Color]::White
$form.Controls.Add($txtToken)

$btnCopyToken = New-Object System.Windows.Forms.Button
$btnCopyToken.Location = New-Object System.Drawing.Point(366, 198)
$btnCopyToken.Size = New-Object System.Drawing.Size(54, 27)
$btnCopyToken.Text = '复制'
$form.Controls.Add($btnCopyToken)

$btnShowToken = New-Object System.Windows.Forms.Button
$btnShowToken.Location = New-Object System.Drawing.Point(424, 198)
$btnShowToken.Size = New-Object System.Drawing.Size(48, 27)
$btnShowToken.Text = '显示'
$form.Controls.Add($btnShowToken)

# 底部按钮
$btnCopyPrimary = New-Object System.Windows.Forms.Button
$btnCopyPrimary.Location = New-Object System.Drawing.Point(16, 240)
$btnCopyPrimary.Size = New-Object System.Drawing.Size(150, 32)
$btnCopyPrimary.Text = '复制首选地址'
$btnCopyPrimary.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 9.5, [System.Drawing.FontStyle]::Bold)
$form.Controls.Add($btnCopyPrimary)

$btnRefresh = New-Object System.Windows.Forms.Button
$btnRefresh.Location = New-Object System.Drawing.Point(174, 240)
$btnRefresh.Size = New-Object System.Drawing.Size(90, 32)
$btnRefresh.Text = '刷新'
$form.Controls.Add($btnRefresh)

$chkTop = New-Object System.Windows.Forms.CheckBox
$chkTop.Location = New-Object System.Drawing.Point(280, 245)
$chkTop.Size = New-Object System.Drawing.Size(110, 24)
$chkTop.Text = '窗口置顶'
$chkTop.Checked = $true
$form.Controls.Add($chkTop)

$btnClose = New-Object System.Windows.Forms.Button
$btnClose.Location = New-Object System.Drawing.Point(396, 240)
$btnClose.Size = New-Object System.Drawing.Size(76, 32)
$btnClose.Text = '关闭'
$form.Controls.Add($btnClose)

$lblFile = New-Object System.Windows.Forms.Label
$lblFile.Location = New-Object System.Drawing.Point(16, 278)
$lblFile.Size = New-Object System.Drawing.Size(456, 20)
$lblFile.ForeColor = [System.Drawing.Color]::FromArgb(150, 150, 155)
$lblFile.Text = ''
$form.Controls.Add($lblFile)

# ---------------- 逻辑 ----------------
$script:LastKey = ''

function Update-Status {
    $up = Test-Service
    if ($up) {
        $lblStatus.ForeColor = [System.Drawing.Color]::FromArgb(22, 140, 60)
        $lblStatus.Text = '● 服务运行中（端口 ' + $script:Port + '）'
    } else {
        $lblStatus.ForeColor = [System.Drawing.Color]::FromArgb(200, 40, 40)
        $lblStatus.Text = '● 服务未运行（端口 ' + $script:Port + ' 没有监听）'
    }
}

function Update-Rows([switch]$Force) {
    $ips = Get-LocalIPv4
    $key = ($ips -join '|') + '#' + $script:Port
    if (-not $Force -and $key -eq $script:LastKey) { return }
    $script:LastKey = $key
    $panelAddr.SuspendLayout()
    $panelAddr.Controls.Clear()
    if (-not $ips -or $ips.Count -eq 0) {
        $none = New-Object System.Windows.Forms.Label
        $none.AutoSize = $true
        $none.Text = '（没检测到局域网 IP，请检查网络连接）'
        $none.ForeColor = [System.Drawing.Color]::FromArgb(150, 150, 155)
        $none.Margin = New-Object System.Windows.Forms.Padding(8, 8, 0, 0)
        $panelAddr.Controls.Add($none)
    }
    $idx = 0
    foreach ($ip in $ips) {
        $url = 'http://' + $ip + ':' + $script:Port
        $row = New-Object System.Windows.Forms.Panel
        $row.Size = New-Object System.Drawing.Size(428, 34)
        $row.Margin = New-Object System.Windows.Forms.Padding(4, 2, 4, 2)
        $lbl = New-Object System.Windows.Forms.Label
        $lbl.AutoSize = $false
        $lbl.Size = New-Object System.Drawing.Size(340, 34)
        $lbl.TextAlign = 'MiddleLeft'
        $lbl.Font = New-Object System.Drawing.Font('Consolas', 10.5, [System.Drawing.FontStyle]::Bold)
        $lbl.Text = $url
        if ($idx -eq 0) { $lbl.ForeColor = [System.Drawing.Color]::FromArgb(20, 90, 200) }
        $btn = New-Object System.Windows.Forms.Button
        $btn.Size = New-Object System.Drawing.Size(80, 27)
        $btn.Location = New-Object System.Drawing.Point(344, 3)
        $btn.Text = '复制'
        $btn.Tag = $url
        $btn.Add_Click({
            param($sender, $e)
            if (Copy-Text ([string]$sender.Tag)) {
                $sender.Text = '已复制'
                $sender.Enabled = $false
                $script:btnToReset = $sender
                $t = New-Object System.Windows.Forms.Timer
                $t.Interval = 1200
                $t.Tag = $sender
                $t.Add_Tick({
                    $this.Stop()
                    $b = $this.Tag
                    $b.Text = '复制'
                    $b.Enabled = $true
                })
                $t.Start()
            }
        })
        $row.Controls.Add($lbl)
        $row.Controls.Add($btn)
        $panelAddr.Controls.Add($row)
        $idx++
    }
    $panelAddr.ResumeLayout()
}

function Update-Token {
    $txtToken.Text = $script:Token
    $lblFile.Text = '配置文件：' + $script:ConfigFile
}

$btnRefresh.Add_Click({
    Read-Config
    Update-Status
    Update-Rows -Force
    Update-Token
})
$btnCopyPrimary.Add_Click({
    $ips = Get-LocalIPv4
    $text = 'http://' + $ips[0] + ':' + $script:Port
    if (Copy-Text $text) { $btnCopyPrimary.Text = '已复制：' + $text } else { $btnCopyPrimary.Text = '复制失败' }
})
$btnCopyToken.Add_Click({
    if (Copy-Text $script:Token) { $btnCopyToken.Text = '已复制' }
})
$btnShowToken.Add_Click({
    if ($txtToken.UseSystemPasswordChar) { $txtToken.UseSystemPasswordChar = $false; $btnShowToken.Text = '隐藏' }
    else { $txtToken.UseSystemPasswordChar = $true; $btnShowToken.Text = '显示' }
})
$chkTop.Add_CheckedChanged({ $form.TopMost = $chkTop.Checked })
$btnClose.Add_Click({ $form.Close() })

$timer = New-Object System.Windows.Forms.Timer
$timer.Interval = 3000
$timer.Add_Tick({
    Update-Status
    Update-Rows
})
$form.Add_Shown({
    Read-Config
    Update-Status
    Update-Rows -Force
    Update-Token
    $timer.Start()
    $form.Activate()
})
$form.Add_FormClosed({ $timer.Stop() })

[void]$form.ShowDialog()
