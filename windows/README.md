# Ifboard for Windows

Ifboard 是一款开源中文输入法。Windows 安装包包含输入引擎和控制中心，可与其他设备同步剪贴板、个人短语和设置。输入引擎基于 [小狼毫](https://github.com/rime/weasel) 开发，源码见 [windows-engine 分支](https://github.com/Wlaina/Ifboard/tree/windows-engine)。

## 安装与升级

1. 在 [发布页](https://github.com/Wlaina/Ifboard/releases) 下载 `Ifboard-Windows-Setup-<版本>.exe`，双击安装。
2. 按 `Win + 空格` 切换到 Ifboard。
3. 从开始菜单打开控制中心，或右键单击任务栏的「中 / 英」，选择「打开 Ifboard」。

升级时直接覆盖安装即可，原有设置、词库和已下载的模型会保留。升级 1.6.x 及更早版本时，安装程序会移除旧版附带的小狼毫。

**已单独安装小狼毫的用户请注意**，两款输入法共用 `%APPDATA%\Rime` 目录，无法同时使用。请先备份该目录，再根据安装提示决定是否切换至 Ifboard。

批量部署时，请保留 `/NORESTART` 参数，避免安装后自动重启。

```powershell
.\Ifboard-Windows-Setup-<版本>.exe /VERYSILENT /SUPPRESSMSGBOXES /NORESTART
```

## 输入与候选窗

- 支持全拼、7 种双拼和墨奇音形。可按包管理导入的方案，选择雾凇或万象词库，并按需下载语法模型。
- 在「模糊音」中可开启「原音优先」。默认关闭，模糊音候选按正常顺序参与排序。
- 在「主题与颜色」中可导入小狼毫皮肤、设置字体，或跟随系统主题。拼音位置默认跟随皮肤，也可指定在输入框或候选窗内显示。

| 操作 | 快捷键 |
|---|---|
| 展开或收起候选列表 | 左右选词模式下按 `↓` 展开，按 `Esc` 收起 |
| 选择候选词 | 方向键或数字键 |
| 翻页 | 可分别启用 `Tab`、`- =`、`, .` 或 `[ ]` |
| 选择第二、第三候选词 | `;` 和 `'` |
| 忘记当前高亮的候选词 | `Ctrl + Delete`，可自定义 |
| 打开剪贴板 | `Alt + V` |

## 同步与文件传输

- 在[同步设置向导](../README.md#多设备同步)中选择同步方式。手动导入的词库仅在 Windows 电脑之间同步，云同步和备份需分别开启。
- 发送文件时，可右键选择「发送到 → Ifboard 手机」，或将文件拖入「传输文件」窗口。
- 在「快捷键」中可自定义文件传输、粘贴纯文本、粘贴固定条目和重启输入法等操作。
- 「检查更新」可分别查看软件、词库和语法模型的版本。

## 自己编译安装包

需要 `.NET 8 SDK` 和 `Inno Setup 6`。

1. 准备输入引擎：下载 `windows-engine` 分支 GitHub Actions 的产物 `ifboard-engine`，解压到 `windows/engine/`（里面直接就是 `IfboardEngine.exe`）。
2. 准备雾凇拼音数据目录，用 `-RimeIceSource` 或环境变量 `RIME_ICE_DIR` 指定（默认读 `%APPDATA%\Rime`）。想换成更新的雾凇词典，把官方仓库的 `cn_dicts` 放在 `RIME_ICE_DICTS` 指定的目录里（默认是仓库旁边的 `rime-ice-dicts`），打包时会覆盖进去。
3. 在 `windows/` 目录依次执行：

```powershell
.\scripts\stage-public-data.ps1 -RimeIceSource "C:\path\to\rime-ice-data"
dotnet publish .\IfboardWin\IfboardWin.csproj -c Release -r win-x64 --self-contained true -p:DebugType=none -p:DebugSymbols=false -o .\dist\IfboardWin-win-x64
& "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe" .\installer\IfboardSetup.iss
```

安装包在 `windows\dist\Ifboard-Windows-Setup-<版本>.exe`。打包脚本会检查安装包里没有个人词频、短语或账号信息。

```text
windows/
├─ engine/              输入引擎（从 windows-engine 分支编译，不进仓库）
├─ IfboardWin/          控制中心（.NET 8 WPF）
├─ IfboardWin.Tests/    单元测试
├─ scripts/             整理词库、隐私检查、安装后部署
└─ installer/           Inno Setup 安装脚本
```
