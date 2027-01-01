<p align="center">
  <img src="docs/images/icon-if.png" width="88" height="88" alt="Ifboard 的 If 图标">&nbsp;&nbsp;
  <img src="docs/images/icon-keyboard.svg" width="88" height="88" alt="Ifboard 的键盘图标">
</p>

<h1 align="center">Ifboard</h1>

<p align="center">一款开源、无广告的中文输入法。支持离线输入、自定义键盘和多设备同步。</p>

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

- **输入与纠错**　支持全拼、双拼、九键、注音、仓颉、五笔、笔画等方案。Android 还支持多语言键盘、中英文滑行输入和邻键纠错。
- **方案与词库**　可选雾凇拼音或万象词库，按需下载语法模型。Android 和 Windows 支持按包管理导入的方案，也可自行设置模糊音是否优先显示原音。
- **键盘与候选窗**　Android 可调整按键布局、滑动手势和候选字号。Windows 可导入小狼毫皮肤，选择在输入框或候选窗内显示拼音。
- **语音、手写与翻译**　Android 支持离线语音识别、手写输入和离线翻译，也可配置在线服务。
- **多设备同步**　支持同步剪贴板、词库和设置，以及传输文件和截图。可用功能因平台和同步方式而异。

## 隐私与联网

日常打字、词频学习和离线识别在本机完成。使用在线语音识别或在线翻译时，相应的音频或文本会发送至所选服务。下载词库、模型和检查更新也需要联网。

开启同步后，所选内容会在设备间传输。Android 的隐私模式可暂停词库学习、剪贴板记录和同步。

## 安装

| 平台 | 安装文件 | 使用说明 |
|---|---|---|
| Android | `Ifboard-<版本>-arm64-v8a.apk` | 首次打开时，按引导启用并切换至 Ifboard。 |
| Windows | `Ifboard-Windows-Setup-<版本>.exe` | 安装包包含输入引擎和控制中心。详见 [Windows 使用说明](windows/README.md)。 |
| iPhone / iPad（测试版） | `Ifboard-iOS-<版本>-unsigned.ipa` | 需自行签名。安装后，在「设置 → 通用 → 键盘 → 键盘」中添加 Ifboard。同步剪贴板需开启「允许完全访问」。 |

前往 [下载页](https://github.com/Wlaina/Ifboard/releases) 选择对应平台的安装文件。各平台独立更新，最新版本可能不同。Android 和 Windows 可直接覆盖安装，无需先卸载。

## 多设备同步

在第一台设备上打开「同步与传输 → 同步设置向导」，选择同步方式。其他设备可扫码配对，也可粘贴配对信息。请勿公开配对码或二维码。

| 方式 | 使用条件 |
|---|---|
| Cloudflare | 使用个人 Cloudflare 账号，通过向导部署。详见[云中转说明](cloudflare/relay/README.md)。 |
| [自建中继服务器](server/README.md) | 需要自有服务器和 Ifboard 1.7.4 或更高版本。 |
| OneDrive | 使用 Microsoft 账号登录。 |
| WebDAV | 可使用坚果云、Koofr 或自建服务。 |
| 局域网 | 无需账号。设备连接同一 Wi-Fi 后，可同步剪贴板和传输文件。 |

从 1.7.6 起，**手动导入的词库**可单独开启云同步或备份，两项默认关闭。这类词库仅在 Android 设备之间或 Windows 电脑之间同步。开启同步后，删除操作也会同步到其他设备。

## 常见问题

<details>
<summary>如何选择词库和语法模型？</summary>

默认使用雾凇拼音。需要更多人名、地名时，可下载万象词库。切换词库会保留已学习的词语。

语法模型用于改善整句候选排序，可选万象模型（约 366 MB）或 Qwen 小模型（约 20 MB）。不下载也可正常输入。
</details>

<details>
<summary>如何恢复 1.7.5 的模糊音排序？</summary>

在「模糊音」中开启「原音优先」。从 1.7.6 起，该选项默认关闭，模糊音候选不再固定排在原音候选之后。已选择的模糊音组会保留。
</details>

<details>
<summary>Android 上无法从键盘打开设置怎么办？</summary>

部分系统会限制应用从后台打开页面。请在系统的应用权限设置中检查 Ifboard 的「后台弹出界面」权限。部分系统还可在「全面屏键盘优化」中选择「多功能键盘」，显示系统底部功能栏。
</details>

<details>
<summary>配对信息泄露后如何处理？</summary>

请在「同步与传输」中重新生成配对码。提交反馈时，请遮挡配对码、二维码和账号信息。
</details>

<details>
<summary>Windows 游戏中无法正常输入怎么办？</summary>

部分游戏会限制第三方输入法。可按 `Win + 空格` 切换到系统键盘，退出游戏后再切回 Ifboard。
</details>

## 问题反馈

请在 [GitHub Issues](https://github.com/Wlaina/Ifboard/issues) 中说明系统版本、Ifboard 版本、复现步骤和预期结果。涉及候选排序时，请附上输入方案和按键顺序，例如「小鹤双拼，输入 `nfbunf`，预期首选为『能不能』」。

通常无需提供设备型号。提交截图或录屏前，请遮挡通知、账号、设备名称和私人输入内容。

## 编译

见 [编译说明](docs/BUILD.md)。

## 许可与致谢

安卓版基于 [Fcitx5 for Android（小企鹅输入法）](https://github.com/fcitx5-android/fcitx5-android) 0.1.3 开发，Windows 版的输入引擎由 [小狼毫](https://github.com/rime/weasel) 修改而来（GPL-3.0，源码在 [`windows-engine` 分支](https://github.com/Wlaina/Ifboard/tree/windows-engine)），iPhone 版使用 Rime 引擎。感谢这些开源项目。

- 感谢 [@Lewsol](https://github.com/Lewsol) 贡献自建中继服务器、候选字号调整、按键位置交换和语音标点替换功能。
- Qwen 小语法模型和「参考刚打的字」开关由 [@LIPiston](https://github.com/LIPiston) 推荐，并分享了测试结果。
- 源代码使用 [LGPL-2.1-or-later](LICENSE) 协议（与原项目相同）。
- [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android)、[librime-xcframework](https://github.com/ghostflyby/librime-xcframework)（iOS 版使用）、[fcitx5-rime](https://github.com/fcitx/fcitx5-rime)、[librime](https://github.com/rime/librime)、[librime-octagram](https://github.com/lotem/librime-octagram)
- [雾凇拼音 rime-ice](https://github.com/iDvel/rime-ice)（GPL-3.0，含 `ifboard/data/rime_ice.schema.yaml`）
- [万象词库 rime-wanxiang](https://github.com/amzxyz/rime-wanxiang)、[万象语法模型 rime-wanxiang-data](https://github.com/amzxyz/rime-wanxiang-data)、[LufsX/rime](https://github.com/LufsX/rime) 的 Qwen 语法模型（不随安装包分发，由应用下载）
- [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（Apache-2.0，离线语音识别引擎）
- [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) 的 PP-OCRv6 小号识别模型（Apache-2.0，手写认字用，不随安装包分发，由应用下载；字表 `handwriting_chars.txt` 取自它的配置）、[ONNX Runtime](https://github.com/microsoft/onnxruntime)（MIT）
- [browsermt/bergamot-translator](https://github.com/browsermt/bergamot-translator)（MPL-2.0，离线翻译引擎，用 `ifboard/offline-translate/build.sh` 从官方源码编译）、[Mozilla 翻译模型](https://github.com/mozilla/translations)（MPL-2.0，不随安装包分发，由应用从 Mozilla 服务器下载）
- 联想词表 `ifboard/predict/predict.dat` 用 [librime-predict](https://github.com/rime/librime-predict) 的统计数据（BSD-3-Clause）、雾凇词库和 [OpenCC](https://github.com/BYVoid/OpenCC)（Apache-2.0）生成
- 英文词频 `ifboard/data/ifb_en_freq.tsv` 取自 [AOSP LatinIME](https://android.googlesource.com/platform/packages/inputmethods/LatinIME/) `en_US_wordlist`（Apache-2.0，见 `ifboard/data/NOTICE.LatinIME`）
- [Google Sans](https://github.com/googlefonts/googlesans)（SIL OFL 1.1）、[Material Symbols](https://github.com/google/material-design-icons)（Apache-2.0）
- [ZXing](https://github.com/zxing/zxing)（Apache-2.0，安卓版生成和识别配对二维码）、[QRCoder](https://github.com/Shane32/QRCoder)（MIT，Windows 版生成配对二维码）
- 本项目与 Google、Gboard 无关联；文中提及仅用于描述交互与尺寸参照标准。
