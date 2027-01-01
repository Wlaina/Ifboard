-- Ifboard（安卓）：长按候选「忘记词汇」时，先于 Rime 的词典处理英文词、表情和词库自带的词，
-- 并记录删除快照供「删除候选恢复」使用。
-- 顺便接上隐私模式、锁定词序、上屏后立即删掉不学习（ifb_private.lua + ifb_learn.lua）。
-- 还有「参考刚打的字」（ifb_context.lua）。具体做法见 ifb_learn.lua。电脑上由 ifb_learn_processor 负责。
local core = require("ifb_learn")
local private = require("ifb_private")
local context = require("ifb_context")

local function init(env)
  -- 先挂 Memory 捕获，再挂 private 拦截器：这样延迟学习模式下能先拿到完整 DictEntry 再阻止同步写盘
  core.attach_memory(env)
  env.private = private.connect(env.engine.context, env)
  env.conn = env.engine.context.delete_notifier:connect(function(ctx) core.on_delete_first(ctx, env) end)
  context.init(env)
end

local function func(key, env)
  if core.on_key(key, env) then return 1 end
  context.before_key(env)
  return 2
end

local function fini(env)
  if env.conn then env.conn:disconnect() end
  env.conn = nil
  if env.private then env.private:disconnect() end
  env.private = nil
  context.fini(env)
  core.detach_memory(env)
end

return { init = init, func = func, fini = fini }
