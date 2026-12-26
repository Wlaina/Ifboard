#define MyAppName "Ifboard"
#define MyAppVersion "1.7.3"
#define MyAppPublisher "Ifboard"
#define MyAppURL "https://github.com/Wlaina/Ifboard"
#define MyAppExeName "IfboardWin.exe"

[Setup]
AppId={{8F64B3A2-6D14-4C93-B94D-7F35D77A120E}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppVerName={#MyAppName} {#MyAppVersion}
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
UninstallDisplayName={#MyAppName}
UninstallDisplayIcon={app}\{#MyAppExeName}
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
CloseApplications=force
RestartApplications=no
; 正被别的软件用着的旧输入法文件会改名，下次开机自动删掉，不用为它提醒重启
RestartIfNeededByRun=no
; 引擎看到它就知道正在安装，不会把自己拉起来占住文件（名字和引擎源码里的 IFBOARD_SETUP_MUTEX 一致）
SetupMutex=IfboardSetupRunning,Global\IfboardSetupRunning

[Languages]
Name: "default"; MessagesFile: "compiler:Default.isl"

[Messages]
SetupAppTitle=安装
SetupWindowTitle=安装 - %1
UninstallAppTitle=卸载
UninstallAppFullTitle=卸载 %1
InformationTitle=提示
ConfirmTitle=确认
ErrorTitle=错误
ExitSetupTitle=退出安装
ExitSetupMessage=安装还没有完成，现在退出就不会装上。%n%n以后可以再运行一次安装程序。%n%n确定退出吗？
WelcomeLabel1=欢迎使用 [name] 安装向导
WelcomeLabel2=将在这台电脑上安装 Ifboard：Ifboard 输入法、雾凇拼音词库和控制中心。%n%n语法模型（约 400 MB）可以装好后在控制中心下载，不装也能正常打字。%n%n从旧版升级时，设置、学到的词和已下载的模型都会保留；以前一起装的「小狼毫输入法」不再需要，会自动移除。
ClickNext=点「下一步」继续，点「取消」退出安装。
ButtonNext=下一步 >
ButtonBack=< 上一步
ButtonCancel=取消
ButtonInstall=立即安装
ButtonFinish=完成
ButtonOK=确定
ButtonYes=是(&Y)
ButtonNo=否(&N)
ButtonBrowse=浏览(&B)…
ButtonWizardBrowse=浏览(&R)…
ButtonNewFolder=新建文件夹(&M)
WizardLicense=许可协议
LicenseLabel=继续之前请先看一下下面的说明。
LicenseLabel3=请阅读下面的许可协议。同意后才能继续安装。
LicenseAccepted=我同意(&A)
LicenseNotAccepted=我不同意(&D)
WizardSelectDir=选择安装位置
SelectDirDesc=要把 [name] 装到哪里？
SelectDirLabel3=[name] 会装到下面这个文件夹。
SelectDirBrowseLabel=点「下一步」继续。想换地方就点「浏览」。
DiskSpaceMBLabel=至少需要 [mb] MB 可用空间。
DiskSpaceGBLabel=至少需要 [gb] GB 可用空间。
BrowseDialogTitle=选择文件夹
BrowseDialogLabel=选一个文件夹，然后点「确定」。
DirExistsTitle=文件夹已经存在
DirExists=文件夹：%n%n%1%n%n已经存在。要装到这里吗？
DirDoesntExistTitle=文件夹不存在
DirDoesntExist=文件夹：%n%n%1%n%n不存在。要新建吗？
DiskSpaceWarningTitle=空间不足
DiskSpaceWarning=至少需要 %1 KB 可用空间，这个盘只剩 %2 KB。%n%n仍要继续吗？
InvalidPath=请填带盘符的完整路径，例如：%n%nC:\APP
WizardSelectTasks=选择附加选项
SelectTasksDesc=还要顺便做哪些事？
SelectTasksLabel2=勾选安装 [name] 时要一起做的事，然后点「下一步」。
WizardReady=可以开始安装了
ReadyLabel1=已经准备好在这台电脑上安装 [name]。
ReadyLabel2a=点「立即安装」开始，想再看看或改动设置就点「上一步」。
ReadyLabel2b=点「立即安装」开始。
ReadyMemoDir=安装位置：
ReadyMemoTasks=附加选项：
WizardPreparing=正在准备安装
PreparingDesc=正在准备把 [name] 装到这台电脑上。
CannotContinue=安装无法继续，请点「取消」退出。
ApplicationsFound=下面这些程序正在使用要更新的文件，建议让安装程序自动关闭它们。
ApplicationsFound2=下面这些程序正在使用要更新的文件，建议让安装程序自动关闭它们。装完后会尽量重新打开。
CloseApplications=自动关闭这些程序(&A)
DontCloseApplications=不要关闭(&D)
WizardInstalling=正在安装
InstallingLabel=正在安装 [name]，请稍等。
FinishedHeadingLabel=[name] 安装完成
FinishedLabel=按 Win + 空格 切换到 Ifboard 就能打字。皮肤、词库、语法模型和多设备同步都在控制中心里设置：右键任务栏的「中 / 英」，选「打开 Ifboard」。%n%n已经打开的程序里如果切换不出来，把那个程序关掉重开一次就好。
FinishedLabelNoIcons=[name] 已经装好了。
ClickFinish=点「完成」退出安装。
FinishedRestartLabel=要完成 [name] 的安装，需要重启电脑。现在重启吗？
YesRadio=现在重启(&Y)
NoRadio=以后我自己重启(&N)
SetupAborted=安装没有完成。%n%n请解决上面的问题后再运行一次安装程序。
StatusClosingApplications=正在关闭程序…
StatusCreateDirs=正在创建文件夹…
StatusExtractFiles=正在解压文件…
StatusCreateIcons=正在创建快捷方式…
StatusRunProgram=正在完成安装…
StatusSavingUninstall=正在保存卸载信息…
StatusRollback=正在撤销改动…
ConfirmUninstall=确定要卸载 %1 吗？%n%n你的词库、词频和设置会保留在电脑上。
UninstallStatusLabel=正在卸载 %1，请稍等。
UninstalledAll=%1 已经卸载。
UninstalledMost=%1 已经卸载。%n%n有些内容没能删掉，可以自己手动删除。
WizardUninstalling=正在卸载
StatusUninstalling=正在卸载 %1…

[Tasks]
Name: "desktopicon"; Description: "在桌面创建「Ifboard 控制中心」快捷方式"; GroupDescription: "附加选项:"
Name: "autostart"; Description: "开机后在后台运行（剪贴板面板、手机同步、自动换肤都靠它，占用很低）"; GroupDescription: "附加选项:"
Name: "removemspin"; Description: "移除 Windows 微软拼音（仅保留 Ifboard，避免 Ctrl+Space 抢占）"; GroupDescription: "附加选项:"; Flags: unchecked
Name: "downloadgrammar"; Description: "推荐：安装后下载语法模型（约 400 MB，打整句更准；只打单个词不用装，以后也能下）"; GroupDescription: "附加选项:"; Flags: unchecked

[Files]
Source: "..\dist\IfboardWin-win-x64\*"; DestDir: "{app}"; Excludes: "*.pdb,createdump.exe"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\engine\*"; DestDir: "{app}\engine"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\scripts\post-install.ps1"; DestDir: "{app}\scripts"; Flags: ignoreversion
Source: "..\stage-public\rime-data\*"; DestDir: "{app}\defaults\rime-data"; Excludes: "*.gram,*.gram.part"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\Ifboard 控制中心"; Filename: "{app}\{#MyAppExeName}"
Name: "{group}\卸载 Ifboard"; Filename: "{uninstallexe}"
Name: "{autodesktop}\Ifboard 控制中心"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon
; 资源管理器右键「发送到 → Ifboard 手机」：把文件加密发送到手机（手机弹出键盘或点「接收文件」时送达）
Name: "{usersendto}\Ifboard 手机"; Filename: "{app}\{#MyAppExeName}"; Parameters: "--send"; IconFilename: "{app}\{#MyAppExeName}"

[Run]
Filename: "{app}\engine\IfboardEngineSetup.exe"; Parameters: "/s"; StatusMsg: "正在安装输入法..."; Flags: waituntilterminated
Filename: "powershell.exe"; Parameters: "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File ""{app}\scripts\post-install.ps1"" -LanguageOnly"; StatusMsg: "正在安装输入法..."; Flags: runhidden waituntilterminated runasoriginaluser
; 新输入法确实装好了，才移除旧版带的小狼毫：任何时候都至少有一个能打字的输入法。_?= 让它做完再返回
Filename: "{code:GetOldWeaselUninstaller}"; Parameters: "/S _?={code:GetOldWeaselDir}"; StatusMsg: "正在移除不再需要的小狼毫输入法..."; Flags: runhidden waituntilterminated; Check: ShouldRemoveOldWeasel; AfterInstall: CleanUpOldWeasel
; 上面的步骤可能用管理员权限带起了引擎，普通权限停不掉它：在这里先停掉，稍后由脚本以普通权限启动
Filename: "taskkill.exe"; Parameters: "/F /IM IfboardEngine.exe /IM IfboardDeployer.exe /IM WeaselServer.exe /IM WeaselDeployer.exe"; Flags: runhidden waituntilterminated
Filename: "powershell.exe"; Parameters: "{code:GetPostInstallParams}"; StatusMsg: "正在准备词库，第一次安装大约要一两分钟，请稍等..."; Flags: runhidden waituntilterminated runasoriginaluser
; 剪贴板同步：只放行 Ifboard 控制中心本身的入站连接（TCP 47321 / UDP 47322，内容端到端加密）
Filename: "netsh.exe"; Parameters: "advfirewall firewall delete rule name=""Ifboard Clipboard Sync"""; Flags: runhidden waituntilterminated
Filename: "netsh.exe"; Parameters: "advfirewall firewall add rule name=""Ifboard Clipboard Sync"" dir=in action=allow program=""{app}\{#MyAppExeName}"" enable=yes profile=any"; Flags: runhidden waituntilterminated
Filename: "{app}\{#MyAppExeName}"; Parameters: "--download-grammar"; Tasks: downloadgrammar; Flags: nowait runasoriginaluser skipifsilent
Filename: "{app}\{#MyAppExeName}"; Description: "立即打开 Ifboard 控制中心"; Tasks: not downloadgrammar; Flags: nowait postinstall skipifsilent runasoriginaluser
Filename: "{app}\{#MyAppExeName}"; Parameters: "--tray"; Tasks: autostart; Flags: nowait runasoriginaluser skipifnotsilent

[Registry]
; 开机启动输入引擎，免得第一次打字要等
Root: HKLM; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "IfboardEngine"; ValueData: """{app}\engine\IfboardEngine.exe"""; Flags: uninsdeletevalue
Root: HKCU; Subkey: "Software\Ifboard\Engine"; Flags: dontcreatekey uninsdeletekey

[UninstallRun]
Filename: "{app}\engine\IfboardEngineSetup.exe"; Parameters: "/u"; Flags: waituntilterminated; RunOnceId: "UnregisterIfboardIme"
; 注销前如果有程序正好把引擎又带起来了，再停一次，免得删不掉文件
Filename: "taskkill.exe"; Parameters: "/F /IM IfboardEngine.exe /IM IfboardDeployer.exe"; Flags: runhidden waituntilterminated; RunOnceId: "StopIfboardEngine"
Filename: "netsh.exe"; Parameters: "advfirewall firewall delete rule name=""Ifboard Clipboard Sync"""; Flags: runhidden; RunOnceId: "RemoveIfboardClipFirewall"
Filename: "reg.exe"; Parameters: "delete HKCU\Software\Microsoft\Windows\CurrentVersion\Run /v IfboardDesktopTray /f"; Flags: runhidden; RunOnceId: "RemoveIfboardTrayRunKey"

[Code]
const
  WeaselUninstallKey = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\Weasel';
  IfboardUninstallKey = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{8F64B3A2-6D14-4C93-B94D-7F35D77A120E}_is1';
  EngineKey = 'Software\Ifboard\Engine';

var
  OldWeaselDir: String;

procedure KillRunningProcesses();
var
  ResultCode: Integer;
begin
  Exec('taskkill.exe', '/F /T /IM IfboardWin.exe /IM IfboardDeployer.exe /IM IfboardEngine.exe /IM IfboardEngineSetup.exe /IM WeaselDeployer.exe /IM WeaselServer.exe /IM WeaselSetup.exe', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(600);
end;

// 小狼毫的卸载程序；没装过或文件已经不在时返回空
function GetOldWeaselUninstaller(Param: String): String;
begin
  Result := '';
  if not RegQueryStringValue(HKLM32, WeaselUninstallKey, 'UninstallString', Result) then
    RegQueryStringValue(HKLM64, WeaselUninstallKey, 'UninstallString', Result);
  Result := RemoveQuotes(Trim(Result));
  if (Result <> '') and not FileExists(Result) then
    Result := '';
end;

function GetOldWeaselDir(Param: String): String;
begin
  Result := RemoveBackslash(ExtractFilePath(GetOldWeaselUninstaller('')));
end;

// Ifboard 输入法是否真的装好了：登记过位置，系统目录里也有对应的文件
function EngineInstalled(): Boolean;
var
  Dir: String;
begin
  Result := RegQueryStringValue(HKLM32, EngineKey, 'EngineDir', Dir)
    and (CompareText(RemoveBackslash(Dir), ExpandConstant('{app}\engine')) = 0)
    and FileExists(ExpandConstant('{sys}\ifboardtsf.dll'))
    and RegKeyExists(HKLM64, 'Software\Microsoft\CTF\TIP\{60352C7F-29FB-5003-8B8D-8FDC8636120F}');
end;

function ShouldRemoveOldWeasel(): Boolean;
begin
  Result := EngineInstalled() and (GetOldWeaselUninstaller('') <> '');
  if Result then
    OldWeaselDir := GetOldWeaselDir('');
end;

// 卸载程序删不掉自己，也不管上一层的空文件夹。只删它自己的文件和空文件夹，别的一概不碰
procedure CleanUpOldWeasel();
begin
  if OldWeaselDir = '' then exit;
  DeleteFile(OldWeaselDir + '\uninstall.exe');
  if RemoveDir(OldWeaselDir) then
    RemoveDir(ExtractFileDir(OldWeaselDir));
end;

// 官方小狼毫的卸载程序会漏掉两处登记（它自己的路径拼错了），程序文件已经没了才清
procedure CleanUpOldWeaselRegistration();
begin
  if (GetOldWeaselUninstaller('') <> '') or FileExists(ExpandConstant('{sys}\weasel.dll')) then exit;
  RegDeleteKeyIncludingSubkeys(HKLM64, 'Software\Microsoft\CTF\TIP\{A3F4CDED-B1E9-41EE-9CA6-7B4D0DE6CB0A}');
  RegDeleteKeyIncludingSubkeys(HKLM64, 'Software\Classes\CLSID\{A3F4CDED-B1E9-41EE-9CA6-7B4D0DE6CB0A}');
  RegDeleteKeyIncludingSubkeys(HKLM32, 'Software\Classes\CLSID\{A3F4CDED-B1E9-41EE-9CA6-7B4D0DE6CB0A}');
end;

function InitializeSetup(): Boolean;
begin
  Result := True;
  // 自己装过小狼毫、第一次装 Ifboard 的人：两个输入法共用同一份词库，不能同时用，先问一声
  if (GetOldWeaselUninstaller('') <> '') and not RegKeyExists(HKLM64, IfboardUninstallKey) then
    Result := SuppressibleMsgBox('这台电脑上装着「小狼毫输入法」。'#13#10#13#10 +
      'Ifboard 自带输入引擎，和小狼毫用同一份词库和设置，两个不能同时用。继续安装会用 Ifboard 换掉小狼毫，你的词库和学到的词都会保留。'#13#10#13#10 +
      '要继续吗？', mbConfirmation, MB_OKCANCEL, IDOK) = IDOK;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  // 在 Inno Setup RestartManager 检测文件占用之前先结束托盘与输入引擎，避免静默/覆盖升级弹出占用重试框
  KillRunningProcesses();
  Result := '';
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssInstall then
  begin
    KillRunningProcesses();
  end;
  if (CurStep = ssPostInstall) and EngineInstalled() then
    CleanUpOldWeaselRegistration();
  if (CurStep = ssPostInstall) and not EngineInstalled() then
    SuppressibleMsgBox('控制中心装好了，但输入法没有装成功。'#13#10#13#10'请重启电脑，再运行一次这个安装程序。原来的输入法没有动，还可以继续用。', mbError, MB_OK, IDOK);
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
