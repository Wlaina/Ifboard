-- Ifboard: 英文模式下直接打出的词也学进 ifb_learn（Windows 用；安卓英文键盘由 App 自己学）
-- 放在 ascii_composer 之前，只看按键、从不拦截（总是返回 kNoop）。
-- 英文模式下按键不经过 Rime 组字，只能按「连续字母 + 空格 / 标点 / 回车」拼出一个词；
-- 中途出现数字、方向键、Ctrl/Alt 组合等就作废这个词。词要打过两次才会拿来补全，偶尔拼错的不会冒出来。

local core = require("ifb_learn")

local IDLE_RESET = 8  -- 秒：两次按键隔太久就当作换了地方打字

local function reset(env)
  env.buf = ""
  env.bad = false
end

local function flush(env)
  if not env.bad and #env.buf >= 3 then
    local schema = env.engine.schema and env.engine.schema.schema_id or nil
    pcall(core.learn, env.buf, schema)
  end
  reset(env)
end

local function init(env)
  reset(env)
  env.last = 0
end

local function is_alpha(c)
  return (c >= 0x41 and c <= 0x5a) or (c >= 0x61 and c <= 0x7a)
end

local function func(key, env)
  local ctx = env.engine.context
  if key:release() then return 2 end
  if not ctx:get_option("ascii_mode") or ctx:is_composing() then
    reset(env)
    return 2
  end
  local code = key.keycode
  -- 单独按下的修饰键
  if (code >= 0xffe1 and code <= 0xffee) then return 2 end
  local now = os.time()
  if now - (env.last or 0) > IDLE_RESET then reset(env) end
  env.last = now
  if key:ctrl() or key:alt() or key:super() then
    reset(env)
    return 2
  end
  if is_alpha(code) or (code == 0x27 and #env.buf > 0) then
    env.buf = env.buf .. string.char(code)
    if #env.buf > 32 then env.bad = true end
  elseif code == 0xff08 then
    -- 退格：删掉最后一个字母；删光了就重新开始
    if #env.buf > 0 then env.buf = string.sub(env.buf, 1, -2) else reset(env) end
  elseif code == 0x20 or code == 0xff0d or code == 0xff8d or code == 0x2e or code == 0x2c
      or code == 0x21 or code == 0x3f or code == 0x3b or code == 0x3a or code == 0x29 or code == 0x22 then
    flush(env)
  elseif (code >= 0x30 and code <= 0x39) or code == 0x40 or code == 0x2d or code == 0x5f
      or code == 0x2f or code == 0x5c then
    -- 数字、@、-、_、/ 夹在中间：多半是密码、网址、文件名，这个词不学
    env.bad = true
  else
    -- 方向键、Tab、Esc 等：光标可能已经挪走了
    reset(env)
  end
  return 2
end

-- 英文模式自动空格吞掉的字母（句点 / 逗号后补空格时由它直接上屏），按新词的第一个字母补进来
function core.on_swallowed_letter(ch)
  -- 由 ifb_ascii_autospace 调用；没有处理器实例时忽略
  if core.ascii_env then
    reset(core.ascii_env)
    core.ascii_env.buf = ch
  end
end

local function init_wrap(env)
  init(env)
  core.ascii_env = env
end

local function fini(env)
  if core.ascii_env == env then core.ascii_env = nil end
end

return { init = init_wrap, func = func, fini = fini }
