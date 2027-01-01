-- Ifboard：一个键管几个字母的键盘（中文九键、14 键、18 键）。
-- 引擎给出的编码是数字或代表字母（934 7436），这里换成候选真正的拼音（wei shen），
-- 拼音栏、输入框光标处、按回车上屏的都是换过的。打了几个字母就显示几个，简拼 9 显示 w，不会凭空多出来。
-- 14/18 键在左侧点选精确拼音后（由 ifb_caret.lua 写入 ifb_pins），按候选真实拼音执行精确筛选。

local LOOK_AHEAD = 8 -- 排在前面的候选没有拼音（自定义短语）时，最多往后借几个
local PIN_PROP = "ifb_pins"
local MAX_MISS_PER_SEG = 300 -- 同一长度段内连续不匹配上限，防止冷门组合扫描卡顿
local MAX_TOTAL_MISS = 800
local FALLBACK_LIMIT = 12 -- 若整条流完全无匹配，回退保留开头若干原候选，避免空白卡死

local function is_delim(c) return c == " " or c == "'" end

local function canon(s)
  return (s:gsub("^([nl])ue$", "%1ve"):gsub("^([jqxy])v", "%1u"))
end

local function clean_comment(s)
  if not s or s == "" then return "" end
  return (s:gsub("［", ""):gsub("］", ""))
end

local function is_pinyin(s)
  return s ~= "" and s:find("^[a-z ']+$") ~= nil
end

local function rebuild(preedit, pinyin)
  local syl = {}
  for s in pinyin:gmatch("[^ ']+") do syl[#syl + 1] = s end
  local n = 0
  local out = preedit:gsub("[^ ']+", function(tok)
    n = n + 1
    local s = syl[n]
    if not s then return nil end
    return s:sub(1, #tok)
  end)
  if n == 0 or n ~= #syl then return nil end
  -- 点音节时补的分词符夹在中间，看着和空格一个意思；自己刚按的分词留在末尾，好让人知道按到了
  return (out:gsub("([^ '])'([^ '])", "%1 %2"))
end

local function apply(cand, pinyin)
  local g = cand:get_genuine()
  local text = rebuild(g.preedit, pinyin)
  if text and text ~= g.preedit then g.preedit = text end
end

local function parse_pins(raw)
  local out = {}
  if not raw or raw == "" then return out end
  for part in raw:gmatch("[^;]+") do
    local f, t, c, s = part:match("^(%d+):(%d+):([^:]+):([^:]+)$")
    if f then
      out[#out + 1] = { from = tonumber(f), to = tonumber(t), code = c, syl = s }
    end
  end
  return out
end

local function encode_pins(pins)
  if #pins == 0 then return "" end
  local parts = {}
  for i = 1, #pins do
    local p = pins[i]
    parts[i] = string.format("%d:%d:%s:%s", p.from, p.to, p.code, p.syl)
  end
  return table.concat(parts, ";")
end

local function active_pins(env)
  local ctx = env and env.engine and env.engine.context
  if not ctx then return nil, "" end
  local ok, raw = pcall(function() return ctx:get_property(PIN_PROP) end)
  if not ok or type(raw) ~= "string" or raw == "" then return nil, "" end
  local input_str = ctx.input or ""
  local parsed = parse_pins(raw)
  local kept = {}
  local len = #input_str
  for i = 1, #parsed do
    local p = parsed[i]
    if p.from >= 0 and p.to > p.from and p.to <= len and input_str:sub(p.from + 1, p.to) == p.code then
      kept[#kept + 1] = p
    end
  end
  if #kept ~= #parsed then
    pcall(function() ctx:set_property(PIN_PROP, encode_pins(kept)) end)
  end
  if #kept == 0 then return nil, input_str end
  return kept, input_str
end

--- 判断候选是否满足所有与 [cand._start, cand._end) 相交的锁定拼音约束
local function matches_pins(input_str, pins, c_start, c_end, raw_preedit, pinyin)
  local hits = nil
  for i = 1, #pins do
    local p = pins[i]
    if p.from < c_end and p.to > c_start then
      -- 候选不能把已锁定的音节截断
      if c_start > p.from or c_end < p.to then return false end
      hits = hits or {}
      hits[#hits + 1] = p
    end
  end
  if not hits then return true end
  if not is_pinyin(pinyin) then return false end
  local syls = {}
  for s in pinyin:gmatch("[^ ']+") do syls[#syls + 1] = s end
  local spans = {}
  local pos = c_start
  local n = 0
  for tok in (raw_preedit or ""):gmatch("[^ ']+") do
    n = n + 1
    while pos < c_end and is_delim(input_str:sub(pos + 1, pos + 1)) do pos = pos + 1 end
    local tok_from = pos
    local rem = #tok
    while pos < c_end and rem > 0 do
      if not is_delim(input_str:sub(pos + 1, pos + 1)) then rem = rem - 1 end
      pos = pos + 1
    end
    spans[tok_from] = { to = pos, syl = syls[n] }
  end
  if n == 0 or n ~= #syls then return false end
  for i = 1, #hits do
    local p = hits[i]
    local sp = spans[p.from]
    if not sp or sp.to ~= p.to or not sp.syl or canon(sp.syl) ~= canon(p.syl) then
      return false
    end
  end
  return true
end

local function filter_plain(input)
  local wait, known = {}, nil
  local function flush()
    if not wait then return end
    for _, c in ipairs(wait) do
      if known and c._end == known._end and c._start == known._start then apply(c, known.pinyin) end
      yield(c)
    end
    wait = nil
  end
  for cand in input:iter() do
    local comment = clean_comment(cand:get_genuine().comment)
    if is_pinyin(comment) then
      if not known then known = { pinyin = comment, _start = cand._start, _end = cand._end } end
      flush()
      apply(cand, comment)
      yield(cand)
    elseif wait then
      wait[#wait + 1] = cand
      if #wait >= LOOK_AHEAD then flush() end
    else
      if known and cand._end == known._end and cand._start == known._start then apply(cand, known.pinyin) end
      yield(cand)
    end
  end
  flush()
end

local function filter_pinned(input, pins, input_str)
  local yielded = 0
  local total_miss = 0
  local seg_miss = 0
  local last_end = nil
  local known = nil
  local fallback = {}
  for cand in input:iter() do
    if cand._end ~= last_end then
      last_end = cand._end
      seg_miss = 0
    end
    local g = cand:get_genuine()
    local comment = clean_comment(g.comment)
    local raw_preedit = g.preedit
    if matches_pins(input_str, pins, cand._start, cand._end, raw_preedit, comment) then
      if is_pinyin(comment) then
        if not known then known = { pinyin = comment, _start = cand._start, _end = cand._end } end
        apply(cand, comment)
      elseif known and cand._end == known._end and cand._start == known._start then
        apply(cand, known.pinyin)
      end
      yield(cand)
      yielded = yielded + 1
      seg_miss = 0
      fallback = nil
    else
      if fallback and #fallback < FALLBACK_LIMIT then
        fallback[#fallback + 1] = { cand = cand, comment = comment }
      end
      seg_miss = seg_miss + 1
      total_miss = total_miss + 1
      if total_miss >= MAX_TOTAL_MISS or (yielded >= 20 and seg_miss >= MAX_MISS_PER_SEG) then
        break
      end
    end
  end
  if yielded == 0 and fallback then
    for i = 1, #fallback do
      local item = fallback[i]
      if is_pinyin(item.comment) then apply(item.cand, item.comment) end
      yield(item.cand)
    end
  end
end

local function func(input, env)
  local pins, input_str = active_pins(env)
  if not pins then
    filter_plain(input)
    return
  end
  filter_pinned(input, pins, input_str)
end

return {
  func = func,
  matches_pins = matches_pins,
}
