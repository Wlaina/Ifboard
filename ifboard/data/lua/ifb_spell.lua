-- Ifboard：一个键管几个字母的键盘（中文九键、14 键、18 键）。
-- 引擎给出的编码是数字或代表字母（934 7436），这里换成候选真正的拼音（wei shen），
-- 拼音栏、输入框光标处、按回车上屏的都是换过的。打了几个字母就显示几个，简拼 9 显示 w，不会凭空多出来。

local LOOK_AHEAD = 8 -- 排在前面的候选没有拼音（自定义短语）时，最多往后借几个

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

local function is_pinyin(s)
  return s ~= "" and s:find("^[a-z ']+$") ~= nil
end

local function apply(cand, pinyin)
  local g = cand:get_genuine()
  local text = rebuild(g.preedit, pinyin)
  if text and text ~= g.preedit then g.preedit = text end
end

local function func(input, env)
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
    local comment = cand:get_genuine().comment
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

return func
