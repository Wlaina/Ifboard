-- Ifboard（安卓）：隐私模式。用户目录里有 ifb_private 这个文件时，上屏的内容不记进任何词库。
-- 上屏的通知按这个顺序走：引擎取出要上屏的字 → 处理器 → 词典记词 → 过滤器（ifb_learn，自己会看这个文件）。
-- 所以在处理器这一步把组好的内容清空，后面的就没有东西可记，已经取出来的字照样上屏。
local core = require("ifb_learn")
local M = {}

function M.connect(ctx)
  return ctx.commit_notifier:connect(function(c)
    if not core.private() then return end
    pcall(function()
      while not c.composition:empty() do c.composition:pop_back() end
    end)
    -- 有的方案会拿最近几次上屏的字自动组词
    pcall(function() c.commit_history:clear() end)
  end)
end

function M.init(env) env.conn = M.connect(env.engine.context) end
function M.func(_, _) return 2 end
function M.fini(env)
  if env.conn then env.conn:disconnect() end
  env.conn = nil
end

return M
