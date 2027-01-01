-- Ifboard：点拼音栏改前面的拼音，以及 14/18 键左侧点选精确拼音筛选候选。
-- 键盘发来的是一段没人用的键值，高位是动作，低位是参数：
--   0 光标放到拼音栏第 arg 个字符处    1 光标回到末尾
--   2 记下一个字母（arg 是字符编码），等 3~6 一次换上去
--   3 把拼音栏第 arg 个字符所在的音节换成记下的字母    4 把末尾 arg 个字母换成记下的字母
--   5 把拼音栏第 arg 个字符所在的音节换成代表码并锁定精确拼音（格式：代表码|精确拼音）
--   6 把末尾 arg 个代表字母换成代表码并锁定精确拼音（格式：代表码|精确拼音）
-- 一次换完，中间不会闪，也不会因为删空了被当成打完。
local BASE = 0x0F000000
local STEP = 0x10000
local ACCEPTED, NOOP = 1, 2
local KEY_BACKSPACE, KEY_ESCAPE = 0xff08, 0xff1b
local PIN_PROP = "ifb_pins"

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

local function get_pins_raw(ctx)
  local ok, val = pcall(function() return ctx:get_property(PIN_PROP) end)
  return (ok and type(val) == "string") and val or ""
end

local function set_pins_raw(ctx, val)
  pcall(function() ctx:set_property(PIN_PROP, val) end)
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
  table.sort(pins, function(x, y)
    if x.from ~= y.from then return x.from < y.from end
    return x.to < y.to
  end)
  local parts = {}
  for i = 1, #pins do
    local p = pins[i]
    parts[i] = string.format("%d:%d:%s:%s", p.from, p.to, p.code, p.syl)
  end
  return table.concat(parts, ";")
end

local function prune_pins(pins, input)
  local out = {}
  local len = #input
  for i = 1, #pins do
    local p = pins[i]
    if p.from >= 0 and p.to > p.from and p.to <= len and input:sub(p.from + 1, p.to) == p.code then
      out[#out + 1] = p
    end
  end
  return out
end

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

-- 把编码的 [a, b) 换成 text，两边和别的字母挨着时补分词符。
-- 返回：新输入串、text 在新串里的起始位置（0 起）、原位置 b 之后的坐标平移量。
local function splice_info(input, a, b, text)
  local left, orig_right = input:sub(1, a), input:sub(b + 1)
  local right = orig_right
  if left ~= "" and not is_delim(left:sub(-1)) then left = left .. "'" end
  if right ~= "" and not is_delim(right:sub(1, 1)) then right = "'" .. right end
  local new_input = left .. text .. right
  local ins_start = #left
  local delta = (#new_input - #orig_right) - b
  return new_input, ins_start, delta
end

local function splice(ctx, a, b, text)
  local new_input = splice_info(ctx.input, a, b, text)
  ctx.input = new_input
end

-- 当输入串字面未变但锁定拼音已变（如 "bu" 锁成 "ni" 或改锁 "bu"）时，强制引擎重跑候选过滤
local function refresh_composition(ctx, new_input)
  local ok = pcall(function() ctx:refresh_non_confirmed_composition() end)
  if ok then return end
  local p = ctx.caret_pos
  ctx.input = new_input .. "'"
  ctx.input = new_input
  ctx.caret_pos = p
end

local function apply_pin(ctx, a, b, text, syl)
  local old_input = ctx.input
  local new_input, ins_start, delta = splice_info(old_input, a, b, text)
  local pin_code = text:sub(1, #syl)
  local pins = parse_pins(get_pins_raw(ctx))
  local updated = {}
  for i = 1, #pins do
    local p = pins[i]
    if p.to <= a then
      updated[#updated + 1] = p
    elseif p.from >= b then
      updated[#updated + 1] = { from = p.from + delta, to = p.to + delta, code = p.code, syl = p.syl }
    end
  end
  if #pin_code == #syl and #pin_code > 0 then
    updated[#updated + 1] = {
      from = ins_start,
      to = ins_start + #pin_code,
      code = pin_code,
      syl = syl,
    }
  end
  updated = prune_pins(updated, new_input)
  set_pins_raw(ctx, encode_pins(updated))
  if new_input ~= old_input then
    ctx.input = new_input
  else
    refresh_composition(ctx, new_input)
  end
end

local function on_normal_key(code, ctx)
  local raw = get_pins_raw(ctx)
  if raw == "" then return end
  if not ctx:is_composing() or code == KEY_ESCAPE then
    set_pins_raw(ctx, "")
    return
  end
  if code == KEY_BACKSPACE then
    local input = ctx.input or ""
    local pins = prune_pins(parse_pins(raw), input)
    if #pins > 0 and ctx.caret_pos == #input then
      local last = pins[#pins]
      if last.to >= #input or (input:sub(-1) == "'" and last.to == #input - 1) then
        pins[#pins] = nil
      end
    end
    set_pins_raw(ctx, encode_pins(pins))
  end
end

local function func(key, env)
  local code = key.keycode
  local ctx = env.engine.context
  if code < BASE or code >= BASE + 7 * STEP then
    if not key:release() then on_normal_key(code, ctx) end
    return NOOP
  end
  if key:release() then return ACCEPTED end
  local op = math.floor((code - BASE) / STEP)
  local arg = (code - BASE) % STEP
  if op == 2 then
    env.typed = (env.typed or "") .. string.char(arg % 256)
    return ACCEPTED
  end
  local typed = env.typed or ""
  env.typed = nil
  if not ctx:is_composing() then
    if get_pins_raw(ctx) ~= "" then set_pins_raw(ctx, "") end
    return ACCEPTED
  end
  if op == 0 then
    local p = locate(ctx, arg)
    if p and p ~= ctx.caret_pos then ctx.caret_pos = p end
  elseif op == 1 then
    ctx.caret_pos = #ctx.input
  elseif typed ~= "" and op == 3 then
    if get_pins_raw(ctx) ~= "" then set_pins_raw(ctx, "") end
    local _, a, b = locate(ctx, arg)
    if a and b > a then splice(ctx, a, b, typed) end
  elseif typed ~= "" and op == 4 then
    if get_pins_raw(ctx) ~= "" then set_pins_raw(ctx, "") end
    local input = ctx.input
    local total = letters(input)
    if arg <= total then
      local a = after_letters(input, total - arg)
      while a < #input and is_delim(input:sub(a + 1, a + 1)) do a = a + 1 end
      splice(ctx, a, #input, typed)
    end
  elseif typed ~= "" and op == 5 then
    local text, syl = typed:match("^([^|]+)|([^|]+)$")
    if text and syl then
      local _, a, b = locate(ctx, arg)
      if a and b > a then apply_pin(ctx, a, b, text, syl) end
    end
  elseif typed ~= "" and op == 6 then
    local text, syl = typed:match("^([^|]+)|([^|]+)$")
    if text and syl then
      local input = ctx.input
      local total = letters(input)
      if arg <= total then
        local a = after_letters(input, total - arg)
        while a < #input and is_delim(input:sub(a + 1, a + 1)) do a = a + 1 end
        apply_pin(ctx, a, #input, text, syl)
      end
    end
  end
  return ACCEPTED
end

local function init(env)
  local ctx = env.engine.context
  env.commit_conn = ctx.commit_notifier:connect(function(c)
    if get_pins_raw(c) ~= "" then set_pins_raw(c, "") end
  end)
  env.update_conn = ctx.update_notifier:connect(function(c)
    if (c.input or "") == "" and get_pins_raw(c) ~= "" then
      set_pins_raw(c, "")
    end
  end)
end

local function fini(env)
  if env.commit_conn then env.commit_conn:disconnect() end
  env.commit_conn = nil
  if env.update_conn then env.update_conn:disconnect() end
  env.update_conn = nil
end

return {
  init = init,
  fini = fini,
  func = func,
  splice_info = splice_info,
  parse_pins = parse_pins,
  encode_pins = encode_pins,
  prune_pins = prune_pins,
}
