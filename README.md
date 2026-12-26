<p align="center">
  <img src="docs/images/icon-if.png" width="88" height="88" alt="Ifboard 的 If 图标">&nbsp;&nbsp;
  <img src="docs/images/icon-keyboard.svg" width="88" height="88" alt="Ifboard 的键盘图标">
</p>

<h1 align="center">Ifboard</h1>

<p align="center">手机和电脑通用的中文输入法。开源，无广告，不上传输入内容。</p>

<p align="center">Android · Windows · iPhone / iPad（测试版）</p>

<p align="center">
  <a href="https://github.com/Wlaina/Ifboard/releases/latest"><b>下载最新版</b></a>
  · <a href="#安装">安装</a>
  · <a href="#多设备同步">多设备同步</a>
  · <a href="#常见问题">常见问题</a>
</p>

<p align="center">
  <img src="docs/images/keyboard.png" width="31%" alt="浅色页面上的键盘">
  <img src="docs/images/keyboard-dark.png" width="31%" alt="键盘颜色跟随深色页面">
  <img src="docs/images/settings.png" width="31%" alt="设置">
</p>

## 功能

- **输入方案**：全拼、双拼、九键、注音、仓颉、五笔、笔画等，另有英文和近 30 种语言。各平台支持的方案不同，安卓最全。
- **纠错与滑行**：按偏时根据前后文纠正，手机上中英文都能滑行输入。
- **词库**：雾凇拼音或万象词库，可选语法模型。学到的词可以查看和删除；安卓可以打开自动联想，接着猜下一个词。
- **候选**：电脑上按 ↓ 可以展开更多候选词，用方向键或数字键选。
- **外观**：键盘颜色可跟随当前应用，主色可调；横屏可左右分开，或加一块数字键（安卓）。皮肤可以导入和导出（安卓）；iPad 使用和系统键盘相近的排法。
- **语音、手写和翻译**（安卓）：语音可离线识别，也可以按住空格说话；手写支持手指和手写笔；翻译可在线、离线，或使用自己的接口。
- **多设备同步**：剪贴板、截图、文件、词库和设置，发出前加密。
- **隐私**：安卓可以打开隐私模式，不记词、不记剪贴板，也不同步。打字、学词、离线语音、离线翻译和手写认字都在本机完成。只有同步、下载、翻译、检查更新等功能会联网。

## 安装

| 系统 | 文件 | 下载 |
|---|---|---|
| Android | `Ifboard-<版本>-arm64-v8a.apk` | [最新版](https://github.com/Wlaina/Ifboard/releases/latest) |
| Windows | `Ifboard-Windows-Setup-<版本>.exe` | [所有版本](https://github.com/Wlaina/Ifboard/releases) |
| iPhone / iPad（测试版） | `Ifboard-iOS-<版本>-unsigned.ipa` | [所有版本](https://github.com/Wlaina/Ifboard/releases) |

各平台不一定同时更新。Windows 和 iPhone 请在「所有版本」里找最近一个带对应文件的版本。

<!-- 国内网盘：填好链接后去掉这行注释的头尾就会显示
从 GitHub 下载太慢的话，也可以用国内网盘：[网盘名](链接)（提取码：xxxx）。网盘里的文件和 GitHub 上的一样，更新可能晚一点。
-->

- **Android**：首次打开有新手引导。小米、vivo 等手机上，如果键盘上的按钮没反应，请允许「后台弹出界面」。小米、红米可以在系统设置的「全面屏键盘优化」里选「多功能键盘」，显示系统自带的底部功能条。
- **Windows**：双击安装，详见 [Windows 说明](windows/README.md)。
- **iPhone**：需要用 Sideloadly 或 SideStore 自行签名。安装后在「设置 → 通用 → 键盘 → 键盘」里添加 Ifboard；同步剪贴板需要打开「允许完全访问」。

## 多设备同步

在「同步与传输 → 同步设置向导」里设置第一台设备，其他设备粘贴配对信息即可。

| 方式 | 说明 |
|---|---|
| **Cloudflare**（推荐） | 速度最快，使用自己的免费账号，由向导部署 |
| **OneDrive** | 登录微软账号即可 |
| **WebDAV** | Koofr、坚果云或自建服务器 |
| **同一个 Wi-Fi** | 不用账号，只同步剪贴板和文件 |

手动部署和原理见 [云中转说明](cloudflare/relay/README.md)。

## 常见问题

<details>
<summary>雾凇词库和万象词库选哪个？</summary>

默认的雾凇够日常使用。万象收录的人名、地名更多，需另外下载约 26 MB。两者可以随时切换，学过的词会保留。
</details>

<details>
<summary>要不要下载语法模型？</summary>

它能提高整句的准确率，约 400 MB。不下载也能正常使用。
</details>

<details>
<summary>配对信息能发给别人吗？</summary>

不能。拿到它的人可以看到同步的内容。如果已经泄露，请在「同步与传输」里生成新的配对码。
</details>

<details>
<summary>更新后要重新设置吗？</summary>

不用。直接覆盖安装，设置、词库和模型都会保留。
</details>

问题反馈：[Issues](https://github.com/Wlaina/Ifboard/issues)，请写明设备型号和 Ifboard 版本。

## 编译

见 [编译说明](docs/BUILD.md)。

## 许可与致谢

安卓版基于 [Fcitx5 for Android（小企鹅输入法）](https://github.com/fcitx5-android/fcitx5-android) 0.1.3 开发，Windows 版的输入引擎由 [小狼毫](https://github.com/rime/weasel) 修改而来（GPL-3.0，源码在 [`windows-engine` 分支](https://github.com/Wlaina/Ifboard/tree/windows-engine)），iPhone 版使用 Rime 引擎。感谢这些开源项目。

- 源代码使用 [LGPL-2.1-or-later](LICENSE) 协议（与原项目相同）。
- [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android)、[librime-xcframework](https://github.com/ghostflyby/librime-xcframework)（iOS 版使用）、[fcitx5-rime](https://github.com/fcitx/fcitx5-rime)、[librime](https://github.com/rime/librime)、[librime-octagram](https://github.com/lotem/librime-octagram)
- [雾凇拼音 rime-ice](https://github.com/iDvel/rime-ice)（GPL-3.0，含 `ifboard/data/rime_ice.schema.yaml`）
- [万象词库 rime-wanxiang](https://github.com/amzxyz/rime-wanxiang)、[万象语法模型 rime-wanxiang-data](https://github.com/amzxyz/rime-wanxiang-data)（不随安装包分发，由应用下载）
- [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（Apache-2.0，离线语音识别引擎）
- [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) 的 PP-OCRv6 小号识别模型（Apache-2.0，手写认字用，不随安装包分发，由应用下载；字表 `handwriting_chars.txt` 取自它的配置）、[ONNX Runtime](https://github.com/microsoft/onnxruntime)（MIT）
- [browsermt/bergamot-translator](https://github.com/browsermt/bergamot-translator)（MPL-2.0，离线翻译引擎，用 `ifboard/offline-translate/build.sh` 从官方源码编译）、[Mozilla 翻译模型](https://github.com/mozilla/translations)（MPL-2.0，不随安装包分发，由应用从 Mozilla 服务器下载）
- 联想词表 `ifboard/predict/predict.dat` 用 [librime-predict](https://github.com/rime/librime-predict) 的统计数据（BSD-3-Clause）、雾凇词库和 [OpenCC](https://github.com/BYVoid/OpenCC)（Apache-2.0）生成
- 英文词频 `ifboard/data/ifb_en_freq.tsv` 取自 [AOSP LatinIME](https://android.googlesource.com/platform/packages/inputmethods/LatinIME/) `en_US_wordlist`（Apache-2.0，见 `ifboard/data/NOTICE.LatinIME`）
- [Google Sans](https://github.com/googlefonts/googlesans)（SIL OFL 1.1）、[Material Symbols](https://github.com/google/material-design-icons)（Apache-2.0）
- 本项目与 Google、Gboard 无关联；文中提及仅用于描述交互与尺寸参照标准。
