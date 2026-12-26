import SwiftUI

/// 常见问题、隐私政策：一问一答的纯文字页（对应安卓 `FaqFragment`、`PrivacyFragment`）
private struct HelpTextView: View {
    struct Item: Identifiable {
        let title: String
        let text: String
        var id: String { title }
    }

    let title: String
    let sections: [(name: String, items: [Item])]

    var body: some View {
        Form {
            ForEach(sections, id: \.name) { section in
                Section(header: SectionTitle(section.name)) {
                    ForEach(section.items) { item in
                        SettingLinkLabel(title: item.title, note: item.text)
                            .padding(.vertical, 2)
                            .warmCardRow()
                    }
                }
            }
        }
        .warmFormStyle()
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct FaqView: View {
    var body: some View {
        HelpTextView(title: "常见问题", sections: [
            ("权限与启用", [
                .init(title: "为什么要打开「允许完全访问」？", text: "不打开也能打字。按键振动、剪贴板、同步、翻译都要它，因为系统规定没有这个权限的键盘不能联网，也不能读剪贴板。"),
                .init(title: "有的输入框里没有 Ifboard？", text: "密码框，还有银行这类不让用第三方键盘的 App，系统会换回自带键盘，这个改不了。"),
                .init(title: "改了设置，键盘上没变？", text: "把键盘收起来再弹出一次。还不行就到「兼容与排查」点「重新读取本机设置」。"),
            ]),
            ("双拼、纠错与滑行输入", [
                .init(title: "滑行输入怎么用更准？", text: "英文直接划过单词的字母，连着划会自动补空格；小鹤双拼依次划过每个字的双拼码（「你好」划 n→i→h→c）。"),
                .init(title: "老是按到旁边的键怎么办？", text: "「按键与纠错」里的「盲打纠正」会按前面的字母猜是哪个键；英文按空格时会改正拼错的词。"),
            ]),
            ("菜单栏与手势", [
                .init(title: "空格键能做什么？", text: "左右滑移动光标，按住再滑可以上下左右移动；打字时左右滑是选候选词，松手上屏。"),
                .init(title: "退格键能做什么？", text: "往左滑连续选中再一起删，往上滑清空输入框。"),
                .init(title: "怎么展开更多候选词？", text: "在候选词那一行往下滑，再往上滑收起。"),
                .init(title: "怎么调整菜单里的磁贴？", text: "打开键盘上的菜单，按住磁贴拖动。"),
            ]),
            ("同步", [
                .init(title: "怎么和电脑、安卓手机互通？", text: "在「关于与帮助」点「新手引导」，一步步连好剪贴板、词库和文件传输。"),
                .init(title: "为什么没到点就同步？", text: "iPhone 不让 App 一直在后台运行。到点没同步的，会在下次打开键盘或 Ifboard 时补上；着急就用控制中心的按钮。"),
            ]),
        ])
    }
}

struct PrivacyView: View {
    var body: some View {
        HelpTextView(title: "隐私政策", sections: [
            ("只留在手机里", [
                .init(title: "打的字和学到的词", text: "输入、候选、学词都在本机完成，不会上传。开了词库同步才会存到您自己的云端。"),
                .init(title: "剪贴板与密码框", text: "剪贴板记录只存在本机。系统在密码框里会换成自带键盘，Ifboard 看不到您输入的密码。"),
            ]),
            ("只有这些时候会联网", [
                .init(title: "词库、设置和剪贴板同步", text: "只有您自己设置了同步才会联网，连的是您自己的 Cloudflare、自建中继、WebDAV 服务器或 OneDrive。剪贴板和文件在发出前就已加密，别人看不到内容。"),
                .init(title: "翻译", text: "只有打开翻译栏打字时，那句话才会发给您选的翻译服务。填了自己的接口才会连那个接口。"),
                .init(title: "检查更新与下载词典", text: "向 GitHub 检查新版本、下载语言词典；语法模型从 GitHub 或作者的国内镜像下载。都不带任何设备标识。"),
            ]),
            ("源代码公开", [
                .init(title: "任何人都能检查", text: "Ifboard 的全部源代码都公开在 GitHub（Wlaina/Ifboard），使用 LGPL-2.1 协议。词库来自雾凇拼音（GPL-3.0）和万象拼音（CC BY 4.0）。"),
            ]),
        ])
    }
}
