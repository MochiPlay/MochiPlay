Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()

$repoRoot = Split-Path -Parent $PSScriptRoot
$defaultKeystore = Join-Path $repoRoot "releases-key.jks"
$propsFile = Join-Path $repoRoot "keystore.properties"

function Find-Keytool {
    $cmd = Get-Command keytool -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    if ($env:JAVA_HOME) {
        $candidate = Join-Path $env:JAVA_HOME "bin\keytool.exe"
        if (Test-Path $candidate) { return $candidate }
    }
    return $null
}

function New-RandomPassword([int]$length = 24) {
    $chars = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!@#$%^&*-_"
    $bytes = New-Object byte[] $length
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return -join ($bytes | ForEach-Object { $chars[$_ % $chars.Length] })
}

function Read-ExistingProps {
    $map = @{}
    if (Test-Path $propsFile) {
        Get-Content $propsFile -Encoding UTF8 | ForEach-Object {
            if ($_ -match '^\s*([^#=\s]+)\s*=\s*(.*)\s*$') {
                $map[$matches[1]] = $matches[2]
            }
        }
    }
    return $map
}

function ConvertTo-PropValue([string]$value) {
    return $value.Replace('\', '\\').Replace(':', '\:').Replace('=', '\=')
}

$existing = Read-ExistingProps
$keytool = Find-Keytool

$form = New-Object System.Windows.Forms.Form
$form.Text = "MochiPlay Android 签名工具 (releases-key.jks)"
$form.Size = New-Object System.Drawing.Size(640, 650)
$form.StartPosition = "CenterScreen"
$form.FormBorderStyle = "FixedDialog"
$form.MaximizeBox = $false
$form.Font = New-Object System.Drawing.Font("Microsoft YaHei UI", 9)

$y = 14
function Add-LabelRow([string]$text, [int]$top, [int]$width = 140) {
    $lbl = New-Object System.Windows.Forms.Label
    $lbl.Text = $text
    $lbl.Location = New-Object System.Drawing.Point(16, ($top + 4))
    $lbl.Size = New-Object System.Drawing.Size($width, 22)
    $form.Controls.Add($lbl)
    return $lbl
}

function Add-TextBox([string]$text, [int]$left, [int]$top, [int]$width, [bool]$password = $false) {
    $tb = New-Object System.Windows.Forms.TextBox
    $tb.Text = $text
    $tb.Location = New-Object System.Drawing.Point($left, $top)
    $tb.Size = New-Object System.Drawing.Size($width, 24)
    if ($password) { $tb.UseSystemPasswordChar = $true }
    $form.Controls.Add($tb)
    return $tb
}

# Keystore path
Add-LabelRow "Keystore 路径：" $y | Out-Null
$tbPath = Add-TextBox $defaultKeystore 155 $y 375
$btnBrowse = New-Object System.Windows.Forms.Button
$btnBrowse.Text = "浏览..."
$btnBrowse.Location = New-Object System.Drawing.Point(536, ($y - 1))
$btnBrowse.Size = New-Object System.Drawing.Size(76, 26)
$btnBrowse.Add_Click({
    $dlg = New-Object System.Windows.Forms.SaveFileDialog
    $dlg.Filter = "Keystore (*.jks;*.keystore)|*.jks;*.keystore|All files (*.*)|*.*"
    $dlg.FileName = [System.IO.Path]::GetFileName($tbPath.Text)
    $dlg.InitialDirectory = [System.IO.Path]::GetDirectoryName($tbPath.Text)
    if ($dlg.ShowDialog() -eq "OK") { $tbPath.Text = $dlg.FileName }
})
$form.Controls.Add($btnBrowse)
$y += 34

# Alias
Add-LabelRow "密钥别名 (Alias)：" $y | Out-Null
$defaultAlias = if ($existing.ContainsKey("keyAlias")) { $existing["keyAlias"] } else { "mochiplay" }
$tbAlias = Add-TextBox $defaultAlias 155 $y 457
$y += 34

# Store password
Add-LabelRow "库密码 (Store)：" $y | Out-Null
$tbStorePwd = Add-TextBox "" 155 $y 280 $true
$btnGenPwd = New-Object System.Windows.Forms.Button
$btnGenPwd.Text = "随机强密码"
$btnGenPwd.Location = New-Object System.Drawing.Point(441, ($y - 1))
$btnGenPwd.Size = New-Object System.Drawing.Size(92, 26)
$btnGenPwd.Add_Click({
    $p = New-RandomPassword 24
    $tbStorePwd.Text = $p
    if ($chkSamePwd.Checked) { $tbKeyPwd.Text = $p }
})
$form.Controls.Add($btnGenPwd)
$chkShowPwd = New-Object System.Windows.Forms.CheckBox
$chkShowPwd.Text = "显示"
$chkShowPwd.Location = New-Object System.Drawing.Point(542, ($y + 2))
$chkShowPwd.Size = New-Object System.Drawing.Size(65, 22)
$chkShowPwd.Add_CheckedChanged({
    $hide = -not $chkShowPwd.Checked
    $tbStorePwd.UseSystemPasswordChar = $hide
    $tbKeyPwd.UseSystemPasswordChar = $hide
})
$form.Controls.Add($chkShowPwd)
$y += 34

# Key password
Add-LabelRow "密钥密码 (Key)：" $y | Out-Null
$tbKeyPwd = Add-TextBox "" 155 $y 280 $true
$tbKeyPwd.Enabled = $false
$chkSamePwd = New-Object System.Windows.Forms.CheckBox
$chkSamePwd.Text = "与库密码相同"
$chkSamePwd.Checked = $true
$chkSamePwd.Location = New-Object System.Drawing.Point(441, ($y + 2))
$chkSamePwd.Size = New-Object System.Drawing.Size(160, 22)
$chkSamePwd.Add_CheckedChanged({
    $tbKeyPwd.Enabled = -not $chkSamePwd.Checked
    if ($chkSamePwd.Checked) { $tbKeyPwd.Text = $tbStorePwd.Text }
})
$tbStorePwd.Add_TextChanged({
    if ($chkSamePwd.Checked) { $tbKeyPwd.Text = $tbStorePwd.Text }
})
$form.Controls.Add($chkSamePwd)
$y += 34

# Validity & Keysize & Storetype
Add-LabelRow "有效期 (年)：" $y | Out-Null
$tbValidity = Add-TextBox "25" 155 $y 80
$lblBits = New-Object System.Windows.Forms.Label
$lblBits.Text = "RSA 位数："
$lblBits.Location = New-Object System.Drawing.Point(252, ($y + 4))
$lblBits.Size = New-Object System.Drawing.Size(72, 22)
$form.Controls.Add($lblBits)
$cbBits = New-Object System.Windows.Forms.ComboBox
$cbBits.DropDownStyle = "DropDownList"
[void]$cbBits.Items.AddRange(@("4096", "2048"))
$cbBits.SelectedIndex = 0
$cbBits.Location = New-Object System.Drawing.Point(325, $y)
$cbBits.Size = New-Object System.Drawing.Size(80, 24)
$form.Controls.Add($cbBits)

$lblType = New-Object System.Windows.Forms.Label
$lblType.Text = "格式："
$lblType.Location = New-Object System.Drawing.Point(425, ($y + 4))
$lblType.Size = New-Object System.Drawing.Size(45, 22)
$form.Controls.Add($lblType)
$cbType = New-Object System.Windows.Forms.ComboBox
$cbType.DropDownStyle = "DropDownList"
[void]$cbType.Items.AddRange(@("PKCS12", "JKS"))
$cbType.SelectedIndex = 0
$cbType.Location = New-Object System.Drawing.Point(472, $y)
$cbType.Size = New-Object System.Drawing.Size(140, 24)
$form.Controls.Add($cbType)
$y += 38

# DN GroupBox
$gbDn = New-Object System.Windows.Forms.GroupBox
$gbDn.Text = "证书信息 (Distinguished Name)"
$gbDn.Location = New-Object System.Drawing.Point(16, $y)
$gbDn.Size = New-Object System.Drawing.Size(596, 128)
$form.Controls.Add($gbDn)

function Add-DnField([string]$label, [string]$defaultVal, [int]$x, [int]$top, [int]$lw, [int]$tw) {
    $l = New-Object System.Windows.Forms.Label
    $l.Text = $label
    $l.Location = New-Object System.Drawing.Point($x, ($top + 4))
    $l.Size = New-Object System.Drawing.Size($lw, 22)
    $gbDn.Controls.Add($l)
    $t = New-Object System.Windows.Forms.TextBox
    $t.Text = $defaultVal
    $t.Location = New-Object System.Drawing.Point(($x + $lw), $top)
    $t.Size = New-Object System.Drawing.Size($tw, 24)
    $gbDn.Controls.Add($t)
    return $t
}

$tbCN = Add-DnField "姓名/应用 (CN):" "MochiPlay" 12 24 115 160
$tbOU = Add-DnField "部门 (OU):" "Release" 305 24 85 190
$tbO  = Add-DnField "组织 (O):" "MochiPlay" 12 58 115 160
$tbL  = Add-DnField "城市 (L):" "" 305 58 85 190
$tbST = Add-DnField "省份 (ST):" "" 12 92 115 160
$tbC  = Add-DnField "国家代码 (C):" "CN" 305 92 85 190
$y += 138

# Options
$chkWriteProps = New-Object System.Windows.Forms.CheckBox
$chkWriteProps.Text = "同时写入 keystore.properties 到仓库根目录（已在 .gitignore 中忽略）"
$chkWriteProps.Checked = $true
$chkWriteProps.Location = New-Object System.Drawing.Point(16, $y)
$chkWriteProps.Size = New-Object System.Drawing.Size(596, 24)
$form.Controls.Add($chkWriteProps)
$y += 30

# Action buttons
$btnCreate = New-Object System.Windows.Forms.Button
$btnCreate.Text = "生成 releases-key.jks"
$btnCreate.Location = New-Object System.Drawing.Point(16, $y)
$btnCreate.Size = New-Object System.Drawing.Size(175, 34)
$btnCreate.BackColor = [System.Drawing.Color]::FromArgb(37, 99, 235)
$btnCreate.ForeColor = [System.Drawing.Color]::White
$btnCreate.FlatStyle = "Flat"
$form.Controls.Add($btnCreate)

$btnCopyB64 = New-Object System.Windows.Forms.Button
$btnCopyB64.Text = "复制 Base64 (GitHub Secret)"
$btnCopyB64.Location = New-Object System.Drawing.Point(199, $y)
$btnCopyB64.Size = New-Object System.Drawing.Size(205, 34)
$btnCopyB64.Enabled = (Test-Path $defaultKeystore)
$form.Controls.Add($btnCopyB64)

$btnCopyAllSecrets = New-Object System.Windows.Forms.Button
$btnCopyAllSecrets.Text = "复制 Secrets 摘要"
$btnCopyAllSecrets.Location = New-Object System.Drawing.Point(412, $y)
$btnCopyAllSecrets.Size = New-Object System.Drawing.Size(116, 34)
$btnCopyAllSecrets.Enabled = (Test-Path $propsFile)
$form.Controls.Add($btnCopyAllSecrets)

$btnOpenDir = New-Object System.Windows.Forms.Button
$btnOpenDir.Text = "打开目录"
$btnOpenDir.Location = New-Object System.Drawing.Point(536, $y)
$btnOpenDir.Size = New-Object System.Drawing.Size(76, 34)
$btnOpenDir.Add_Click({
    $dir = [System.IO.Path]::GetDirectoryName($tbPath.Text)
    if (Test-Path $dir) { Start-Process explorer.exe $dir }
})
$form.Controls.Add($btnOpenDir)
$y += 44

# Output box
$tbOut = New-Object System.Windows.Forms.TextBox
$tbOut.Multiline = $true
$tbOut.ReadOnly = $true
$tbOut.ScrollBars = "Vertical"
$tbOut.Font = New-Object System.Drawing.Font("Consolas", 8.5)
$tbOut.Location = New-Object System.Drawing.Point(16, $y)
$tbOut.Size = New-Object System.Drawing.Size(596, 175)
$form.Controls.Add($tbOut)

function Append-Log([string]$msg) {
    $tbOut.AppendText($msg + "`r`n")
}

function Show-KeyInfo([string]$ksPath, [string]$storePwd, [string]$alias) {
    if (-not $keytool -or -not (Test-Path $ksPath)) { return }
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $keytool
    $psi.Arguments = "-list -v -keystore `"$ksPath`" -alias `"$alias`" -storepass `"$storePwd`""
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $p = [System.Diagnostics.Process]::Start($psi)
    $out = $p.StandardOutput.ReadToEnd()
    $err = $p.StandardError.ReadToEnd()
    $p.WaitForExit()
    if ($p.ExitCode -eq 0) {
        $lines = $out -split "`r?`n" | Where-Object {
            $_ -match 'Owner:|Issuer:|Valid from:|SHA1:|SHA256:|Signature algorithm|Key algorithm'
        }
        Append-Log "----- 证书信息 -----"
        $lines | ForEach-Object { Append-Log $_.Trim() }
    } elseif ($err) {
        Append-Log $err.Trim()
    }
}

if (-not $keytool) {
    Append-Log "未找到 keytool，请确认 JDK 已安装并加入 PATH 或设置 JAVA_HOME。"
    $btnCreate.Enabled = $false
} else {
    Append-Log "keytool: $keytool"
    if (Test-Path $defaultKeystore) {
        Append-Log "检测到已有签名文件: $defaultKeystore"
        Append-Log "可直接点击“复制 Base64”用于 GitHub Secrets，或填写新密码后重新生成覆盖。"
        if ($existing.ContainsKey("storePassword") -and $existing.ContainsKey("keyAlias")) {
            Show-KeyInfo $defaultKeystore $existing["storePassword"] $existing["keyAlias"]
        }
    } else {
        Append-Log "尚未生成 releases-key.jks，请填写密码并点击“生成 releases-key.jks”。"
    }
}

$btnCopyB64.Add_Click({
    $ksPath = $tbPath.Text.Trim()
    if (-not (Test-Path $ksPath)) {
        [System.Windows.Forms.MessageBox]::Show("找不到签名文件: $ksPath", "提示", "OK", "Warning") | Out-Null
        return
    }
    $b64 = [Convert]::ToBase64String([System.IO.File]::ReadAllBytes($ksPath))
    [System.Windows.Forms.Clipboard]::SetText($b64)
    Append-Log "已复制 ANDROID_KEYSTORE_BASE64 到剪贴板（长度 $($b64.Length) 字符）。"
})

$btnCopyAllSecrets.Add_Click({
    $props = Read-ExistingProps
    $sPwd = if ($tbStorePwd.Text) { $tbStorePwd.Text } else { $props["storePassword"] }
    $kPwd = if ($tbKeyPwd.Text) { $tbKeyPwd.Text } else { $props["keyPassword"] }
    $alias = if ($tbAlias.Text.Trim()) { $tbAlias.Text.Trim() } else { $props["keyAlias"] }
    $summary = @(
        "ANDROID_KEYSTORE_PASSWORD=$sPwd"
        "ANDROID_KEY_ALIAS=$alias"
        "ANDROID_KEY_PASSWORD=$kPwd"
    ) -join "`r`n"
    [System.Windows.Forms.Clipboard]::SetText($summary)
    Append-Log "已复制 ANDROID_KEYSTORE_PASSWORD / ANDROID_KEY_ALIAS / ANDROID_KEY_PASSWORD 到剪贴板。"
})

$btnCreate.Add_Click({
    $ksPath = $tbPath.Text.Trim()
    $alias = $tbAlias.Text.Trim()
    $storePwd = $tbStorePwd.Text
    $keyPwd = if ($chkSamePwd.Checked) { $storePwd } else { $tbKeyPwd.Text }
    $validity = 0
    if (-not [int]::TryParse($tbValidity.Text.Trim(), [ref]$validity) -or $validity -lt 1) {
        [System.Windows.Forms.MessageBox]::Show("有效期必须是大于等于 1 的整数（年）。", "参数错误", "OK", "Warning") | Out-Null
        return
    }
    if ([string]::IsNullOrWhiteSpace($alias)) {
        [System.Windows.Forms.MessageBox]::Show("请输入密钥别名 (Alias)。", "参数错误", "OK", "Warning") | Out-Null
        return
    }
    if ($storePwd.Length -lt 6 -or $keyPwd.Length -lt 6) {
        [System.Windows.Forms.MessageBox]::Show("密码长度至少为 6 个字符。", "参数错误", "OK", "Warning") | Out-Null
        return
    }
    if (Test-Path $ksPath) {
        $ans = [System.Windows.Forms.MessageBox]::Show(
            "文件已存在：`n$ksPath`n`n确定要覆盖它吗？覆盖后旧签名将无法用于更新已安装应用。",
            "确认覆盖",
            "YesNo",
            "Warning"
        )
        if ($ans -ne "Yes") { return }
        Remove-Item -Force $ksPath
    }

    $dnParts = @()
    foreach ($pair in @(
        @("CN", $tbCN.Text.Trim()),
        @("OU", $tbOU.Text.Trim()),
        @("O",  $tbO.Text.Trim()),
        @("L",  $tbL.Text.Trim()),
        @("ST", $tbST.Text.Trim()),
        @("C",  $tbC.Text.Trim())
    )) {
        if ($pair[1]) {
            $escaped = $pair[1].Replace('\', '\\').Replace(',', '\,')
            $dnParts += "$($pair[0])=$escaped"
        }
    }
    $dname = $dnParts -join ", "
    $days = $validity * 365
    $bits = $cbBits.SelectedItem.ToString()
    $storeType = $cbType.SelectedItem.ToString()

    $dir = [System.IO.Path]::GetDirectoryName($ksPath)
    if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }

    $args = @(
        "-genkeypair", "-v",
        "-keystore", $ksPath,
        "-storetype", $storeType,
        "-alias", $alias,
        "-keyalg", "RSA",
        "-keysize", $bits,
        "-validity", $days.ToString(),
        "-storepass", $storePwd,
        "-keypass", $keyPwd,
        "-dname", $dname
    )

    $tbOut.Clear()
    Append-Log "正在生成签名文件..."
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $keytool
    $psi.Arguments = ($args | ForEach-Object {
        if ($_ -match '[\s"]') { '"' + $_.Replace('"', '\"') + '"' } else { $_ }
    }) -join ' '
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true

    $proc = [System.Diagnostics.Process]::Start($psi)
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()

    if ($proc.ExitCode -ne 0) {
        Append-Log "生成失败 (exit $($proc.ExitCode)):"
        if ($stderr) { Append-Log $stderr.Trim() }
        if ($stdout) { Append-Log $stdout.Trim() }
        return
    }

    Append-Log "生成成功: $ksPath"
    if ($chkWriteProps.Checked) {
        $relPath = if ($ksPath.StartsWith($repoRoot, [System.StringComparison]::OrdinalIgnoreCase)) {
            $ksPath.Substring($repoRoot.Length).TrimStart('\', '/').Replace('\', '/')
        } else {
            $ksPath.Replace('\', '/')
        }
        $lines = @(
            "# Local Android release signing config (gitignored, do not commit)"
            "storeFile=$(ConvertTo-PropValue $relPath)"
            "storePassword=$(ConvertTo-PropValue $storePwd)"
            "keyAlias=$(ConvertTo-PropValue $alias)"
            "keyPassword=$(ConvertTo-PropValue $keyPwd)"
        )
        [System.IO.File]::WriteAllLines($propsFile, $lines, (New-Object System.Text.UTF8Encoding($false)))
        Append-Log "已写入: $propsFile"
    }

    $btnCopyB64.Enabled = $true
    $btnCopyAllSecrets.Enabled = (Test-Path $propsFile)
    Show-KeyInfo $ksPath $storePwd $alias
    [System.Windows.Forms.MessageBox]::Show("签名文件已生成：`n$ksPath`n`n请务必妥善备份此文件与密码！", "完成", "OK", "Information") | Out-Null
})

[void]$form.ShowDialog()
