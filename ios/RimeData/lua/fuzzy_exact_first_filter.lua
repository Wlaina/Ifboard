-- 模糊音「原音优先」滤镜（对应 1.7.5 模糊音不抢首位，默认关闭）。
-- 放在 corrector 之前运行，直接读取 script_translator 生成的 ［全拼拼音］ 注释，
-- 开启选项 fuzzy_exact_first 后，把顶部窗口内精确匹配所按拼音的候选提到模糊音候选前面。

local M = {}

local WINDOW_SIZE = 24

-- 各双拼方案的平翘舌声母键与前后鼻音韵母键（与对应 schema.yaml 对齐）
local DP_MAPS = {
    double_pinyin_flypy = {
        zh = "v", ch = "i", sh = "u",
        en = "f", eng = "g", ["in"] = "b", ing = "k",
    },
    double_pinyin = {
        zh = "v", ch = "i", sh = "u",
        en = "f", eng = "g", ["in"] = "n", ing = "y",
    },
    double_pinyin_mspy = {
        zh = "v", ch = "i", sh = "u",
        en = "f", eng = "g", ["in"] = "n", ing = ";",
    },
    double_pinyin_sogou = {
        zh = "v", ch = "i", sh = "u",
        en = "f", eng = "g", ["in"] = "n", ing = ";",
    },
    double_pinyin_abc = {
        zh = "a", ch = "e", sh = "v",
        en = "h", eng = "g", ["in"] = "c", ing = "y",
    },
    double_pinyin_ziguang = {
        zh = "u", ch = "a", sh = "i",
        en = "w", eng = "t", ["in"] = "y", ing = ";",
    },
    double_pinyin_jiajia = {
        zh = "v", ch = "u", sh = "i",
        en = "r", eng = "t", ["in"] = "l", ing = "q",
    },
}

local function base_schema_id(schema_id)
    local core = schema_id or ""
    core = core:gsub("_f[01][01][01]$", "")
    core = core:gsub("_exp$", "")
    return core
end

local function is_merged_key(base_id)
    return base_id == "t9" or base_id == "ifb_pinyin_14" or base_id == "ifb_pinyin_18"
end

local function normalize_letters(s)
    return (s or ""):lower():gsub("[^a-z]", "")
end

local function split_syllables(pinyin)
    local list = {}
    for syl in (pinyin or ""):lower():gmatch("[a-z]+") do
        list[#list + 1] = syl
    end
    return list
end

local function matches_dp_syllable(pair, syl, map)
    if #pair ~= 2 then
        return true
    end
    local k1 = pair:sub(1, 1)
    local k2 = pair:sub(2, 2)
    -- 检查平翘舌声母（zh/z, ch/c, sh/s）
    local init2 = syl:sub(1, 2)
    local init1 = syl:sub(1, 1)
    if init2 == "zh" and k1 ~= map.zh then return false end
    if init2 == "ch" and k1 ~= map.ch then return false end
    if init2 == "sh" and k1 ~= map.sh then return false end
    if init1 == "z" and init2 ~= "zh" and k1 ~= "z" then return false end
    if init1 == "c" and init2 ~= "ch" and k1 ~= "c" then return false end
    if init1 == "s" and init2 ~= "sh" and k1 ~= "s" then return false end
    -- 检查前后鼻音韵母（en/eng, in/ing）
    local tail3 = syl:sub(-3)
    local tail2 = syl:sub(-2)
    if tail3 == "eng" and k2 ~= map.eng then return false end
    if tail2 == "en" and tail3 ~= "eng" and tail3 ~= "ien" and tail3 ~= "uen" and k2 ~= map.en then return false end
    if tail3 == "ing" and k2 ~= map.ing then return false end
    if tail2 == "in" and tail3 ~= "ing" and k2 ~= map["in"] then return false end
    return true
end

local function is_exact_dp(typed_raw, pinyin, map)
    local code = (typed_raw or ""):lower():gsub("[^a-z;]", "")
    local syls = split_syllables(pinyin)
    if #syls == 0 or #code < #syls * 2 then
        return false
    end
    for i = 1, #syls do
        local pair = code:sub((i - 1) * 2 + 1, i * 2)
        if not matches_dp_syllable(pair, syls[i], map) then
            return false
        end
    end
    return true
end

function M.init(env)
    local sid = env.engine.schema.schema_id
    local base = base_schema_id(sid)
    env.base_id = base
    env.is_merged = is_merged_key(base)
    env.dp_map = DP_MAPS[base]
end

function M.func(input, env)
    local ctx = env.engine.context
    if env.is_merged or not ctx:get_option("fuzzy_exact_first") then
        for cand in input:iter() do
            yield(cand)
        end
        return
    end

    local full_input = ctx.input or ""
    if #full_input == 0 then
        for cand in input:iter() do
            yield(cand)
        end
        return
    end

    local exact = {}
    local fuzzy = {}
    local count = 0
    local flushed = false

    local function flush_buffer()
        if flushed then return end
        flushed = true
        for i = 1, #exact do
            yield(exact[i])
        end
        for i = 1, #fuzzy do
            yield(fuzzy[i])
        end
    end

    for cand in input:iter() do
        if count < WINDOW_SIZE then
            count = count + 1
            local pinyin = cand.comment and cand.comment:match("^［(.-)］$")
            if pinyin and #pinyin > 0 then
                local seg = full_input:sub((cand.start or 0) + 1, cand._end or #full_input)
                local matched
                if env.dp_map then
                    matched = is_exact_dp(seg, pinyin, env.dp_map)
                else
                    matched = normalize_letters(seg) == normalize_letters(pinyin)
                end
                if matched then
                    exact[#exact + 1] = cand
                else
                    fuzzy[#fuzzy + 1] = cand
                end
            else
                -- 非拼音翻译器（如英文、日期、自定义短语）保留在原音队列中
                exact[#exact + 1] = cand
            end
        else
            flush_buffer()
            yield(cand)
        end
    end

    flush_buffer()
end

return M
