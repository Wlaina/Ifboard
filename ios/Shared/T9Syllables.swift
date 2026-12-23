import Foundation

/// 九键左侧竖列：把还没锁定的数字串切出可选的拼音音节（与安卓 T9Keyboard 同一张音节表）
public enum T9Syllables {
    /// 空闲时左列显示的常用标点
    public static let punctuation = ["，", "。", "？", "！", "、", "：", "；", "“", "”", "……", "～", "@"]

    public static func digit(for letter: Character) -> Character? {
        switch letter {
        case "a"..."c": return "2"
        case "d"..."f": return "3"
        case "g"..."i": return "4"
        case "j"..."l": return "5"
        case "m"..."o": return "6"
        case "p"..."s": return "7"
        case "t"..."v": return "8"
        case "w"..."z": return "9"
        default: return nil
        }
    }

    public static func digits(for syllable: String) -> String {
        String(syllable.compactMap(digit(for:)))
    }

    /// 开头能切出的音节，长的在前
    public static func match(_ digits: String) -> [String] {
        var out: [String] = []
        for length in stride(from: min(digits.count, 6), to: 0, by: -1) {
            out += byDigits[String(digits.prefix(length))] ?? []
        }
        return out
    }

    /// 编码末尾还没锁定成拼音的那串数字：「ni'426」→「426」
    public static func pendingDigits(in rawInput: String) -> String {
        String(rawInput.reversed().prefix { ("2"..."9").contains($0) }.reversed())
    }

    private static let byDigits = Dictionary(grouping: table.split(separator: " ").map(String.init), by: digits(for:))

    private static let table = """
        a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu ca cai can cang cao \
        ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui \
        chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den deng di dia dian diao die \
        ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fo fou fu ga gai gan \
        gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo ha hai han hang hao he hei hen \
        heng hong hou hu hua huai huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju \
        juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai \
        lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lue lun luo lv \
        ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne \
        nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nue nun nuo nv o ou pa pai pan \
        pang pao pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong \
        qiu qu quan que qun ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo sa sai san sang sao \
        se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui \
        shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie ting tong \
        tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong \
        xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao \
        ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan \
        zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo
        """
}

/// 九键、14 键、18 键的编码不是拼音本身（「64 426」「gao」），输入框里改显示首选候选的拼音
public enum MergedKeyPreedit {
    public static func display(preedit: String?, comment: String?) -> String? {
        guard let preedit, !preedit.isEmpty else { return preedit }
        let pinyin = (comment ?? "").split(whereSeparator: { $0 == " " || $0 == "'" })
        guard !pinyin.isEmpty, pinyin.allSatisfy({ $0.allSatisfy { $0.isLetter && $0.unicodeScalars.first!.value < 0x300 } }) else { return preedit }
        // 前面已经选定的字留着，只换后面的编码
        let chosen = preedit.prefix { !$0.isASCII }
        let codes = preedit.dropFirst(chosen.count).split(whereSeparator: { $0 == " " || $0 == "'" })
        guard !codes.isEmpty else { return preedit }
        // 首选只管前几个音节时，后面的编码照旧跟着
        let rest = codes.dropFirst(pinyin.count)
        return chosen + (pinyin + rest).joined(separator: " ")
    }
}
