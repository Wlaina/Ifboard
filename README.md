# Ifboard Windows 输入引擎

这是 [Ifboard](https://github.com/Wlaina/Ifboard) Windows 版自带的输入引擎，由
[小狼毫 Weasel](https://github.com/rime/weasel) 0.18.0 修改而来（RIME Developers / 式恕堂，GPL-3.0），
核心是 [librime](https://github.com/rime/librime)。

平时不需要单独下载它：安装 Ifboard 时会一起装好、一起更新、一起卸载。

## 和小狼毫的区别

- 名字、图标、输入法标识、进程、管道、注册表都是 Ifboard 自己的，不和官方小狼毫冲突；
- 任务栏「中 / 英」右键菜单只有：打开 Ifboard、立即同步、重新部署、重启输入法；
- 去掉了 WinSparkle 更新弹窗，引擎随 Ifboard 一起更新；
- 安装时把语言列表里旧版 Ifboard 带的小狼毫原位换成 Ifboard。

用户词库和设置仍在 `%APPDATA%\Rime`，`weasel.yaml` / `weasel.custom.yaml` 的文件名也没有变。

## 编译

推送到 `windows-engine` 分支后由 GitHub Actions 编译（见 `.github/workflows/ci.yml`），
产物 `ifboard-engine` 就是安装包里的 `engine` 文件夹。本机编译的方法见 [INSTALL.md](INSTALL.md)。

## 许可

GPL-3.0，见 [LICENSE.txt](LICENSE.txt)。原项目的更新记录见 [CHANGELOG.md](CHANGELOG.md)。
输入方案和词典的致谢名单见[小狼毫原 README](https://github.com/rime/weasel#readme)。
