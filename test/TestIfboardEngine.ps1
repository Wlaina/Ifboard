param(
  [Parameter(Mandatory = $true)][string]$Engine,
  [Parameter(Mandatory = $true)][string]$TestBin,
  [Parameter(Mandatory = $true)][string]$OldWeasel
)
# 会装软件、改语言列表，只能在一次性的 GitHub Actions 机器上跑
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true') { throw 'Run this test only on a disposable GitHub Actions runner.' }

$clsid = '{60352C7F-29FB-5003-8B8D-8FDC8636120F}'
$tip = '0804:' + $clsid + '{0617581A-6457-5B0D-B170-78A2FB448C7F}'
$tipWeasel = '0804:{A3F4CDED-B1E9-41EE-9CA6-7B4D0DE6CB0A}{3D02CAB6-2B8E-4781-BA20-1C9267529467}'
$tipPinyin = '0804:{81D4E9C9-1D3B-41BC-9E6C-4B40BF79E35E}{FA550B04-5AD7-411F-A5AC-CA038EC515D7}'
$root = 'C:\Program Files\Ifboard\engine'

function Assert([bool]$ok, [string]$message) {
  if (-not $ok) { throw $message }
  Write-Output ('OK  ' + $message)
}
function Run([string]$path, [string]$arguments, [int]$seconds = 90) {
  Write-Output ('> ' + $path + ' ' + $arguments)
  $p = [Diagnostics.Process]::Start($path, $arguments)
  if (-not $p.WaitForExit($seconds * 1000)) { $p.Kill(); throw 'Timed out.' }
  if ($p.ExitCode) { throw ('Exit code ' + $p.ExitCode) }
}
function Get-Tips { @((Get-WinUserLanguageList) | Where-Object LanguageTag -like 'zh*' | ForEach-Object { $_.InputMethodTips }) }
function Type-Keys([string]$keys) {
  $out = $keys | & "$TestBin\TestWeaselIPC.exe" /console 2>&1 | Out-String
  return $out
}

[Console]::OutputEncoding = [Text.Encoding]::UTF8
$OutputEncoding = [Text.Encoding]::ASCII

# 1. 先造出「旧版 Ifboard」的样子：官方小狼毫 0.17.4 + 微软拼音
$list = New-WinUserLanguageList 'zh-Hans-CN'
Set-WinUserLanguageList $list -Force
Run $OldWeasel '/S' 180
Write-Output ('after installing the old Weasel: ' + ((Get-Tips) -join ' , '))
Get-ChildItem 'HKLM:\SOFTWARE\Microsoft\CTF\TIP' | ForEach-Object { '  TIP ' + $_.PSChildName }
Get-ChildItem 'HKLM:\SOFTWARE\Microsoft\CTF\TIP\{A3F4CDED-B1E9-41EE-9CA6-7B4D0DE6CB0A}\LanguageProfile' -Recurse -ErrorAction SilentlyContinue | ForEach-Object { '  ' + $_.Name }
Get-Process WeaselServer -ErrorAction SilentlyContinue | ForEach-Object { '  running ' + $_.Path }
$list = Get-WinUserLanguageList
$list | ForEach-Object { '  ' + $_.LanguageTag }
$list[0].InputMethodTips.Clear()
foreach ($t in $tipWeasel, $tipPinyin) { [void]$list[0].InputMethodTips.Add($t) }
Set-WinUserLanguageList $list -Force
# 服务器版 Windows 可能会调整顺序或丢掉没装的输入法，所以以实际结果为准
$old = @(Get-Tips)
Write-Output ('language list: ' + ($old -join ' , '))
Assert ($old -icontains $tipWeasel) 'the old Weasel layout is in place'
$expected = @($old | ForEach-Object { if ($_ -ieq $tipWeasel) { $tip } else { $_ } })

# 2. 装上新引擎，旧小狼毫还在（安装包随后才会卸载它）
New-Item -ItemType Directory $root -Force | Out-Null
Copy-Item "$Engine\*" $root -Recurse -Force
Run "$root\IfboardEngineSetup.exe" '/s'
Write-Output ('language list: ' + ((Get-Tips) -join ' , '))
Assert ((Get-Tips) -join ',' -ieq ($expected -join ',')) 'Ifboard took the place of Weasel in the language list'
Assert (Test-Path "$env:WINDIR\System32\ifboardtsf.dll") '64-bit DLL installed'
Assert (Test-Path "$env:WINDIR\SysWOW64\ifboardtsf.dll") '32-bit DLL installed'
foreach ($k in 'HKLM:\SOFTWARE\Classes\CLSID', 'HKLM:\SOFTWARE\Classes\WOW6432Node\CLSID') {
  Assert (Test-Path -LiteralPath "$k\$clsid") "registered under $k"
}
$name = (Get-ItemProperty -LiteralPath "HKLM:\SOFTWARE\Microsoft\CTF\TIP\$clsid\LanguageProfile\0x00000804\{0617581A-6457-5B0D-B170-78A2FB448C7F}").Description
Assert ($name -eq 'Ifboard') "the input method is called Ifboard (got: $name)"
Assert (Test-Path 'HKLM:\SOFTWARE\WOW6432Node\Rime\Weasel') 'the old Weasel registration was left alone'

# 3. 新旧引擎的管道互不相干；停掉旧的，用新的打字
Get-Process WeaselServer -ErrorAction SilentlyContinue | Stop-Process -Force
Start-Process "$root\IfboardEngine.exe"
$typed = ''
for ($i = 0; $i -lt 60 -and $typed -notmatch '你好'; $i++) {
  Start-Sleep -Seconds 2
  $typed = Type-Keys 'nihao'
}
Write-Output $typed
Assert ($typed -match '你好') 'typing nihao offers 你好'
Assert (@(Get-Process IfboardEngine).Count -eq 1) 'exactly one engine is running'
Run "$root\IfboardDeployer.exe" '/deploy' 180
Assert ((Type-Keys 'zhongguo') -match '中[国國]') 'typing still works after a deployment'

# 4. 再启动一次等于「重启输入法」
$before = (Get-Process IfboardEngine).Id
Start-Process "$root\IfboardEngine.exe"
Start-Sleep -Seconds 5
$after = @(Get-Process IfboardEngine)
Assert ($after.Count -eq 1 -and $after[0].Id -ne $before) 'starting it again restarts the engine'
Assert ((Type-Keys 'nihao') -match '你好') 'typing works after a restart'

# 5. 卸载
Run "$root\IfboardEngine.exe" '/q'
Start-Sleep -Seconds 2
Assert (-not (Get-Process IfboardEngine -ErrorAction SilentlyContinue)) 'the engine quits on request'
Run "$root\IfboardEngineSetup.exe" '/u'
Assert ((Get-Tips) -inotcontains $tip) 'uninstall removed Ifboard from the language list'
Write-Output ('language list: ' + ((Get-Tips) -join ' , '))
Assert (@(Get-Tips).Count -ge 1) 'Chinese still has an input method after uninstalling'
if ($old -icontains $tipPinyin) { Assert ((Get-Tips) -icontains $tipPinyin) 'uninstall kept Microsoft Pinyin' }
Assert (-not (Test-Path -LiteralPath "HKLM:\SOFTWARE\Microsoft\CTF\TIP\$clsid")) 'uninstall removed the text service'
Assert (-not (Test-Path 'HKLM:\SOFTWARE\WOW6432Node\Ifboard\Engine')) 'uninstall removed the registry key'
Assert (Test-Path 'HKLM:\SOFTWARE\WOW6432Node\Rime\Weasel') 'uninstall left the old Weasel registration alone'
Write-Output 'All engine tests passed.'
