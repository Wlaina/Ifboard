-- Ifboard（安卓）：隐私模式 / 锁定词序不记新词 / 上屏后立即删掉不学习。
-- 上屏的通知按这个顺序走：引擎取出要上屏的字 → 处理器（含 ifb_learn 的 Memory 捕获）→ 本拦截器 → 词典记词 → 过滤器。
-- 所以在处理器这一步把组好的内容清空，后面的就没有东西可记，已经取出来的字照样上屏。
local core = require("ifb_learn")
local M = {}

function M.connect(ctx, env)
  return ctx.commit_notifier:connect(function(c)
    if core.no_learn() then
      if env then
        env.ifb_pending_zh = nil
        env.ifb_defer_captured = false
      end
      pcall(function()
        while not c.composition:empty() do c.composition:pop_back() end
      end)
      -- 有的方案会拿最近几次上屏的字自动组词
      pcall(function() c.commit_history:clear() end)
      return
    end
    if env and env.ifb_defer_captured then
      env.ifb_defer_captured = false
      if env.ifb_pending_zh and (env.ifb_pending_zh.text or "") == "" then
        pcall(function() env.ifb_pending_zh.text = c:get_commit_text() or "" end)
      end
      -- 只清空 composition 阻止词典立刻写入，保留 commit_history 让「根据上文调整候选顺序」照常工作
      pcall(function()
        while not c.composition:empty() do c.composition:pop_back() end
      end)
    end
  end)
end

function M.init(env)
  core.attach_memory(env)
  env.conn = M.connect(env.engine.context, env)
end

function M.func(key, env)
  if core.on_key(key, env) then return 1 end
  return 2
end

function M.fini(env)
  if env.conn then env.conn:disconnect() end
  env.conn = nil
  core.detach_memory(env)
end

return M
