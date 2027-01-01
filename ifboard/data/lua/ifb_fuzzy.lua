-- Ifboard: 模糊音「原音优先」排序过滤器（安卓与 Windows 共用）
--
-- 默认关闭：不强制降权，由 Rime 按词频与语言模型自然排序，原有模糊音组仍正常生效。
-- 开启「原音优先」后（用户目录存在 ifb_fuzzy_prefer_original 标记文件，或方案显式配置
-- ifb_fuzzy/prefer_original: true）：对照候选自己的读音和打的编码，让读音对得上的先出几个，
-- 模糊来的紧跟着，保留旧强制排序行为。
-- 没开模糊音时原样放过。
--
-- 用法：engine/filters 最前面加 lua_filter@*ifb_fuzzy（要赶在 corrector 清掉拼音注释、ifb_spell 换掉编码之前）

local KEEP = 3    -- 单字：读音对得上的先出几个
local KEEP_WORD = 1 -- 词语：打全了还对得上的多半是生僻词，只让一个，「湖南」「你好」不会被压太远
local LIMIT = 100 -- 往后最多看几个候选
local PREFER_ORIGINAL_FLAG = "ifb_fuzzy_prefer_original"
local PREFER_ORIGINAL_KEY = "ifb_fuzzy/prefer_original"

-- 规则由 RimeFuzzy.kt 和 RimeConfigService.cs 写进方案，每组的两条总是一起出现，认其中一条就够；旧写法也认
local RULES = {
  ["derive/^([zcs])h/$1/"] = { "z", "c", "s" },
  ["derive/^zh/z/"] = { "z" },
  ["derive/^ch/c/"] = { "c" },
  ["derive/^sh/s/"] = { "s" },
  ["derive/^l/n/"] = { "nl" },
  ["derive/^f/h/"] = { "fh" },
  ["derive/^l/r/"] = { "rl" },
  ["derive/(^|[^iu])ang$/$1an/"] = { "an" },
  ["derive/ang$/an/"] = { "an" },
  ["derive/eng$/en/"] = { "en" },
  ["derive/ing$/in/"] = { "in" },
  ["derive/iang$/ian/"] = { "ian" },
  ["derive/^([gkhzcs]h?)uang$/$1uan/"] = { "uan" },
  ["derive/uang$/uan/"] = { "uan" },
}

-- 每组里反方向的那条。换算双拼编码时，两个方向都要跳过
local BACK = {}
for _, rule in ipairs({
  "derive/^([zcs])([^h])/$1h$2/", "derive/^z([^h])/zh$1/", "derive/^c([^h])/ch$1/", "derive/^s([^h])/sh$1/",
  "derive/^n/l/", "derive/^h/f/", "derive/^r/l/",
  "derive/(^|[^iu])an$/$1ang/", "derive/an$/ang/", "derive/en$/eng/", "derive/in$/ing/", "derive/ian$/iang/",
  "derive/^([gkhzcs]h?)uan$/$1uang/", "derive/uan$/uang/",
}) do BACK[rule] = true end

local DIGITS = {}
for d, s in pairs({ ["2"] = "abc", ["3"] = "def", ["4"] = "ghi", ["5"] = "jkl", ["6"] = "mno", ["7"] = "pqrs", ["8"] = "tuv", ["9"] = "wxyz" }) do
  for ch in s:gmatch(".") do DIGITS[ch] = d end
end

--- 同一个音的两种写法算一种
local function canon(s)
  return (s:gsub("^([nl])ue$", "%1ve"):gsub("^([jqxy])v", "%1u"))
end

--- 开着这些组时，一个读音还可能被打成什么（不含它自己）
local function variants(on, syl)
  local ini, fin = syl:match("^([zcs]h)(.*)$")
  if not ini then ini, fin = syl:match("^([bpmfdtnlgkhjqxrzcsyw]?)(.*)$") end
  local inis, fins = { ini }, { fin }
  local function add(list, s)
    for _, x in ipairs(list) do if x == s then return end end
    list[#list + 1] = s
  end
  local base = ini:sub(1, 1)
  if base ~= "" and on[base] then add(inis, base); add(inis, base .. "h") end
  if on.fh and (ini == "f" or ini == "h") then add(inis, "f"); add(inis, "h") end
  if on.nl and (ini == "n" or ini == "l") then add(inis, "n"); add(inis, "l") end
  if on.rl and (ini == "l" or ini == "r" or (ini == "n" and on.nl)) then add(inis, "l"); add(inis, "r") end
  if on.nl and on.rl and ini == "r" then add(inis, "n") end
  local stem = fin:match("^(.*n)g?$")
  if stem and on[stem] then add(fins, stem); add(fins, stem .. "g") end
  local out = {}
  for i, a in ipairs(inis) do
    for j, b in ipairs(fins) do
      if i > 1 or j > 1 then out[#out + 1] = canon(a .. b) end
    end
  end
  return out
end

local function projection(rules)
  local list = ConfigList()
  for _, rule in ipairs(rules) do list:append(ConfigValue(rule).element) end
  local p = Projection()
  p:load(list)
  return p
end

--- 读音换成双拼编码，可能不止一种。照方案自己的规则算，哪种双拼都行
local function codes(env, syl)
  local set = env.codes[syl]
  if set then return set end
  local list = { syl }
  for _, step in ipairs(env.steps) do
    for i = 1, #list do
      local s = step.p:apply(list[i])
      if s and s ~= "" and s ~= list[i] then
        if step.derive then list[#list + 1] = s else list[i] = s end
      end
    end
  end
  env.codes[syl] = list
  return list
end

--- 有的人让输入框直接显示双拼编码（ff），不展开成全拼（fen），这时拿编码来对
local function is_fuzzy_code(env, typed, syl)
  local function starts(s)
    for _, c in ipairs(codes(env, s)) do
      if c:sub(1, #typed) == typed then return true end
    end
    return false
  end
  if starts(syl) then return false end
  for _, v in ipairs(variants(env.on, syl)) do
    if starts(v) then return true end
  end
  return false
end

--- 打的 typed 对不上读音 syl，是模糊音给出来的：true。对得上，或者另有原因（自动纠错之类）：false
local function is_fuzzy(env, typed, syl)
  local key = typed .. " " .. syl
  local hit = env.memo[key]
  if hit ~= nil then return hit end
  if env.steps then
    env.memo[key] = is_fuzzy_code(env, typed, canon(syl))
    return env.memo[key]
  end
  local digits = typed:find("^%d+$") ~= nil
  local function code(s)
    if digits then return (s:gsub(".", DIGITS)) end
    if env.map then return (s:gsub(".", env.map)) end
    return s
  end
  local t, own = canon(typed), code(canon(syl))
  local result = false
  if own ~= t then
    local vs = variants(env.on, canon(syl))
    for i, v in ipairs(vs) do
      vs[i] = code(v)
      if vs[i] == t then result = true end
    end
    -- 只打了前几个字母（简拼）
    if not result and own:sub(1, #t) ~= t then
      for _, v in ipairs(vs) do
        if v:sub(1, #t) == t then result = true end
      end
    end
  end
  env.memo[key] = result
  return result
end

--- 候选的读音和打的对得上吗：true 对得上（第二个返回值：是不是词语），false 是模糊来的，nil 看不出（英文、表情、自定义短语）
local function own_sound(env, cand)
  local pinyin = cand.comment:gsub("［", ""):gsub("］", "")
  if not pinyin:find("^[a-z][a-z ']*$") then return nil end
  local syl = pinyin:gmatch("[^ ']+")
  for typed in cand.preedit:gmatch("[^ ']+") do
    local s = syl()
    if not s then break end
    if is_fuzzy(env, typed, s) then return false end
  end
  return true, pinyin:find("[ ']") ~= nil
end

local function user_dir()
  local ok, dir = pcall(function() return rime_api.get_user_data_dir() end)
  if ok and dir and dir ~= "" then return dir end
  return nil
end

local function has_flag(name)
  local dir = user_dir()
  if not dir then return false end
  local f = io.open(dir .. "/" .. name, "r")
  if f then f:close() end
  return f ~= nil
end

--- 是否开启「原音优先」：默认关闭（自然排序）；方案显式配置优先，其次看用户目录标记文件
local function prefer_original(env)
  if env and env.prefer_original_cfg ~= nil then
    return env.prefer_original_cfg
  end
  return has_flag(PREFER_ORIGINAL_FLAG)
end

local M = { is_fuzzy = is_fuzzy, prefer_original = prefer_original }

function M.init(env)
  local config = env.engine.schema.config
  local list = config:get_list("speller/algebra")
  env.on, env.memo, env.map, env.steps, env.codes, env.prefer_original_cfg = nil, {}, nil, nil, {}, nil
  if config and config.get_bool then
    local ok, v = pcall(function() return config:get_bool(PREFER_ORIGINAL_KEY) end)
    if ok and type(v) == "boolean" then env.prefer_original_cfg = v end
  end
  -- 只在方案初始化时读取一次。逐键访问外部存储会阻塞候选计算。
  env.prefer_original_cfg = prefer_original(env)
  local steps, double = {}, false
  for i = 0, (list and list.size or 0) - 1 do
    local v = list:get_value_at(i)
    local rule = v and v:get_string() or ""
    for _, g in ipairs(RULES[rule] or {}) do
      env.on = env.on or {}
      env.on[g] = true
    end
    if rule:find("[\128-\255]") then double = true end
    local kind = rule:match("^(%a+)")
    if (kind == "xform" or kind == "xlit" or kind == "derive") and not RULES[rule] and not BACK[rule] then
      steps[#steps + 1] = { rule = rule, derive = kind == "derive" }
    end
    -- 14 / 18 键：几个字母合在一个键上，按代表字母来对
    local from, to = rule:match("^xlit/(%a+)/(%a+)/$")
    if from and #from == #to then
      env.map = {}
      for k = 1, #from do env.map[from:sub(k, k)] = to:sub(k, k) end
    end
  end
  if env.on and double then
    for _, step in ipairs(steps) do step.p = projection({ step.rule }) end
    env.steps = steps
    -- 编码会被展开成全拼的，照全拼对就行
    local code = codes(env, "huang")[1]
    local format = config:get_list("translator/preedit_format")
    if format and format.size > 0 then
      local p = Projection()
      p:load(format)
      local shown = p:apply(code)
      if shown and shown ~= "" and shown ~= code then env.steps = nil end
    end
  end
end

function M.func(input, env)
  if not env.on or not prefer_original(env) then
    for cand in input:iter() do yield(cand) end
    return
  end
  local held, keep, tail, seen, done = {}, KEEP, nil, 0, false
  local function flush()
    for _, c in ipairs(held) do yield(c) end
    held = {}
  end
  for cand in input:iter() do
    if done then
      yield(cand)
    else
      seen = seen + 1
      -- 只在盖住同样多编码的候选之间换位置
      if tail and cand._end ~= tail then
        flush()
        keep = KEEP
      end
      tail = cand._end
      local ok, word = own_sound(env, cand)
      if ok == false and keep > 0 then
        held[#held + 1] = cand
      else
        yield(cand)
        if ok and keep > 0 then
          keep = math.min(keep, word and KEEP_WORD or KEEP) - 1
          if keep <= 0 then flush() end
        end
      end
      if seen >= LIMIT then
        flush()
        done = true
      end
    end
  end
  flush()
end

return M
