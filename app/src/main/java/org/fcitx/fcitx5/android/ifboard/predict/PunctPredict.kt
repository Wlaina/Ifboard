/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 自动联想的中文语境标点候选。纯本地规则，不写入学习词库，遵循英文标点设定。
 */
package org.fcitx.fcitx5.android.ifboard.predict

/** 根据当前分句的中文语境，给出最贴切的标点候选（按把握从高到低） */
internal object PunctPredict {

    data class Candidate(
        val chinese: String,
        val english: String,
        val level: Char,
        val strong: Boolean = level == 'a'
    ) {
        fun display(englishPunct: Boolean): String = if (englishPunct) english else chinese
    }

    private val QUESTION = Candidate("？", "?", 'a')
    private val EXCLAMATION = Candidate("！", "!", 'a')
    private val EXCLAMATION_B = Candidate("！", "!", 'b')
    private val COLON = Candidate("：", ":", 'a')
    private val PERIOD = Candidate("。", ".", 'a')
    private val PERIOD_B = Candidate("。", ".", 'b')
    private val COMMA = Candidate("，", ",", 'a')
    private val COMMA_B = Candidate("，", ",", 'b')

    private val aNotARegex = Regex("([\\u3400-\\u9fff])不\\1$")
    private val aMeiARegex = Regex("([\\u3400-\\u9fff])没\\1$")
    private val aNotABRegex = Regex("([\\u3400-\\u9fff])不\\1[\\u3400-\\u9fff]$")

    /** 含有这些成分时，即使出现疑问词也多为陈述句 */
    private val nonQuestionMarkers = listOf(
        "不知道", "不清楚", "不明白", "不晓得", "不确定", "忘了", "忘记",
        "不管", "无论", "不论", "任凭",
        "没什么", "没有什么", "不算什么", "不怎么", "没怎么", "没啥", "不咋",
        "没想到", "想不到", "多少有点", "多少有些", "或多或少", "哪里哪里", "哪知道"
    )

    private val nonQuestionEndings = listOf(
        "都行", "都可以", "都好", "都一样", "无所谓", "随便", "没关系",
        "就行", "就好", "都可以的", "都行的", "没问题"
    )

    private val nonQuestionMe = listOf("那么", "这么", "多么", "要么", "怎么", "么么")
    private val nonQuestionNe = listOf("毛呢", "大呢", "花呢")

    private val questionSuffixes = listOf(
        "怎么了", "咋了", "怎么回事", "怎么样", "咋样", "怎样", "怎么办", "咋办",
        "为什么", "为啥", "凭什么", "干什么", "干啥", "干嘛", "干吗", "做什么", "做啥",
        "什么意思", "啥意思", "什么时候", "啥时候", "什么情况", "什么地方",
        "多少钱", "几点", "几号", "几个", "几天", "多久", "多远", "多大", "多高", "多重", "多长",
        "在哪", "在哪里", "在哪儿", "去哪", "去哪里", "去哪儿", "从哪",
        "是谁", "给谁", "找谁", "跟谁", "问谁", "哪位", "哪个", "哪些",
        "有没有", "是不是", "对不对", "行不行", "好不好", "能不能", "会不会", "要不要", "在不在",
        "真的假的", "是真是假", "什么"
    )

    private val questionWords = listOf(
        "怎么", "咋", "为什么", "为啥", "凭什么", "干嘛", "干啥", "干什么",
        "什么", "啥", "哪儿", "哪里", "哪个", "哪些", "哪天", "哪位", "哪家",
        "谁", "几点", "几号", "几个", "几天", "多久", "多少", "多远",
        "难道", "究竟", "到底", "是不是", "有没有", "能不能", "会不会",
        "可不可以", "方不方便", "是否", "何必", "何苦"
    )

    private val politeExclamations = listOf(
        "生日快乐", "新年快乐", "春节快乐", "中秋快乐", "国庆快乐", "节日快乐",
        "周末愉快", "旅途愉快", "一路顺风",
        "非常感谢", "太感谢了", "谢谢你", "谢谢", "多谢", "辛苦了", "恭喜", "祝贺",
        "早安", "晚安", "加油"
    )

    private val strongExclamations = listOf(
        "太好了", "太棒了", "太赞了", "太厉害了", "太牛了", "太绝了", "太酷了", "太美了",
        "太帅了", "太可爱了", "太香了", "太爽了", "太强了", "太惨了", "太难了", "太离谱了", "太夸张了",
        "真棒", "真好", "真厉害", "真牛", "真香", "真不错", "好棒", "好厉害", "好家伙",
        "厉害了", "绝了", "爱了", "服了", "笑死了", "气死了", "吓死了", "累死了",
        "饿死了", "冷死了", "热死了", "困死了", "急死了",
        "完蛋了", "糟糕", "救命", "天哪", "天呐", "我的天", "哇塞", "哈哈哈", "哈哈",
        "注意安全", "小心", "别忘了", "快点", "别闹", "拜托"
    )

    private val colonExampleSuffixes = listOf("例如", "比如", "比如说", "譬如")

    private val colonSuffixes = listOf(
        "如下所示", "具体如下", "总结如下", "原因如下", "步骤如下", "详情如下", "如下",
        "温馨提示", "特别提示", "友情提示", "注意事项"
    )

    private val colonExact = setOf(
        "注意", "提示", "备注", "附注", "说明", "原因", "步骤", "方法", "结论", "总结", "通知", "公告"
    )

    private val apologyExact = setOf("不好意思", "对不起", "抱歉", "打扰了", "麻烦了")

    private val strongCommaExact = setOf(
        "对了", "说实话", "老实说", "讲道理", "换句话说", "总的来说", "总而言之",
        "另外", "此外", "顺便说一句", "首先", "其次", "最后", "总之"
    )

    private val softCommaExact = setOf(
        "其实", "不过", "但是", "可是", "然而", "所以", "因此", "而且", "并且",
        "同时", "反正", "话说", "顺便", "幸好", "还好", "可惜"
    )

    private val replySuffixes = listOf(
        "没事了", "没事", "没关系", "没问题", "知道了", "收到了", "明白了",
        "到家了", "下班了", "出发了", "搞定了", "完成了", "吃完了", "做好了",
        "可以了", "不用了", "不需要", "久等了", "明天见", "回头见", "下次见", "待会见", "一会见"
    )

    private val replyExact = setOf(
        "好的", "好吧", "行吧", "收到", "明白", "了解", "不用谢", "不客气",
        "算了", "罢了", "再见", "拜拜", "回见", "保重", "到了", "睡了",
        "好了", "行了", "对的", "是的", "够了"
    )

    private val sentenceEndSuffixes = listOf("就行", "就好", "而已", "罢了", "可以")

    fun suggest(before: String, committed: String): List<Candidate> {
        val clause = extractClause(before, committed)
        if (clause.isEmpty()) return emptyList()
        if (isQuestion(clause)) return listOf(QUESTION, COMMA_B)
        if (politeExclamations.any { clause.endsWith(it) }) return listOf(EXCLAMATION, PERIOD_B)
        if (isExclamation(clause)) return listOf(EXCLAMATION, COMMA_B)
        if (colonExampleSuffixes.any { clause.endsWith(it) }) return listOf(COLON, COMMA_B)
        if (colonSuffixes.any { clause.endsWith(it) } || clause in colonExact) return listOf(COLON)
        if (clause in apologyExact) return listOf(COMMA, PERIOD_B)
        if (clause in strongCommaExact) return listOf(COMMA)
        if (clause in softCommaExact) return listOf(COMMA_B)
        if (clause == "你好" || clause == "您好") return listOf(COMMA_B, EXCLAMATION_B)
        if (clause in replyExact || replySuffixes.any { clause.endsWith(it) }) return listOf(PERIOD, COMMA_B)
        if (clause.length >= 4) {
            val endsSentence = clause.last() in "了啦吧啊呀哦噢嘛呗" || sentenceEndSuffixes.any { clause.endsWith(it) }
            return if (endsSentence) listOf(PERIOD_B, COMMA_B) else listOf(COMMA_B, PERIOD_B)
        }
        return emptyList()
    }

    /** 截出当前尚未结束的最后一个分句；非汉字结尾时返回空 */
    internal fun extractClause(before: String, committed: String): String {
        if (committed.isEmpty() || !NextWords.isHan(committed.last())) return ""
        if (before.isEmpty() || !NextWords.isHan(before.last())) return ""
        val cut = lastBoundaryIndex(before)
        return before.substring(cut + 1).trim()
    }

    private fun lastBoundaryIndex(s: String): Int {
        for (i in s.length - 1 downTo 0) {
            val c = s[i]
            if (c == '\n' || c == '\r' || c == '\t' || c in "，。！？、；：,!?;:（）()【】[]《》<>“”‘’\"'—…~") {
                return i
            }
            if (c == '.') {
                val prev = s.getOrNull(i - 1)
                val next = s.getOrNull(i + 1)
                val insideToken = prev != null && next != null &&
                    prev.isLetterOrDigit() && !NextWords.isHan(prev) &&
                    next.isLetterOrDigit() && !NextWords.isHan(next)
                if (!insideToken) return i
            }
        }
        return -1
    }

    private fun isQuestion(clause: String): Boolean {
        // 显式疑问尾字/正反问，即使前文含「不知道」等也仍是疑问句（如「你不知道吗」）
        if (clause.length >= 2 && clause.endsWith("吗")) return true
        if (clause.endsWith("了没") || clause.endsWith("了没有")) return true
        if (clause.endsWith("是吧") || clause.endsWith("对吧") || clause.endsWith("没错吧")) return true
        if (isAlternativeQuestion(clause)) return true

        // 含否定/任指转陈述成分时不再按疑问词判问句（如「我不知道怎么回事」「什么都行」）
        if (nonQuestionEndings.any { clause.endsWith(it) }) return false
        if (nonQuestionMarkers.any { clause.contains(it) }) return false

        if (questionSuffixes.any { clause.endsWith(it) }) return true
        if (clause.length >= 2 && clause.endsWith("么") && nonQuestionMe.none { clause.endsWith(it) }) return true
        if (clause.length >= 2 && clause.endsWith("呢") && nonQuestionNe.none { clause.endsWith(it) }) {
            if (clause.length <= 3 || questionWords.any { clause.contains(it) }) return true
        }
        return clause.length >= 3 && questionWords.any { clause.contains(it) }
    }

    private fun isAlternativeQuestion(clause: String): Boolean {
        aNotARegex.find(clause)?.let { if (it.groupValues[1] != "不") return true }
        aMeiARegex.find(clause)?.let { if (it.groupValues[1] != "没") return true }
        aNotABRegex.find(clause)?.let { if (it.groupValues[1] != "不") return true }
        return false
    }

    private fun isExclamation(clause: String): Boolean {
        if (strongExclamations.any { clause.endsWith(it) }) return true
        if (clause.length >= 3 && clause.contains("太") &&
            !clause.contains("不太") && !clause.contains("没太") && clause.endsWith("了")
        ) return true
        if (clause.length >= 3 && clause.first() in "好真多" && clause.last() in "啊呀哇啦") return true
        if (clause.length >= 2 && clause.last() in "哇耶") return true
        return false
    }
}
