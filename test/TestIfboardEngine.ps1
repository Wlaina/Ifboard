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
  # 引擎还在启动时会往 stderr 写「连不上」，那不算脚本出错
  $ErrorActionPreference = 'Continue'
  return $keys | & "$TestBin\TestWeaselIPC.exe" /console 2>&1 | Out-String
}

[Console]::OutputEncoding = [Text.Encoding]::UTF8
$OutputEncoding = [Text.Encoding]::ASCII

# 1. 先造出「旧版 Ifboard」的样子：官方小狼毫 0.17.4 + 微软拼音
$list = New-WinUserLanguageList 'zh-Hans-CN'
Set-WinUserLanguageList $list -Force
Run $OldWeasel '/S' 180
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
Get-Process Ifboard* | ForEach-Object { '  running ' + $_.Path }
Assert ($typed -match '你好') 'typing nihao offers 你好'
Assert (@(Get-Process IfboardEngine).Count -eq 1) 'exactly one engine is running'
Run "$root\IfboardDeployer.exe" '/deploy' 180
Assert ((Type-Keys 'zhongguo') -match '中[国國]') 'typing still works after a deployment'

# 3b. 横排候选：按「下」展开成网格，再用上下左右选
function Get-Grid([string]$keys) {
  # 每按一个键回一次：页码、每行几个（0 = 没展开）、高亮第几个
  @([regex]::Matches((Type-Keys $keys), 'ctx\.cand=\d+ serialization::archive \d+ 0 0 (\d+) (\d+) (\d+) ') |
    ForEach-Object { $_.Groups[1].Value + ',' + $_.Groups[2].Value + ',' + $_.Groups[3].Value })
}
Set-Content "$env:APPDATA\Rime\weasel.custom.yaml" "patch:`n  style/horizontal: true`n" -Encoding ASCII
Run "$root\IfboardDeployer.exe" '/deploy' 180
$up = [string][char]1; $down = [string][char]2; $left = [string][char]3; $right = [string][char]4; $esc = [string][char]27
$grid = Get-Grid "shi$down$down$right$left$up$up"
Write-Output ('grid: ' + ($grid -join ' | '))
Assert ($grid.Count -eq 9) 'every key got an answer'
Assert ($grid[2] -eq '0,0,0') 'candidates start as one page'
$columns = [int]($grid[3] -split ',')[1]
Assert ($columns -ge 5 -and $grid[3] -eq "0,$columns,0") 'Down opens the grid and keeps the highlight'
Assert ($grid[4] -eq "1,$columns,$columns") 'Down again moves to the next row'
Assert ($grid[5] -eq "1,$columns,$($columns + 1)") 'Right moves one candidate'
Assert ($grid[6] -eq "1,$columns,$columns") 'Left moves back'
Assert ($grid[7] -eq "0,$columns,0") 'Up returns to the first row'
Assert ($grid[8] -eq '0,0,0') 'Up on the first row closes the grid'
$grid = Get-Grid "shi$down$down$down$down$down$down$esc"
Assert ($grid[8] -eq "5,$columns,$(4 * $columns)") 'the grid scrolls after five rows'
Assert ($grid[9] -eq '5,0,0') 'Esc only closes the grid'
$grid = Get-Grid "sh$down$down`i"
Assert ($grid[4] -eq '0,0,0') 'typing more closes the grid'
Assert ((Type-Keys "shi$down$down`2") -match 'commit=') 'a digit picks from the highlighted row'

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
