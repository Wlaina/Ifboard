param(
    [switch]$AutoStart,
    [switch]$RemoveMsPinyin,
    [switch]$LanguageOnly,
    [string]$AppDir = (Split-Path $PSScriptRoot -Parent)
)

$ErrorActionPreference = "Continue"

$ifbTip = "0804:{60352C7F-29FB-5003-8B8D-8FDC8636120F}{0617581A-6457-5B0D-B170-78A2FB448C7F}"
$msTip = "0804:{81D4E9C9-1D3B-41BC-9E6C-4B40BF79E35E}{FA550B04-5AD7-411F-A5AC-CA038EC515D7}"
$engineDir = Join-Path $AppDir "engine"
# 装之前语言列表里有没有微软拼音：旧输入法卸载后系统可能自己把它加回来，靠这个还原
$pinyinMark = Join-Path $env:TEMP "ifboard-setup-no-mspinyin.txt"

function Test-MsPinyin { @(Get-WinUserLanguageList | ForEach-Object { $_.InputMethodTips }) -contains $msTip }

# 把 Ifboard 放进当前用户的语言列表；旧版带的小狼毫在原来的位置换成 Ifboard
function Add-IfboardToLanguages {
    & (Join-Path $engineDir "IfboardLanguageProfile.ps1") -Tip $ifbTip
    if ($LASTEXITCODE -ne 2) { return }
    # 电脑上还没有简体中文：加在最后，显示语言和原来的键盘都不变
    $langs = Get-WinUserLanguageList
    $zh = (New-WinUserLanguageList "zh-Hans-CN")[0]
    $zh.InputMethodTips.Clear()
    [void]$zh.InputMethodTips.Add($ifbTip)
    $langs.Add($zh)
    Set-WinUserLanguageList $langs -Force
}

# 从中文里移除微软拼音；只剩它一个输入法的语言不动，免得打不了字
function Remove-MsPinyin {
    $langs = Get-WinUserLanguageList
    $changed = $false
    foreach ($l in $langs) {
        if ($l.LanguageTag -notlike "zh*" -or $l.InputMethodTips.Count -le 1) { continue }
        if ($l.InputMethodTips -contains $msTip) {
            [void]$l.InputMethodTips.Remove($msTip)
            $changed = $true
        }
    }
    if ($changed) { Set-WinUserLanguageList $langs -Force }
}

# 第一步：趁旧输入法还在，先把语言列表换过来（安装程序确认换好以后才会卸载旧的）
if ($LanguageOnly) {
    Remove-Item $pinyinMark -Force -ErrorAction SilentlyContinue
    try {
        if (-not (Test-MsPinyin)) { Set-Content -Path $pinyinMark -Value "1" }
        Add-IfboardToLanguages
    }
    catch {
        Write-Warning "没能自动把 Ifboard 加进语言列表: $_"
        exit 1
    }
    exit 0
}

function Test-GrammarFileValid([string]$Path, [long]$ExpectedSize) {
    if (-not (Test-Path $Path)) { return $false }
    $fi = Get-Item $Path -ErrorAction SilentlyContinue
    if (-not $fi -or $fi.Length -ne $ExpectedSize -or $fi.Length -lt 1048576) { return $false }
    try {
        $fs = [System.IO.File]::OpenRead($Path)
        try {
            $buf = New-Object byte[] 14
            $n = $fs.Read($buf, 0, 14)
            return ($n -eq 14 -and [System.Text.Encoding]::ASCII.GetString($buf) -eq "Rime::Grammar/")
        }
        finally {
            $fs.Dispose()
        }
    }
    catch {
        return $false
    }
}

# 结束输入引擎（和旧版的小狼毫）并等它真正退出（Stop-Process 不等）
function Stop-Engine {
    $procs = @(Get-Process -Name "IfboardEngine", "IfboardDeployer", "WeaselServer", "WeaselDeployer" -ErrorAction SilentlyContinue)
    if ($procs.Count -eq 0) { return }
    $procs | Stop-Process -Force -ErrorAction SilentlyContinue
    $procs | Wait-Process -Timeout 10 -ErrorAction SilentlyContinue
}

# 复制单个文件。引擎被结束后，只要有窗口聚焦输入框，系统就会把它重新拉起，
# 它一启动就重新编译词典、长时间读着 *.dict.yaml；所以被占用时再结束一次、等它退出再试，最后仍失败就明确报出来
function Copy-WithRetry([string]$Path, [string]$Destination) {
    for ($i = 1; $i -le 10; $i++) {
        try {
            Copy-Item -Path $Path -Destination $Destination -Force -ErrorAction Stop
            return $true
        }
        catch [System.IO.IOException] {
            Stop-Engine
            Start-Sleep -Milliseconds 300
        }
    }
    Write-Warning "[Ifboard Setup] $Destination 一直被占用，没能更新（重启电脑后再装一次即可）"
    return $false
}

# 词典开头的 version（日期），没有就返回空
function Get-DictVersion([string]$Path) {
    # 用完必须立刻关掉：开着的话，下面覆盖这个文件时会被自己挡住
    $reader = [System.IO.File]::OpenText($Path)
    try {
        while ($null -ne ($line = $reader.ReadLine())) {
            if ($line -match '^version:\s*["'']?([^"''#\s]+)') { return $Matches[1] }
            if ($line -eq '...') { break }
        }
    }
    finally { $reader.Dispose() }
    return ""
}

$rimeUserDir = Join-Path $env:APPDATA "Rime"

# 自己装过小狼毫、把用户文件夹放在别处的人：Ifboard 固定用 %APPDATA%\Rime，把那边的词库和学到的词抄过来。
# 只抄这边没有的，原来的文件夹一个字不动；这边已经有学到的词就不抄
function Import-OldUserDir([string]$From, [string]$To) {
    if ([string]::IsNullOrWhiteSpace($From)) { return }
    $From = [Environment]::ExpandEnvironmentVariables($From).TrimEnd('\', '/')
    if (-not (Test-Path -LiteralPath $From -PathType Container)) { return }
    if ([System.IO.Path]::GetFullPath($From) -ieq [System.IO.Path]::GetFullPath($To)) { return }
    if (@(Get-ChildItem -LiteralPath $To -Directory -Filter "*.userdb" -ErrorAction SilentlyContinue).Count -gt 0) { return }
    New-Item -ItemType Directory -Path $To -Force | Out-Null
    foreach ($item in Get-ChildItem -LiteralPath $From -Force) {
        if ($item.Name -eq "build" -or (Test-Path -LiteralPath (Join-Path $To $item.Name))) { continue }
        Copy-Item -LiteralPath $item.FullName -Destination $To -Recurse -Force -ErrorAction Continue
    }
    Write-Host "[Ifboard Setup] 已从原来的用户文件夹抄来词库和设置"
}
$stageSrc = Join-Path $AppDir "defaults\rime-data"
# 这台电脑以前没用过 Ifboard：第一次打开控制中心时给个短引导。要在复制默认配置之前看
$weaselCustom = Join-Path $rimeUserDir "weasel.custom.yaml"
$firstInstall = -not (Test-Path (Join-Path $env:LOCALAPPDATA "Ifboard\settings.json")) -and
    -not ((Test-Path $weaselCustom) -and (Select-String -Path $weaselCustom -Pattern "Ifboard" -SimpleMatch -Quiet))
$preserveIfExists = @(
    "custom_phrase.txt",
    "custom_phrase_double.txt",
    "default.custom.yaml",
    "double_pinyin_flypy.custom.yaml",
    "rime_ice.custom.yaml",
    "weasel.custom.yaml",
    "wanxiang-lts-zh-hans.gram"
)

Write-Host "[Ifboard Setup] 同步公开版 Rime 词库与主题至 $rimeUserDir ..."
if (-not (Test-Path $rimeUserDir)) {
    New-Item -ItemType Directory -Path $rimeUserDir -Force | Out-Null
}

if (Test-Path $stageSrc) {
    # 停掉可能占用词库或 .gram 句柄的引擎进程，确保纯静默部署无冲突
    Stop-Engine
    Start-Sleep -Milliseconds 400
    Import-OldUserDir (Get-ItemProperty "HKCU:\Software\Rime\Weasel" -Name RimeUserDir -ErrorAction SilentlyContinue).RimeUserDir $rimeUserDir

    # 仅增量复制安装包内置的纯净词库，绝不删除或覆盖用户目录中已存在的个人配置与 wanxiang-lts-zh-hans.gram
    Get-ChildItem -Path $stageSrc -Force | ForEach-Object {
        $dest = Join-Path $rimeUserDir $_.Name
        if ($_.PSIsContainer) {
            New-Item -ItemType Directory -Path $dest -Force | Out-Null
            if ($_.Name -in @("cn_dicts", "en_dicts")) {
                # 用户在控制中心更新过词库时，比安装包里的新：不换回旧的
                Get-ChildItem -Path $_.FullName -File | ForEach-Object {
                    $target = Join-Path $dest $_.Name
                    if ((Test-Path $target) -and ((Get-Item $target).Length -gt 0)) {
                        $have = Get-DictVersion $target
                        $new = Get-DictVersion $_.FullName
                        if ($have -and $new -and ([string]::CompareOrdinal($have, $new) -gt 0)) {
                            Write-Host "保留较新的词库 $($_.Name) ($have)"
                            return
                        }
                    }
                    [void](Copy-WithRetry $_.FullName $target)
                }
            }
            else {
                Copy-Item -Path (Join-Path $_.FullName "*") -Destination $dest -Recurse -Force
            }
        }
        elseif ($_.Name -eq "rime_ice.dict.yaml" -and (Test-Path $dest) -and
                (Select-String -Path $dest -Pattern "^# Ifboard: wanxiang dictionary" -Quiet)) {
            # 用户选了万象词库：升级只更新备份的雾凇原文件，不把词库换回去
            Copy-Item -Path $_.FullName -Destination "$dest.ifb_orig" -Force
            Write-Host "保留万象词库"
        }
        elseif (($preserveIfExists -contains $_.Name) -and (Test-Path $dest) -and ((Get-Item $dest).Length -gt 0)) {
            Write-Host "保留现有 $($_.Name)"
        }
        elseif ($_.Name -eq "wanxiang-lts-zh-hans.gram" -and (Test-GrammarFileValid -Path $dest -ExpectedSize $_.Length)) {
            Write-Host "语法模型已存在且校验一致，跳过重复写入 ($($_.Length) bytes)"
        }
        else {
            Copy-Item -Path $_.FullName -Destination $dest -Force
        }
    }

    # 显式检查并日志确认已有用户的语法模型完整保留（安装包不再内置 .gram，升级绝不触碰）
    $existingGram = Join-Path $rimeUserDir "wanxiang-lts-zh-hans.gram"
    if (Test-Path $existingGram) {
        $gramLen = (Get-Item $existingGram -ErrorAction SilentlyContinue).Length
        Write-Host "[Ifboard Setup] 检测到已有语法模型，已完整保留 ($gramLen bytes)"
    }
}

# 全新电脑首次安装时初始化友好的设备标识，避免默认随机 UUID 造成多端云盘目录难辨识
$installYaml = Join-Path $rimeUserDir "installation.yaml"
if (-not (Test-Path $installYaml)) {
    $safeMachine = ($env:COMPUTERNAME -replace '[^a-zA-Z0-9_-]', '')
    if ([string]::IsNullOrWhiteSpace($safeMachine)) { $safeMachine = "Desktop" }
    $starterYaml = @"
distribution_code_name: Weasel
distribution_name: "Ifboard"
distribution_version: 1.7.6
installation_id: "PC-$safeMachine"
"@
    [System.IO.File]::WriteAllText($installYaml, $starterYaml, [System.Text.UTF8Encoding]::new($false))
}

# 非交互式部署（必须使用 ProcessStartInfo CreateProcess，避免 ShellExecute 触发弹窗挂起）
$deployer = Join-Path $engineDir "IfboardDeployer.exe"
$server = Join-Path $engineDir "IfboardEngine.exe"

# 先让控制中心把要补的配置补好，下面只编译一次；否则它第一次启动又会编译一遍，那段时间打不出中文
$control = Join-Path $AppDir "IfboardWin.exe"
if (Test-Path $control) {
    $prepareArgs = @("--prepare")
    if ($firstInstall) { $prepareArgs += "--first-install" }
    $p = Start-Process -FilePath $control -ArgumentList $prepareArgs -PassThru
    if ($p -and -not $p.WaitForExit(60000)) { try { $p.Kill() } catch {} }
}

if (Test-Path $deployer) {
    Write-Host "[Ifboard Setup] 正在部署输入引擎..."
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $deployer
    $psi.Arguments = "/deploy"
    $psi.WorkingDirectory = (Split-Path $deployer -Parent)
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true

    $proc = [System.Diagnostics.Process]::Start($psi)
    if ($proc) {
        # 词库更新后第一次部署要重新编译，旧电脑上可能要一两分钟
        $completed = $proc.WaitForExit(300000)
        if (-not $completed) {
            Write-Warning "[Ifboard Setup] 部署超过 5 分钟未退出，强制清理避免阻塞安装。"
            try { $proc.Kill() } catch {}
        }
        else {
            Write-Host "[Ifboard Setup] 部署完成，ExitCode=$($proc.ExitCode)"
        }
    }
}

if (Test-Path $server) {
    # 交给桌面去启动：安装包带管理员权限运行时，输入法服务也仍是普通权限
    Start-Process -FilePath (Join-Path $env:WINDIR "explorer.exe") -ArgumentList "`"$server`""
    Start-Sleep -Milliseconds 600
}

# 可选：开机自动在托盘跟随 Windows 主体色
if ($AutoStart) {
    $runKey = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Run"
    $exePath = Join-Path $AppDir "IfboardWin.exe"
    if (Test-Path $exePath) {
        # 绝不能对已有的注册表项用 New-Item -Force：会清空整个项，别的软件的开机启动就全没了
        if (-not (Test-Path $runKey)) { New-Item -Path $runKey | Out-Null }
        Set-ItemProperty -Path $runKey -Name "IfboardDesktopTray" -Value "`"$exePath`" --tray"
    }
}

# 收尾：确认 Ifboard 还在语言列表里；旧输入法卸载时系统自己加回来的微软拼音去掉；勾选了移除的也在这里做
try {
    if (@(Get-WinUserLanguageList | ForEach-Object { $_.InputMethodTips }) -notcontains $ifbTip) { Add-IfboardToLanguages }
    if ($RemoveMsPinyin -or (Test-Path $pinyinMark)) { Remove-MsPinyin }
}
catch {
    Write-Warning "整理语言列表时出现警告（不影响安装）: $_"
}
Remove-Item $pinyinMark -Force -ErrorAction SilentlyContinue
