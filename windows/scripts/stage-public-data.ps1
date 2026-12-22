param(
    [string]$RimeIceSource = $(if ($env:RIME_ICE_DIR) { $env:RIME_ICE_DIR } else { Join-Path $env:APPDATA "Rime" }),
    [string]$RimeIceSchemaSource = "",
    [string]$RepoRoot = (Split-Path $PSScriptRoot -Parent)
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($RimeIceSchemaSource)) {
    $RimeIceSchemaSource = Join-Path (Split-Path $RepoRoot -Parent) "ifboard\data\rime_ice.schema.yaml"
}

$stageDir = Join-Path $RepoRoot "stage-public\rime-data"
$defaultsDir = Join-Path $RepoRoot "scripts\public-defaults"

Write-Host "[Ifboard Stage] 正在清理并构建公开版纯净词库与方案目录..." -ForegroundColor Cyan
if (Test-Path $stageDir) {
    Remove-Item -Path $stageDir -Recurse -Force
}
New-Item -ItemType Directory -Path $stageDir -Force | Out-Null

# 1. 复制纯净上游运行时目录
$dirsToCopy = @("cn_dicts", "en_dicts", "lua", "opencc")
foreach ($d in $dirsToCopy) {
    $src = Join-Path $RimeIceSource $d
    if (-not (Test-Path $src)) { throw "缺少上游目录: $src" }
    Copy-Item -Path $src -Destination (Join-Path $stageDir $d) -Recurse -Force
}
# 随包的雾凇中文词典优先用单独存放的官方最新版（..\..\rime-ice-dicts，由 GitHub 下载并核对过），不动电脑上自己用的 Rime 目录
$iceDicts = if ($env:RIME_ICE_DICTS) { $env:RIME_ICE_DICTS } else { Join-Path (Split-Path $RepoRoot -Parent | Split-Path -Parent) "rime-ice-dicts" }
if (Test-Path (Join-Path $iceDicts "cn_dicts")) {
    foreach ($n in @("8105", "41448", "base", "ext", "others", "tencent")) {
        Copy-Item -Path (Join-Path $iceDicts "cn_dicts\$n.dict.yaml") -Destination (Join-Path $stageDir "cn_dicts") -Force
    }
    Write-Host "[Ifboard Stage] 雾凇中文词典使用 $iceDicts" -ForegroundColor Cyan
}

# 2. 复制纯净上游单文件
$filesToCopy = @(
    "default.yaml",
    "double_pinyin_flypy.schema.yaml",
    "melt_eng.dict.yaml",
    "melt_eng.schema.yaml",
    "radical_pinyin.dict.yaml",
    "radical_pinyin.schema.yaml",
    "rime_ice.dict.yaml",
    "symbols_v.yaml",
    "symbols_caps_v.yaml",
    "LICENSE"
)
foreach ($f in $filesToCopy) {
    $src = Join-Path $RimeIceSource $f
    if (-not (Test-Path $src)) { throw "缺少上游文件: $src" }
    Copy-Item -Path $src -Destination (Join-Path $stageDir $f) -Force
}

# 本机换成万象词库时，rime_ice.dict.yaml 已被替换：打包必须用备份的雾凇原文件
$dictPath = Join-Path $stageDir "rime_ice.dict.yaml"
if (Select-String -Path $dictPath -Pattern "^# Ifboard: wanxiang dictionary" -Quiet) {
    $orig = Join-Path $RimeIceSource "rime_ice.dict.yaml.ifb_orig"
    if (-not (Test-Path $orig)) { throw "本机正在用万象词库，且找不到雾凇原文件: $orig" }
    Copy-Item -Path $orig -Destination $dictPath -Force
}

# 3. 补齐雾凇全拼主方案 rime_ice.schema.yaml
if (-not (Test-Path $RimeIceSchemaSource)) { throw "缺少 rime_ice.schema.yaml: $RimeIceSchemaSource" }
Copy-Item -Path $RimeIceSchemaSource -Destination (Join-Path $stageDir "rime_ice.schema.yaml") -Force

# 自学习脚本：以仓库里的正本为准（上面从本机 Rime 目录拷来的可能是旧版）
Copy-Item -Path (Join-Path (Split-Path $RepoRoot -Parent) "ifboard\data\lua\*.lua") -Destination (Join-Path $stageDir "lua") -Force

# 3b. 其余双拼与墨奇音形：和安卓端用仓库里的同一份（默认不启用，在控制中心里选）
$extraSchemas = Join-Path (Split-Path $RepoRoot -Parent) "ifboard\data\schemas"
Copy-Item -Path (Join-Path $extraSchemas "*.schema.yaml") -Destination $stageDir -Force
Copy-Item -Path (Join-Path $extraSchemas "moqi\*.yaml") -Destination $stageDir -Force
Copy-Item -Path (Join-Path $extraSchemas "moqi\moqi_dicts") -Destination (Join-Path $stageDir "moqi_dicts") -Recurse -Force
New-Item -ItemType Directory -Path (Join-Path $stageDir "lua\sbxlm") -Force | Out-Null
Copy-Item -Path (Join-Path $extraSchemas "moqi\lua\sbxlm\*.lua") -Destination (Join-Path $stageDir "lua\sbxlm") -Force
foreach ($n in @("LICENSE.moqi", "LICENSE.sbsrf")) {
    Copy-Item -Path (Join-Path $extraSchemas "moqi\$n") -Destination (Join-Path $stageDir $n) -Force
}

# 4. 万象语法模型（wanxiang-lts-zh-hans.gram，约 400 MB）不再内置到安装包，改为控制中心按需下载
Write-Host "[Ifboard Stage] 跳过内置 wanxiang-lts-zh-hans.gram（安装包瘦身，改为程序内可选下载）" -ForegroundColor DarkGray

# 5. 修复 default.yaml 中默认 Tab 规则，使 Tab/Shift+Tab 翻页与手机/电脑一致
$defaultYamlPath = Join-Path $stageDir "default.yaml"
$defaultText = [System.IO.File]::ReadAllText($defaultYamlPath, [System.Text.UTF8Encoding]::new($false))
$tabRule = "- { when: composing, accept: Tab, send: Shift+Right }"
$tabCommented = "# - { when: composing, accept: Tab, send: Shift+Right }  # disabled by Ifboard Tab paging"
if ($defaultText.Contains($tabRule) -and -not $defaultText.Contains($tabCommented)) {
    $defaultText = $defaultText.Replace($tabRule, $tabCommented)
    [System.IO.File]::WriteAllText($defaultYamlPath, $defaultText, [System.Text.UTF8Encoding]::new($false))
}

# 6. 写入公开版纯净默认 custom / 空短语模板与托盘图标
Get-ChildItem $defaultsDir -Force | ForEach-Object {
    if ($_.PSIsContainer) {
        $subDest = Join-Path $stageDir $_.Name
        New-Item -ItemType Directory -Path $subDest -Force | Out-Null
        Copy-Item -Path (Join-Path $_.FullName "*") -Destination $subDest -Recurse -Force
    }
    else {
        Copy-Item -Path $_.FullName -Destination (Join-Path $stageDir $_.Name) -Force
    }
}

# 6b. Ctrl+A 全选拼音的 Lua 处理器：从 SelectAllLua.cs 取同一份源码，避免两处维护
$selectAllCs = [System.IO.File]::ReadAllText((Join-Path $RepoRoot "IfboardWin\Services\SelectAllLua.cs"), [System.Text.UTF8Encoding]::new($false))
foreach ($pair in @(@('Source', 'ifb_select_all.lua'), @('FilterSource', 'ifb_select_all_filter.lua'))) {
    $luaMatch = [regex]::Match($selectAllCs, "(?<![A-Za-z])$($pair[0]) = """"""\r?\n(?<body>[\s\S]*?)\r?\n"""""";")
    if (-not $luaMatch.Success) { throw "没能从 SelectAllLua.cs 取出 $($pair[0])" }
    $luaBody = $luaMatch.Groups["body"].Value -replace "`r`n", "`n"
    [System.IO.File]::WriteAllText((Join-Path $stageDir "lua\$($pair[1])"), $luaBody + "`n", [System.Text.UTF8Encoding]::new($false))
}
# 7. 严格的个人隐私泄露审计
Write-Host "[Ifboard Audit] 正在扫描公开版打包目录隐私项..." -ForegroundColor Cyan
$forbiddenNames = @("*.userdb*", "installation.yaml", "user.yaml", "webdav*", "*.gram", "*.gram.part")
foreach ($pat in $forbiddenNames) {
    $hits = Get-ChildItem -Path $stageDir -Recurse -Filter $pat
    if ($hits) {
        throw "隐私审计失败：公开目录包含禁止文件 $($hits[0].FullName)"
    }
}

$forbiddenRegex = "app\.koofr\.net|dav\.jianguoyun\.com|C:\\\\Users\\\\|(?:password|webdav_pass)\s*[:=]\s*\S+"
$textFiles = Get-ChildItem -Path $stageDir -Recurse -File | Where-Object { $_.Extension -in @(".yaml", ".yml", ".txt", ".json", ".lua") }
$leakMatches = $textFiles | Select-String -Pattern $forbiddenRegex -CaseSensitive:$false
if ($leakMatches) {
    $first = $leakMatches[0]
    throw "隐私审计失败：发现敏感字符 $($first.Path):$($first.LineNumber) -> $($first.Line)"
}
# 额外检查是否存在非上游作者注释行中的个人邮箱
$emailHits = $textFiles | Select-String -Pattern "[a-zA-Z0-9._%+-]+@(gmail|qq|163|126|outlook|hotmail)\.com" -CaseSensitive:$false |
    Where-Object { $_.Line -notmatch "<[^>]+@[^>]+>" -and $_.Line -notmatch "Copyright" }
if ($emailHits) {
    $firstE = $emailHits[0]
    throw "隐私审计失败：发现未知个人邮箱 $($firstE.Path):$($firstE.LineNumber) -> $($firstE.Line)"
}

$totalSizeMb = ((Get-ChildItem $stageDir -Recurse -File | Measure-Object Length -Sum).Sum) / 1MB
$fileCount = (Get-ChildItem $stageDir -Recurse -File).Count
Write-Host ("[Ifboard Stage] 完成！共打包 {0} 个纯净文件，总大小 {1:F1} MB，隐私审计 0 泄露。" -f $fileCount, $totalSizeMb) -ForegroundColor Green
