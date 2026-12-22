#pragma once

// Rime 的 distribution_code_name：不少第三方方案的 Lua 靠它判断是不是 Windows，所以保留 Weasel
#define WEASEL_CODE_NAME "Weasel"
// 用户看得到的名字，以及 Ifboard 自己的文件名
#define IFBOARD_NAME "Ifboard"
#define IFBOARD_SERVER_EXE L"IfboardEngine.exe"
#define IFBOARD_DEPLOYER_EXE L"IfboardDeployer.exe"
#define IFBOARD_CONTROL_CENTER_EXE L"IfboardWin.exe"
#define IFBOARD_TSF_NAME L"ifboardtsf"
#define IFBOARD_LOG_DIR L"%TEMP%\\ifboard-engine"
// 安装程序运行期间占着它（IfboardSetup.iss 的 SetupMutex），这时不要把引擎重新拉起来
#define IFBOARD_SETUP_MUTEX L"IfboardSetupRunning"
#define WEASEL_REG_KEY L"Software\\Ifboard\\Engine"
#define WEASEL_REG_KEY_WOW64 L"Software\\WOW6432Node\\Ifboard\\Engine"
#define RIME_REG_KEY L"Software\\Ifboard"

#define STRINGIZE(x) #x
#define VERSION_STR(x) STRINGIZE(x)
#define WEASEL_VERSION VERSION_STR(VERSION_MAJOR.VERSION_MINOR.VERSION_PATCH)
#define WEASEL_PRODUCT_VERSION VERSION_STR(PRODUCT_VERSION)
