#pragma once
#include <windows.h>
#include <stdlib.h>

// 任务栏是浅色时用黑字，深色时用白字。看的是任务栏自己的深浅，不是应用的
inline bool IsTaskbarLight() {
  DWORD light = 0, size = sizeof(light);
  if (RegGetValueW(HKEY_CURRENT_USER,
                   L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes"
                   L"\\Personalize",
                   L"SystemUsesLightTheme", RRF_RT_REG_DWORD, NULL, &light,
                   &size) == ERROR_SUCCESS)
    return light != 0;
  // 从没改过颜色的电脑上可能没有这一项：Windows 11 默认浅色，Windows 10 默认深色
  wchar_t build[16] = {};
  size = sizeof(build);
  return RegGetValueW(HKEY_LOCAL_MACHINE,
                      L"SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion",
                      L"CurrentBuildNumber", RRF_RT_REG_SZ, NULL, build,
                      &size) == ERROR_SUCCESS &&
         _wtoi(build) >= 22000;
}
