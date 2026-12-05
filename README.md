# Ifboard

基于 [Fcitx5 for Android（小企鹅输入法）](https://github.com/fcitx5-android/fcitx5-android) 0.1.3 的跨平台输入法套件，提供 **Android 手机端**、**[Windows 小狼毫桌面端](windows/README.md)**，以及测试中的 **iOS 键盘**。安装包统一内置 Rime 引擎、[雾凇拼音](https://github.com/iDvel/rime-ice)（全拼 / 小鹤双拼）与干净默认配置，支持 Gboard 风格外观与滑行输入、Warm Paper 暖纸液态玻璃界面、端到端加密剪贴板/文件互通（可选自建 Cloudflare 云中转，跨网络实时同步），以及基于 WebDAV 的词库、个人设置与触摸习惯双向同步。

## 安装

- **Android**：从 [Releases](https://github.com/Wlaina/Ifboard/releases) 下载最新的 `Ifboard-<版本>-arm64-v8a.apk` 安装，并在系统输入法设置中启用 Ifboard。
  1. **按需下载模型**：首次打开应用会询问是否下载**万象语法模型**（约 400 MB，用于提升长句与双拼准确度）；另可在「同步与更新 → 离线语音」按需下载中英混合流式离线语音模型（约 128 MB）。模型保存在应用目录内，升级安装包无需重复下载。
  2. **系统权限引导**：部分国产 ROM（如 HyperOS / MIUI / OriginOS）默认拦截输入法从后台拉起页面，应用会自动检测并引导开启「后台弹出界面」。
- **Windows**：从 [Releases](https://github.com/Wlaina/Ifboard/releases) 下载 `Ifboard-Windows-Setup-<版本>.exe` 一键安装。内置小狼毫（Weasel `0.17.4`）、雾凇全拼/小鹤双拼、`wanxiang-lts-zh-hans.gram` 语法模型与 Warm Paper 桌面控制中心（详见 [windows/README.md](windows/README.md)）。
- **iOS（测试版）**：从 [Releases](https://github.com/Wlaina/Ifboard/releases) 下载 `Ifboard-iOS-<版本>-unsigned.ipa`，用 Sideloadly / SideStore 等工具自签安装，再在「设置 → 通用 → 键盘」添加 Ifboard 并开启「完全访问」（剪贴板同步需要联网）。iOS 代码在 [`ios-port`](https://github.com/Wlaina/Ifboard/tree/ios-port) 分支，由 GitHub Actions 编译。

双端统一为单一干净安装包，默认使用雾凇拼音·全拼；小鹤双拼、模糊音、按键绑定、自定义短语及个人词频可通过控制中心或 WebDAV 云盘自由切换与跨设备同步。

## 核心功能

### 输入与纠错

- **Rime 引擎内置**：雾凇拼音词库、Lua 脚本、OpenCC 简繁转换及方案全部打包，装好即用。
- **万象语法模型按需下载**：从[官方发布页](https://github.com/amzxyz/rime-wanxiang-data/releases/tag/LTS)下载，GitHub 连不上时自动回退 [CNB](https://cnb.cool/amzxyz/rime-wanxiang) 国内镜像；支持前台保活断点续传、SHA-256 校验与一键检查更新。
- **中英文滑行输入**：支持雾凇全拼、小鹤双拼与英文滑行输入，带渐隐锥形轨迹与工具栏实时拼音预览；中文备选词保留在候选栏，英文支持工具栏原地替换，英文词表按真实词频排序（自研 SHARK2 式解码器）。
- **统计邻键纠错**：
  - 全拼与小鹤双拼均采用「触点空间概率模型 + 词频」贝叶斯解码（思路参考 Goodman 2002、Weir et al. CHI 2014、VelociTap CHI 2015），支持单字/多字同时纠错；
  - 在本机持续学习用户每个按键的习惯偏移（支持 WebDAV 云端合并同步），可在「虚拟键盘 → 触摸习惯」查看或重置；
  - 配合 `librime` 整句纠错（`translator/enable_correction`）覆盖长句输入。
- **英文辅助**：支持系统拼写检查自动纠错、句首自动大写、双击空格输入句号及智能「.」「,」后自动空格（自动识别小数、千分位、缩写与网址）。

### 外观与交互

- **Gboard 对齐设计**：Google Sans 字体、Material Symbols 图标、按物理密度与尺寸对齐 Gboard 的固定键盘高度（竖屏 240dp / 横屏 196dp）、胶囊回车键与首排数字角标（兼容大写锁定）。
- **悬浮键盘与动画**：支持停靠 / 悬浮自由拖拽切换（横竖屏独立记忆位置），具备长按弹出放大、面板淡入上浮、翻译栏平滑展开与展开候选栏拼音预览无缝融合外观。
- **液态玻璃效果**：在支持 Android 12+ 跨窗口实时模糊（Cross-Window Blur）的系统上呈现半透明高斯模糊液态玻璃背景；在未开放跨窗口模糊的设备上自动回退为纯净不透明底板，保障按键辨识度（长按弹出栏仍保留磨砂效果），可在「主题」中关闭。
- **工具栏与内嵌面板**：支持长按拖动排序快捷工具栏、撤销/重做滑动选择、双页符号与按住 `?123` 双指/滑动选符、8 列连续滚动表情面板、内嵌实时翻译与本地离线/系统语音输入。
- **暖纸设置界面**：「暖纸 · 液态玻璃」风格卡片界面，支持浅色/深色主题自适应，所有设置项均附带中文说明。

### 跨设备同步与剪贴板

- **WebDAV 双向同步（词库、设置、短语与触摸习惯）**：
  - 预置 **Koofr** 并支持 **Koofr / 坚果云 / 自定义**切换，默认开启每 24 小时后台自动同步；
  - 词频快照按 `<设备号>/*.userdb.txt` 双向合并；
  - 个人设置按平台隔离存储在 `_settings/android/` 与 `_settings/windows/`（`default.custom.yaml`、`double_pinyin_flypy.custom.yaml`、`rime_ice.custom.yaml`），自定义短语（`custom_phrase.txt`、`custom_phrase_double.txt`）在 `_settings/shared/` 两端共用；
  - 冲突按最后修改时间较新者为准并在本地保留备份，禁止空文件或未改动默认配置覆盖云端，拉取后自动重新部署生效；
  - 触摸习惯模型（`_touch_model/touch_model.json`）按样本权重双向合并。
- **跨设备剪贴板与文件传输**：
  - 各设备输入同一个配对码即可互通，内容全程端到端加密；
  - 同一局域网下直连互通文字、图片与文件；
  - **Cloudflare 云中转（可选）**：自己部署一个免费的 Cloudflare Worker（见 [cloudflare/relay](cloudflare/relay/README.md)），各设备填上同一个地址后，不在同一网络也能实时同步剪贴板（约 1 秒送达）；中转只转发密文，看不到内容；局域网与中转同时发送、按条目去重；
  - 中转连不上或没有部署时，剪贴板与文件经 **OneDrive**（`应用/Ifboard` 文件夹）或 WebDAV 加密中转；
  - 支持多设备选设备主动发送文件（手机之间经电脑转发、离线排队续传）、Windows `Alt+V` 全设备剪贴板面板、截图缩略图快捷粘贴与短信验证码自动提取粘贴。

## 编译构建

Android 端需要 JDK 17、Android SDK（platform 36）、NDK `28.0.13004108`、CMake `3.31.6`、[extra-cmake-modules](https://github.com/KDE/extra-cmake-modules) 以及 GNU gettext（`msgfmt`）；Windows 上请在 Git Bash 中运行构建脚本。

```bash
git clone --recurse-submodules https://github.com/Wlaina/Ifboard.git
cd Ifboard

# 准备签名环境变量（或直接在环境中导出 SIGN_KEY_FILE / SIGN_KEY_ALIAS / SIGN_KEY_PWD）
export SIGN_ENV=/path/to/sign.env
export ANDROID_HOME=/path/to/android-sdk
export ECM_DIR=/path/to/ecm/share/ECM/cmake
export RIME_ICE_DIR=/path/to/rime-ice

bash ifboard/build.sh
```

- `ifboard/build.sh` 会拉取校验离线语音原生库、编译 `:plugin:rime`，随后调用 `ifboard/stage-data.sh` 整理 Rime 引擎与雾凇拼音数据并生成 `app/src/main/assets`，最终打出签名 APK。
- 仓库自带全拼方案 `ifboard/data/rime_ice.schema.yaml`，`RIME_ICE_DIR` 缺少该文件时会自动补齐。
- 万象语法模型与离线语音模型均不打进 APK，由应用在运行时按需下载校验。
- 输出路径：`app/build/outputs/apk/release/io.github.wlaina.ifboard-<版本>-arm64-v8a-release.apk`。

Windows 桌面端构建方式见 [windows/README.md](windows/README.md)。

## 许可与致谢

- 源代码沿用上游 [LGPL-2.1-or-later](LICENSE) 协议。
- [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android)、[librime-xcframework](https://github.com/ghostflyby/librime-xcframework)（iOS 版使用）、[fcitx5-rime](https://github.com/fcitx/fcitx5-rime)、[librime](https://github.com/rime/librime)、[librime-octagram](https://github.com/lotem/librime-octagram)
- [雾凇拼音 rime-ice](https://github.com/iDvel/rime-ice)（GPL-3.0，含 `ifboard/data/rime_ice.schema.yaml`）
- [万象语法模型 rime-wanxiang-data](https://github.com/amzxyz/rime-wanxiang-data)（不随 APK 分发，运行时从官方发布页或镜像下载）
- [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（Apache-2.0，离线语音识别引擎）
- 英文词频 `ifboard/data/ifb_en_freq.tsv` 取自 [AOSP LatinIME](https://android.googlesource.com/platform/packages/inputmethods/LatinIME/) `en_US_wordlist`（Apache-2.0，见 `ifboard/data/NOTICE.LatinIME`）
- [Google Sans](https://github.com/googlefonts/googlesans)（SIL OFL 1.1）、[Material Symbols](https://github.com/google/material-design-icons)（Apache-2.0）
- 本项目与 Google、Gboard 无关联；文中提及仅用于描述交互与尺寸参照标准。
