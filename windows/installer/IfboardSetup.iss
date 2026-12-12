#define MyAppName "Ifboard for Windows"
#define MyAppVersion "1.5.1"
#define MyAppPublisher "Ifboard"
#define MyAppURL "https://github.com/Wlaina/Ifboard"
#define MyAppExeName "IfboardWin.exe"

[Setup]
AppId={{8F64B3A2-6D14-4C93-B94D-7F35D77A120E}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppVerName={#MyAppName} {#MyAppVersion}（小狼毫增强公开版）
AppPublisher={#MyAppPublisher}
AppPublisherURL={#MyAppURL}
AppSupportURL={#MyAppURL}/issues
AppUpdatesURL={#MyAppURL}/releases
DefaultDirName={autopf}\Ifboard
DefaultGroupName=Ifboard
DisableProgramGroupPage=yes
AllowNoIcons=yes
LicenseFile=..\stage-public\rime-data\LICENSE
OutputDir=..\dist
OutputBaseFilename=Ifboard-Windows-Setup-{#MyAppVersion}
SetupIconFile=..\IfboardWin\Assets\ifboard.ico
UninstallDisplayIcon={app}\{#MyAppExeName}
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
CloseApplications=force
RestartApplications=no

[Languages]
Name: "default"; MessagesFile: "compiler:Default.isl"

[Messages]
WelcomeLabel1=欢迎使用 [name] 安装向导
WelcomeLabel2=本程序将为您的电脑一键安装：小狼毫输入法引擎（Weasel 0.17.4）、雾凇全拼（默认）+ 小鹤双拼词库以及 Warm Paper 暖纸液态玻璃桌面控制中心。%n%n万象中文语法模型（约 400 MB）为可选下载项，不安装也可正常打字；已有用户的本地语法模型与配置在升级时会完整保留。安装包完全公开纯净，不包含任何个人词频与云端密码。
ButtonNext=下一步 >
ButtonBack=< 上一步
ButtonCancel=取消
ButtonInstall=立即安装
ButtonFinish=完成
FinishedHeadingLabel=[name] 安装完成
FinishedLabel=小狼毫输入法、词库与桌面伴侣已全部配置并部署完成（默认启用「Claude 陶土橙」皮肤，可在控制中心按需下载万象语法模型、切换皮肤或恢复 WebDAV 配置）。

[Tasks]
Name: "desktopicon"; Description: "在桌面创建「Ifboard 控制中心」快捷方式"; GroupDescription: "附加选项:"
Name: "autostart"; Description: "开机在后台驻留低功耗托盘，自动跟随 Windows 主体色切换皮肤"; GroupDescription: "附加选项:"
Name: "removemspin"; Description: "移除 Windows 微软拼音（仅保留小狼毫，避免 Ctrl+Space 抢占）"; GroupDescription: "附加选项:"; Flags: unchecked
Name: "downloadgrammar"; Description: "安装后下载万象语法模型（约 400 MB，可提升长句准确度）"; GroupDescription: "附加选项:"; Flags: unchecked

[Files]
Source: "..\dist\IfboardWin-win-x64\*"; DestDir: "{app}"; Excludes: "*.pdb,createdump.exe"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\scripts\post-install.ps1"; DestDir: "{app}\scripts"; Flags: ignoreversion
Source: "..\stage-public\rime-data\*"; DestDir: "{app}\defaults\rime-data"; Excludes: "*.gram,*.gram.part"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\installer-assets\weasel-0.17.4.0-installer.exe"; DestDir: "{tmp}"; Flags: deleteafterinstall

[Icons]
Name: "{group}\Ifboard 控制中心"; Filename: "{app}\{#MyAppExeName}"
Name: "{group}\卸载 Ifboard"; Filename: "{uninstallexe}"
Name: "{autodesktop}\Ifboard 控制中心"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon
; 资源管理器右键「发送到 → Ifboard 手机」：把文件加密发送到手机（手机弹出键盘或点「接收文件」时送达）
Name: "{usersendto}\Ifboard 手机"; Filename: "{app}\{#MyAppExeName}"; Parameters: "--send"; IconFilename: "{app}\{#MyAppExeName}"

[Run]
Filename: "{tmp}\weasel-0.17.4.0-installer.exe"; Parameters: "/S"; StatusMsg: "正在安装小狼毫输入法引擎 (Weasel 0.17.4)..."; Flags: waituntilterminated
Filename: "powershell.exe"; Parameters: "{code:GetPostInstallParams}"; StatusMsg: "正在部署雾凇词库与暖纸皮肤..."; Flags: runhidden waituntilterminated runasoriginaluser
; 剪贴板同步：只放行 Ifboard 控制中心本身的入站连接（TCP 47321 / UDP 47322，内容端到端加密）
Filename: "netsh.exe"; Parameters: "advfirewall firewall delete rule name=""Ifboard Clipboard Sync"""; Flags: runhidden waituntilterminated
Filename: "netsh.exe"; Parameters: "advfirewall firewall add rule name=""Ifboard Clipboard Sync"" dir=in action=allow program=""{app}\{#MyAppExeName}"" enable=yes profile=any"; Flags: runhidden waituntilterminated
Filename: "{app}\{#MyAppExeName}"; Parameters: "--download-grammar"; Tasks: downloadgrammar; Flags: nowait runasoriginaluser skipifsilent
Filename: "{app}\{#MyAppExeName}"; Description: "立即打开 Ifboard 控制中心"; Tasks: not downloadgrammar; Flags: nowait postinstall skipifsilent runasoriginaluser
Filename: "{app}\{#MyAppExeName}"; Parameters: "--tray"; Tasks: autostart; Flags: nowait runasoriginaluser skipifnotsilent

[UninstallRun]
Filename: "netsh.exe"; Parameters: "advfirewall firewall delete rule name=""Ifboard Clipboard Sync"""; Flags: runhidden; RunOnceId: "RemoveIfboardClipFirewall"
Filename: "reg.exe"; Parameters: "delete HKCU\Software\Microsoft\Windows\CurrentVersion\Run /v IfboardDesktopTray /f"; Flags: runhidden; RunOnceId: "RemoveIfboardTrayRunKey"

[Code]
procedure KillRunningProcesses();
var
  ResultCode: Integer;
begin
  Exec('taskkill.exe', '/F /T /IM IfboardWin.exe /IM WeaselDeployer.exe /IM WeaselServer.exe /IM WeaselSetup.exe', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(600);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  // 在 Inno Setup RestartManager 检测文件占用之前先结束托盘与小狼毫进程，避免静默/覆盖升级弹出占用重试框
  KillRunningProcesses();
  Result := '';
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssInstall then
  begin
    KillRunningProcesses();
  end;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usUninstall then
  begin
    KillRunningProcesses();
  end;
end;

function GetPostInstallParams(Param: String): String;
var
  ScriptPath: String;
  Args: String;
begin
  ScriptPath := ExpandConstant('{app}\scripts\post-install.ps1');
  Args := '';
  if WizardIsTaskSelected('autostart') then
    Args := Args + ' -AutoStart';
  if WizardIsTaskSelected('removemspin') then
    Args := Args + ' -RemoveMsPinyin';
  Result := '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + ScriptPath + '"' + Args;
end;
