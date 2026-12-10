# Ifboard for Windows

Warm Paper · Liquid Glass 风格的 Windows 小狼毫（Weasel `0.17.4`）一键安装与桌面控制中心，能力与 [Ifboard Android 端](../README.md) 对齐。

## 核心特性

- **开箱即用轻量化安装包**：单文件 `.exe` 内置小狼毫 `0.17.4`、雾凇全拼（`rime_ice` 默认）+ 小鹤双拼（`double_pinyin_flypy` 随切）标准词库与暖纸控制中心；不再内置约 400 MB 的 `wanxiang-lts-zh-hans.gram` 语法模型（安装包大幅瘦身至 100 MB 以内），不装模型也能完全正常打字，已装过语法模型的老用户升级时原有模型与配置完整保留；安装包不含任何个人词频、自定义短语或账号凭据。
- **双端一致的桌面外观与热换肤**：
  - 内置 **Claude 陶土橙（默认推荐）**、**跟随 Windows 系统主体色**、**暖纸琥珀** 三套浅色/深色双模小狼毫候选窗皮肤；
  - 支持后台低功耗托盘模式（`--tray`），监听 Windows 11 系统取色与浅/深色切换自动更新皮肤；
  - 支持任务栏右下角「中 / 英」状态图标与切换浮动提示图标双开关，以及打拼音时 `Ctrl+A` 全选拼音、`Ctrl+Z` 撤回拼音和英文模式 `.` `,` 自动空格。
- **WebDAV 云端双向同步**：
  - 兼容手机端 Ifboard `/Ifboard/<DeviceId>/*.userdb.txt` 词库结构，手机/电脑全端词频自动合并，并支持每 24 小时后台自动同步与云端触摸习惯统计展示；
  - 同步个人输入方案设置（`_settings/windows/`：`default.custom.yaml`、`double_pinyin_flypy.custom.yaml`、`rime_ice.custom.yaml`）与两端共用自定义短语（`_settings/shared/`：`custom_phrase.txt`、`custom_phrase_double.txt`），按修改时间较新者为准并在本地保留备份，禁止空文件或公开默认配置覆盖云端，拉取后自动补全支撑规则并重新部署小狼毫；
  - 使用 Windows DPAPI 加密保存云盘密码；支持手工快照备份与还原（`_pc_profile`）。
- **全设备剪贴板面板与文件互传**：
  - 支持局域网端到端加密直连及 OneDrive / WebDAV / Cloudflare 跨网络加密中转（填了中转地址时，文件也经云中转收发，单个文件 ≤ 100 MiB，收完即删）；
  - 按 `Alt+V` 呼出全设备剪贴板面板（纯内存保存、支持 `Tab`/`↑↓`、置顶、删除与一键同步），支持多设备选设备文件互传及资源管理器右键「发送到 → Ifboard 手机」。
- **万象语法模型管理（可选下载）**：对接 `amzxyz/rime-wanxiang-data` 官方 `LTS` Release，支持断点续传、CNB 国内镜像回退、SHA-256 校验与一键检查更新；可在安装向导勾选「安装后下载万象语法模型」（默认不勾），或随时在控制中心首页 /「词库」页按需下载，下载完成后自动启用并重新部署。

## 目录结构

```text
windows/
├─ IfboardWin/                 # .NET 8 WPF 暖纸液态玻璃控制中心源码
├─ scripts/
│  ├─ public-defaults/         # 纯净默认 custom.yaml、空短语模板与托盘图标
│  ├─ stage-public-data.ps1    # 词库整理与隐私泄露审计脚本
│  └─ post-install.ps1         # 安装后用户目录展开与首次自动部署脚本
├─ installer/
│  └─ IfboardSetup.iss         # Inno Setup 6 一体化安装打包脚本
└─ installer-assets/           # 打包所需外部安装器（gitignored）
```

## 本地构建安装包

1. 安装 `.NET 8 SDK` 与 `Inno Setup 6`。
2. 准备外部依赖：
   - 将 `weasel-0.17.4.0-installer.exe` 放入 `windows/installer-assets/`；
   - 准备雾凇拼音标准词库数据目录（可通过 `-RimeIceSource` 或环境变量 `RIME_ICE_DIR` 指定，默认读取 `%APPDATA%\Rime`，**无需**包含 `wanxiang-lts-zh-hans.gram`）。
3. 在 `windows/` 目录依次执行：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\stage-public-data.ps1 -RimeIceSource "C:\path\to\rime-ice-data"
dotnet publish .\IfboardWin\IfboardWin.csproj -c Release -r win-x64 --self-contained true -p:DebugType=none -p:DebugSymbols=false -o .\dist\IfboardWin-win-x64
& "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe" .\installer\IfboardSetup.iss
```

输出安装包位于 `windows\dist\Ifboard-Windows-Setup-<版本>.exe`。
