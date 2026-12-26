-- Ifboard：点拼音栏改前面的拼音。键盘发来的是一段没人用的键值，高位是动作，低位是参数：
--   0 光标放到拼音栏第 arg 个字符处    1 光标回到末尾
--   2 记下一个字母（arg 是字符编码），等 3、4 一次换上去
--   3 把拼音栏第 arg 个字符所在的音节换成记下的字母    4 把末尾 arg 个字母换成记下的字母
-- 一次换完，中间不会闪，也不会因为删空了被当成打完。
local BASE = 0x0F000000
local STEP = 0x10000
local ACCEPTED, NOOP = 1, 2

local function is_delim(c) return c == " " or c == "'" end

local function letters(s)
  local n = 0
  for i = 1, #s do if not is_delim(s:sub(i, i)) then n = n + 1 end end
  return n
end

-- s 里第 n 个字母后面的位置（0 起，后面的分隔符不算进来）
local function after_letters(s, n)
  if n <= 0 then return 0 end
  for i = 1, #s do
    if not is_delim(s:sub(i, i)) then
      n = n - 1
      if n == 0 then return i end
    end
  end
  return #s
end

local function ulen(s) return utf8.len(s) or #s end

-- 拼音栏第 pos 个字符对应到编码里的哪里。返回 光标位置, 音节开头, 音节末尾（后两个可能没有）
local function locate(ctx, pos)
  local input = ctx.input
  local segs = ctx.composition:toSegmentation():get_segments()
  local shown, done = 0, 0
  for i, seg in ipairs(segs) do
    local cand = seg:get_selected_candidate()
    local from, to = seg._start, cand and cand._end or seg._end
    local raw = input:sub(from + 1, to)
    local last = i == #segs
    local text = cand and (last and cand.preedit or cand.text) or raw
    if text == "" then text = raw end
    local len = ulen(text)
    if pos <= shown + len then
      if not last or #text ~= len then return nil end -- 点在已经选好的字上
      local k = math.max(0, pos - shown)
      -- 点在哪个音节里：前面有几个音节，这个音节从第几个字母到第几个
      local a = k
      while a > 0 and not is_delim(text:sub(a, a)) do a = a - 1 end
      local b = k
      while b < #text and not is_delim(text:sub(b + 1, b + 1)) do b = b + 1 end
      if letters(text) == letters(raw) then
        local function at(n) return from + after_letters(raw, n) end
        local first = letters(text:sub(1, a))
        local head = first == 0 and from or at(first)
        while head < to and is_delim(input:sub(head + 1, head + 1)) do head = head + 1 end
        return at(letters(text:sub(1, k))), head, at(letters(text:sub(1, b)))
      end
      -- 双拼：两个键一个音节
      local n = 0
      for _ in text:sub(1, b):gmatch("[^ ']+") do n = n + 1 end
      return from + after_letters(raw, n * 2)
    end
    shown, done = shown + len, to
  end
  return math.min(#input, done + math.max(0, pos - shown))
end

-- 把编码的 [a, b) 换成 text，两边和别的字母挨着时补分词符
local function splice(ctx, a, b, text)
  local input = ctx.input
  local left, right = input:sub(1, a), input:sub(b + 1)
  if left ~= "" and not is_delim(left:sub(-1)) then left = left .. "'" end
  if right ~= "" and not is_delim(right:sub(1, 1)) then right = "'" .. right end
  ctx.input = left .. text .. right
end

local function func(key, env)
  local code = key.keycode
  if code < BASE or code >= BASE + 5 * STEP then return NOOP end
  if key:release() then return ACCEPTED end
  local op = math.floor((code - BASE) / STEP)
  local arg = (code - BASE) % STEP
  local ctx = env.engine.context
  if op == 2 then
    env.typed = (env.typed or "") .. string.char(arg % 256)
    return ACCEPTED
  end
  local typed = env.typed or ""
  env.typed = nil
  if not ctx:is_composing() then return ACCEPTED end
  if op == 0 then
    local p = locate(ctx, arg)
    if p and p ~= ctx.caret_pos then ctx.caret_pos = p end
  elseif op == 1 then
    ctx.caret_pos = #ctx.input
  elseif typed ~= "" and op == 3 then
    local _, a, b = locate(ctx, arg)
    if a and b > a then splice(ctx, a, b, typed) end
  elseif typed ~= "" and op == 4 then
    local input = ctx.input
    local total = letters(input)
    if arg <= total then
      local a = after_letters(input, total - arg)
      while a < #input and is_delim(input:sub(a + 1, a + 1)) do a = a + 1 end
      splice(ctx, a, #input, typed)
    end
  end
  return ACCEPTED
end

return { func = func }
