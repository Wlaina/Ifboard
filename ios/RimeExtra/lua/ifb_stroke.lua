-- Ifboard: 五笔画的词典收了十万个字，繁简混在一起。这里把它收拾成平常能用的样子：
-- 1. 手机和电脑自带字体显示不出来的（扩展区汉字、契丹文、偏旁部件）不出
-- 2. 默认只出简体；「简繁」开关切到繁体时原样给出
local M = {}

local function shown(text)
  local c = utf8.codepoint(text, 1)
  return not ((c >= 0x2E80 and c <= 0x2FDF) or (c >= 0x31C0 and c <= 0x31EF) or (c >= 0x3400 and c <= 0x4DBF)
    or (c >= 0x10000 and c < 0x1F000) or c >= 0x20000)
end

function M.init(env)
  local ok, cc = pcall(Opencc, "t2s.json")
  env.cc = ok and cc or nil
end

function M.func(input, env)
  local cc = not env.engine.context:get_option("traditionalization") and env.cc
  for cand in input:iter() do
    if shown(cand.text) then
      local text = cc and cc:convert(cand.text) or ""
      if text ~= "" and text ~= cand.text then
        yield(ShadowCandidate(cand, cand.type, text, cand.comment))
      else
        yield(cand)
      end
    end
  end
end

return M
