-- Ifboard: 导入的词库里自带编码的字词（小鹤音形单字、五笔码表、别家输入法的自定义短语）
--
-- 词库写着「aaod=1,腌」时，打完整的 aaod 就给出「腌」，排在词库写的位置。只认完整编码，不参与造句。
-- 数据是 App 写进用户目录的 ifb_codes.txt：第一行「#<Tab>排法」，其余「编码<Tab>位置<Tab>字词」，按编码排好序。
-- 每次按键直接在文件里二分查找，不把整份码表读进内存，词库更新后也不用重新部署。
-- 排法：auto 按词库写的（没写的从第 2 位起）、first 总在最前、second 不抢第一位。
--
-- 用法：engine/filters 里、simplifier 之前加 lua_filter@*ifb_codes

local FILE = "ifb_codes.txt"
local MAX_HITS = 50

local function user_dir()
  local ok, dir = pcall(function() return rime_api.get_user_data_dir() end)
  if ok and dir and dir ~= "" then return dir end
  return "."
end

--- 查出编码正好是 code 的全部字词：{ {pos=, text=}, ... }
local function lookup(path, code)
  local f = io.open(path, "rb")
  if not f then return nil end
  local head = f:read("*l") or ""
  local place = string.match(head, "^#\t(%a+)") or "auto"
  local first = f:seek()
  local size = f:seek("end")
  -- 从 at 之后的第一个行首开始读一行
  local function line_from(at)
    if at <= first then f:seek("set", first) else
      f:seek("set", at - 1)
      f:read("*l")
    end
    return f:read("*l")
  end
  local lo, hi = first, size
  while lo < hi do
    local mid = math.floor((lo + hi) / 2)
    local line = line_from(mid)
    if not line or string.match(line, "^[^\t]*") >= code then hi = mid else lo = mid + 1 end
  end
  local hits = {}
  local line = line_from(lo)
  while line and #hits < MAX_HITS do
    local c, pos, text = string.match(line, "^([^\t]*)\t(%d+)\t([^\r\n]+)")
    if c ~= code then break end
    pos = tonumber(pos)
    if place == "first" then pos = 1
    elseif place == "second" then pos = math.max(pos, 2)
    elseif pos == 0 then pos = 2 end
    hits[#hits + 1] = { pos = pos, text = text }
    line = f:read("*l")
  end
  f:close()
  return hits
end

local function filter(input, env)
  local ctx = env.engine.context
  local code = string.lower(ctx.input or "")
  local seg = ctx.composition:back()
  local hits
  -- 只有整串都还没选过字时才查：前面选过一部分，剩下的就不是一个完整编码了
  if seg and seg.start == 0 and #code > 0 and #code <= 32 and seg._end == #code then
    hits = lookup(user_dir() .. "/" .. FILE, code)
  end
  if not hits or #hits == 0 then
    for cand in input:iter() do yield(cand) end
    return
  end
  local s, e = seg.start, seg._end
  local i, n = 1, 0
  local function give(all)
    while hits[i] and (all or hits[i].pos <= n + 1) do
      yield(Candidate("ifb_codes", s, e, hits[i].text, ""))
      i, n = i + 1, n + 1
    end
  end
  for cand in input:iter() do
    give(false)
    -- 同一个字拼音也能打出来时，后面的 uniquifier 会留排在前面的那个
    yield(cand)
    n = n + 1
  end
  give(true)
end

return { func = filter, lookup = lookup }
