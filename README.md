<h1 align="center">Ifboard</h1>

<p align="center">手机和电脑通用的中文输入法。开源，没有广告，不上传你打的字。</p>

<p align="center">Android · Windows · iPhone / iPad（测试版）</p>

<p align="center">
  <a href="https://github.com/Wlaina/Ifboard/releases/latest"><b>下载最新版</b></a>
  · <a href="#安装">安装</a>
  · <a href="#多设备同步">多设备同步</a>
  · <a href="#常见问题">常见问题</a>
</p>

<p align="center">
  <img src="docs/images/keyboard.png" width="30%" alt="键盘">
  <img src="docs/images/settings.png" width="30%" alt="设置">
  <img src="docs/images/sync.png" width="30%" alt="同步向导">
</p>

## 它能做什么

Ifboard 想做的是：在哪台设备上打字，手感和词都一样；在一台设备上复制的东西，另一台马上能用。

- **打字**：全拼和 7 种双拼；安卓和电脑还有形码（墨奇音形），安卓另有九键、14 键、18 键，都能开模糊音；注音、仓颉、速成、五笔、笔画按需下载，各有自己的键盘。手机上中英文都能滑行输入。
- **点不准也没关系**：手指按偏了，键盘会按前后文猜你想按哪个键，中文、英文都有效。
- **越用越顺手**：会学你常打的词，学到的词能查看、搜索和删除；不想要的候选长按就能忘掉。
- **两套词库可选**：默认雾凇拼音，也可以换成词更多的万象词库；可选下载语法模型，让整句更准。
- **多种语言**：英文有 QWERTY、Colemak、ClearFlow 等布局，另有匈牙利语、德语等近 30 种语言，用哪个就下载哪个（手机）。日语、韩语和越南语 Telex 目前只有安卓版有。
- **多设备互通**：手机复制，电脑直接粘贴；手机截图和固定的剪贴板条目也会同步。词库、设置和文件也能互传，内容在发出前加密。
- **隐私**：打字、学词、离线语音和手写认字都在本机完成。只有你打开的功能才会联网，例如同步、下载词库、翻译和检查更新。
- **好看也合群**：键盘颜色可以跟着正在用的应用变，主色能自己调；手机横屏时可以左右分开，或在旁边放一块数字键（安卓）。
- **顺手的小功能**：单手和悬浮键盘、剪贴板历史（保留多久自己定）、内嵌翻译、离线语音、手写、短信验证码一键粘贴、按住空格上下左右移动光标、给字母键设上滑、下滑快捷动作。
- **电脑上也一样好用**：Windows 版一个安装包装好输入法和控制中心，`Alt+V` 打开所有设备的剪贴板，快捷键都能自己改，候选栏的选词和翻页按键可以按习惯设置。
- **一键检查更新**：软件、词库和模型一起查，查完顺便同步一次。

## 安装

| 系统 | 下载哪个文件 | 说明 |
|---|---|---|
| Android | `Ifboard-<版本>-arm64-v8a.apk` | 适合近几年的手机和平板 |
| Windows | `Ifboard-Windows-Setup-<版本>.exe` | 双击安装，详见 [Windows 说明](windows/README.md) |
| iPhone / iPad（测试版） | `Ifboard-iOS-<版本>-unsigned.ipa` | 要用 Sideloadly 或 SideStore 自己签名 |

都在 [最新版](https://github.com/Wlaina/Ifboard/releases/latest) 的下载区。iPhone 测试版不是每次都跟着更新，请到 [所有版本](https://github.com/Wlaina/Ifboard/releases) 里找带 ipa 附件的那一版。

**Android 第一次打开**会有新手引导，带你启用键盘、选打字方式和词库，不确定的地方保持默认就好。
小米、vivo 等手机如果点键盘上的按钮没反应，请按提示允许「后台弹出界面」。

**iPhone** 装好后到「设置 → 通用 → 键盘 → 键盘」里添加 Ifboard，并打开「允许完全访问」，同步剪贴板要用到它。

## 多设备同步

打开「同步与传输 → 同步设置向导」，跟着做大约 5 分钟。第一台设备设好以后，其他设备只要粘贴一串配对信息。

| 方式 | 适合 |
|---|---|
| **Cloudflare**（推荐） | 想要最快。用你自己的免费账号，向导会替你部署好 |
| **OneDrive** | 有微软账号，登录就能用 |
| **WebDAV**（Koofr、坚果云、自己搭的服务器） | 网络打不开 Cloudflare，或者想把数据放在自己选的地方 |
| **同一个 Wi-Fi** | 只在家里互传剪贴板和文件，不用注册账号，词库和设置不会同步 |

还可以再设一个备用方式，主同步连不上时自动改走它。中转服务器只经手加密后的剪贴板和文件，看不到内容。
想手动部署或了解原理，看 [云中转说明](cloudflare/relay/README.md)。

## 常见问题

<details>
<summary>雾凇词库和万象词库选哪个？</summary>

默认的雾凇就够用。万象词更多，人名地名更全，要另外下载约 26 MB。随时能换，学过的词不会丢。
</details>

<details>
<summary>要不要下载语法模型？</summary>

它让整句打字更准，大约 400 MB。空间够、常打长句就下载；不下载也能正常用。
</details>

<details>
<summary>配对信息能发给别人吗？</summary>

不能。拿到它的人能看到你同步的内容，只发给自己的设备。不小心发出去了，就在「同步与传输」里生成新的配对码。
</details>

<details>
<summary>更新后要重新设置吗？</summary>

不用。直接安装新版本，设置、词库和下载过的模型都会保留。
</details>

遇到问题请到 [Issues](https://github.com/Wlaina/Ifboard/issues) 反馈，写上手机型号和 Ifboard 版本。

## 自己编译

见 [编译说明](docs/BUILD.md)。

## 许可与致谢

Ifboard 的安卓版最初从 [Fcitx5 for Android（小企鹅输入法）](https://github.com/fcitx5-android/fcitx5-android) 0.1.3 分出来，之后加入了大量自己的功能和界面：设置、新手引导、多设备同步、盲打纠错、滑行输入、剪贴板等，现在已经和原版有很大不同。电脑版的输入引擎由 [小狼毫](https://github.com/rime/weasel) 修改而来（GPL-3.0，源码在 [`windows-engine` 分支](https://github.com/Wlaina/Ifboard/tree/windows-engine)），iPhone 版直接使用 Rime 引擎。没有这些开源项目就没有 Ifboard，谢谢它们。

- 源代码使用 [LGPL-2.1-or-later](LICENSE) 协议（与原项目相同）。
- [fcitx5-android](https://github.com/fcitx5-android/fcitx5-android)、[librime-xcframework](https://github.com/ghostflyby/librime-xcframework)（iOS 版使用）、[fcitx5-rime](https://github.com/fcitx/fcitx5-rime)、[librime](https://github.com/rime/librime)、[librime-octagram](https://github.com/lotem/librime-octagram)
- [雾凇拼音 rime-ice](https://github.com/iDvel/rime-ice)（GPL-3.0，含 `ifboard/data/rime_ice.schema.yaml`）
- [万象词库 rime-wanxiang](https://github.com/amzxyz/rime-wanxiang)、[万象语法模型 rime-wanxiang-data](https://github.com/amzxyz/rime-wanxiang-data)（不随安装包分发，由应用下载）
- [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（Apache-2.0，离线语音识别引擎）
- [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) 的 PP-OCRv6 小号识别模型（Apache-2.0，手写认字用，不随安装包分发，由应用下载；字表 `handwriting_chars.txt` 取自它的配置）、[ONNX Runtime](https://github.com/microsoft/onnxruntime)（MIT）
- [browsermt/bergamot-translator](https://github.com/browsermt/bergamot-translator)（MPL-2.0，离线翻译引擎，用 `ifboard/offline-translate/build.sh` 从官方源码编译）、[Mozilla 翻译模型](https://github.com/mozilla/translations)（MPL-2.0，不随安装包分发，由应用从 Mozilla 服务器下载）
- 英文词频 `ifboard/data/ifb_en_freq.tsv` 取自 [AOSP LatinIME](https://android.googlesource.com/platform/packages/inputmethods/LatinIME/) `en_US_wordlist`（Apache-2.0，见 `ifboard/data/NOTICE.LatinIME`）
- [Google Sans](https://github.com/googlefonts/googlesans)（SIL OFL 1.1）、[Material Symbols](https://github.com/google/material-design-icons)（Apache-2.0）
- 本项目与 Google、Gboard 无关联；文中提及仅用于描述交互与尺寸参照标准。
