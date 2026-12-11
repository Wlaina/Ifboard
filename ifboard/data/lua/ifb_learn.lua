-- Ifboard: 自学习新词 + 个人补全词条（安卓与 Windows 共用）
--
-- · 学习：上屏的英文 / 字母数字词（词典里没有的也算，比如 Ifboard）记进用户库 ifb_learn.userdb，
--   打过两次以上，下次打出前几个字母就会出现在候选里（像 Gboard 那样补全）。
--   这个库和 Rime 自己的用户词库一样走同步（sync/<设备>/ifb_learn.userdb.txt），所以各端互通。
-- · 个人补全词条：用户目录里的 ifb_completions.txt（随设置同步），邮箱之类的内容，
--   打到前 4 个字母就出现在候选里。每行一条；也可以写「缩写 = 内容」或「缩写<Tab>内容」。
-- · 安卓英文键盘学到的词由 App 写进 ifb_learn_en.txt，这里定期导入用户库，好让它跟着同步。
--
-- 用法：engine/filters 里加 lua_filter@*ifb_learn（上屏学习也由它挂上）；
--       Windows 再在 ascii_composer 之前加 lua_processor@*ifb_learn_processor，学习英文模式下直接打出的词。

local M = {}

local DB_NAME = "ifb_learn"
local MIN_LEARNED_SHOW = 2   -- 打过几次才拿来补全
local MIN_PREFIX = 3         -- 学到的词：至少打几个字母才提示
local MIN_PREFIX_MANUAL = 4  -- 个人词条：至少打几个字母才提示
local MAX_WORD = 32

M.refs = 0
M.db = nil
M.manual = {}           -- { {trigger=lower, value=text}, ... }
M.manual_stamp = -1000
M.blocked = {}          -- { [lower] = true }
M.block_stamp = -1000
M.block_text = nil
M.import_stamp = -1000
M.import_text = nil

local function user_dir()
  local ok, dir = pcall(function() return rime_api.get_user_data_dir() end)
  if ok and dir and dir ~= "" then return dir end
  return "."
end

local function read_file(path)
  local f = io.open(path, "r")
  if not f then return nil end
  local s = f:read("*a")
  f:close()
  return s
end

-- ---------------------------------------------------------------- 全拼判断（纯拼音串不学，免得把没选字的拼音记成新词）

local SYLLABLES = {}
do
  local list = "a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nun nuo nv nve o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo"
  for s in string.gmatch(list, "%S+") do SYLLABLES[s] = true end
end

-- 整串能切成全拼音节（允许最后一个音节只打了一半，如 "nih"）
local function is_pinyin(s)
  local n = #s
  local ok = { [0] = true }
  for i = 1, n do
    for len = 1, 6 do
      local j = i - len
      if j >= 0 and ok[j] and SYLLABLES[string.sub(s, j + 1, i)] then ok[i] = true break end
    end
  end
  if ok[n] then return true end
  -- 末尾残缺音节：前面能切开，剩下 1~2 个字母是某个音节的开头
  for j = n - 1, math.max(n - 3, 1), -1 do
    if ok[j] then
      local tail = string.sub(s, j + 1)
      for syl in pairs(SYLLABLES) do
        if string.sub(syl, 1, #tail) == tail then return true end
      end
    end
  end
  return false
end

-- 能学的词：字母开头，只含字母数字和 ' - _，3~32 个字符，且不是纯数字串
local function learnable(word, schema_id)
  if #word < 3 or #word > MAX_WORD then return false end
  if not string.match(word, "^%a[%w'%-_]*$") then return false end
  local lower = string.lower(word)
  local has_upper = word ~= lower
  if schema_id == "double_pinyin_flypy" then
    -- 小鹤双拼的编码两键一字，几乎任何偶数长度的小写串都可能是没选字的编码
    if not has_upper and #word % 2 == 0 and #word < 8 and not string.find(word, "%d") then return false end
  elseif not has_upper and is_pinyin(lower) then
    return false
  end
  return true
end
M.learnable = learnable

-- ---------------------------------------------------------------- 用户库

local function key_of(word) return string.lower(word) .. " \t" .. word end

local function parse_count(v)
  return tonumber(string.match(v or "", "c=(%-?%d+)")) or 0
end

local function pack(c) return string.format("c=%d d=1 t=1", c) end

local function open_db()
  if M.db and M.db:loaded() then return M.db end
  local ok, db = pcall(function() return LevelDb(DB_NAME) end)
  if not ok or not db then return nil end
  if not db:loaded() then
    local opened = pcall(function() return db:open() end)
    if not opened or not db:loaded() then return nil end
  end
  M.db = db
  return db
end

local function close_db()
  if M.db then
    pcall(function() if M.db:loaded() then M.db:close() end end)
  end
  M.db = nil
end

-- ---------------------------------------------------------------- 共享屏蔽表（ifb_learn_block.txt）

local function reload_block(force)
  local now = os.time()
  if not force and now - M.block_stamp < 15 then return end
  M.block_stamp = now
  local text = read_file(user_dir() .. "/ifb_learn_block.txt")
  if text == M.block_text then return end
  M.block_text = text
  local set = {}
  if text then
    text = string.gsub(text, "^\239\187\191", "")
    for line in string.gmatch(text, "[^\r\n]+") do
      local s = string.match(line, "^%s*(.-)%s*$")
      if s ~= "" and string.sub(s, 1, 1) ~= "#" then
        set[string.lower(s)] = true
      end
    end
  end
  M.blocked = set
end

local function is_blocked(word)
  if not word or word == "" then return false end
  return M.blocked[string.lower(word)] == true
end
M.is_blocked = is_blocked

function M.add(word, inc, at_least)
  if is_blocked(word) then return end
  local db = open_db()
  if not db then return end
  local key = key_of(word)
  local c = parse_count(db:fetch(key))
  local nc = c + (inc or 1)
  if at_least and at_least > nc then nc = at_least end
  if nc > 9999 then nc = 9999 end
  if nc ~= c then db:update(key, pack(nc)) end
end

function M.learn(word, schema_id)
  reload_block(false)
  if is_blocked(word) then return end
  if learnable(word, schema_id) then M.add(word, 1) end
end

-- 前缀查学到的词；同一个词不同大小写合并计数，显示用次数最多的写法
local function lookup_learned(prefix, limit)
  local db = open_db()
  if not db then return {} end
  local groups, order = {}, {}
  local ok = pcall(function()
    local acc = db:query(prefix)
    local n = 0
    for k, v in acc:iter() do
      n = n + 1
      if n > 400 then break end
      local code, phrase = string.match(k, "^(.-) \t(.+)$")
      if code and phrase and not M.blocked[code] then
        local c = parse_count(v)
        if c > 0 then
          local g = groups[code]
          if not g then
            g = { total = 0, best = phrase, bestc = 0 }
            groups[code] = g
            order[#order + 1] = code
          end
          g.total = g.total + c
          if c > g.bestc then g.best = phrase; g.bestc = c end
        end
      end
    end
  end)
  if not ok then return {} end
  local out = {}
  for _, code in ipairs(order) do
    local g = groups[code]
    if g.total >= MIN_LEARNED_SHOW and #code > #prefix then
      out[#out + 1] = { text = g.best, total = g.total, exact = false }
    elseif g.total >= MIN_LEARNED_SHOW and code == prefix then
      out[#out + 1] = { text = g.best, total = g.total, exact = true }
    end
  end
  table.sort(out, function(a, b) return a.total > b.total end)
  while #out > limit do table.remove(out) end
  return out
end

-- ---------------------------------------------------------------- 个人补全词条

local function reload_manual(force)
  local now = os.time()
  if not force and now - M.manual_stamp < 15 then return end
  M.manual_stamp = now
  local text = read_file(user_dir() .. "/ifb_completions.txt")
  local list = {}
  if text then
    text = string.gsub(text, "^\239\187\191", "")
    for line in string.gmatch(text, "[^\r\n]+") do
      local s = string.match(line, "^%s*(.-)%s*$")
      if s ~= "" and string.sub(s, 1, 1) ~= "#" then
        -- 「缩写<Tab>内容」或「缩写 = 内容」
        local trig, value = string.match(s, "^([^\t]-)%s*\t%s*(.+)$")
        if not trig then trig, value = string.match(s, "^(.-) = (.+)$") end
        if trig then trig = string.match(trig, "^%s*(.-)%s*$"); value = string.match(value, "^%s*(.-)%s*$") end
        if trig and trig ~= "" then
          list[#list + 1] = { trigger = string.lower(trig), value = value, alias = true }
        else
          list[#list + 1] = { trigger = string.lower(s), value = s, alias = false }
        end
      end
    end
  end
  M.manual = list
end

-- 缩写：打全缩写、或打到 3 个字母以上；内容本身：打到前 4 个字母以上
local function lookup_manual(prefix)
  local out = {}
  for _, e in ipairs(M.manual) do
    local t = e.trigger
    local hit
    if e.alias then
      hit = t == prefix or (#prefix >= 3 and string.sub(t, 1, #prefix) == prefix)
    else
      hit = #prefix >= MIN_PREFIX_MANUAL and #t > #prefix and string.sub(t, 1, #prefix) == prefix
    end
    if hit then
      out[#out + 1] = e.value
      if #out >= 3 then break end
    end
  end
  return out
end

-- 安卓英文键盘学到的词（App 写的 ifb_learn_en.txt：词<Tab>次数）并进用户库
local function import_android(force)
  local now = os.time()
  if not force and now - M.import_stamp < 60 then return end
  M.import_stamp = now
  local text = read_file(user_dir() .. "/ifb_learn_en.txt")
  if not text or text == M.import_text then return end
  M.import_text = text
  for line in string.gmatch(text, "[^\r\n]+") do
    local w, c = string.match(line, "^([^\t]+)\t(%d+)")
    if w and c and not is_blocked(w) and learnable(w, nil) then M.add(w, 0, tonumber(c)) end
  end
end

-- ---------------------------------------------------------------- 过滤器：把补全插在首选之后（完整打出学到的词时放首位）

local function filter(input, env)
  local ctx = env.engine.context
  local code = ctx.input or ""
  local seg = ctx.composition:back()
  local comps = nil
  if seg and seg.start == 0 and seg._end == #code and #code >= 2 and #code <= MAX_WORD
      and string.match(code, "^[%a][%w%-_'@%.]*$") then
    reload_manual(false)
    reload_block(false)
    import_android(false)
    local prefix = string.lower(code)
    comps = {}
    local seen = {}
    local exact_first = false
    for _, v in ipairs(lookup_manual(prefix)) do
      if not seen[v] then seen[v] = true; comps[#comps + 1] = v end
    end
    if #prefix >= MIN_PREFIX then
      for _, e in ipairs(lookup_learned(prefix, 2)) do
        if not seen[e.text] then
          seen[e.text] = true
          if e.exact then
            exact_first = true
            table.insert(comps, 1, e.text)
          else
            comps[#comps + 1] = e.text
          end
        end
      end
    end
    if #comps == 0 then comps = nil end
    env.ifb_exact_first = exact_first
    env.ifb_seen = seen
  end
  if not comps then
    for cand in input:iter() do yield(cand) end
    return
  end
  local s, e = seg.start, seg._end
  local function emit()
    for _, t in ipairs(comps) do yield(Candidate("ifb_learn", s, e, t, "")) end
  end
  local i = 0
  local done = false
  if env.ifb_exact_first then emit(); done = true end
  for cand in input:iter() do
    if not env.ifb_seen[cand.text] then
      yield(cand)
      i = i + 1
      if not done and i >= 1 then emit(); done = true end
    end
  end
  if not done then emit() end
end

local function on_commit(env, ctx)
  local text = ctx:get_commit_text()
  if not text or text == "" then return end
  local schema = env.engine.schema and env.engine.schema.schema_id or nil
  -- 整段上屏的英文 / 字母数字词
  local word = string.match(text, "^%s*(%a[%w'%-_]*)%s*$")
  if word then M.learn(word, schema) end
end

local function init(env)
  M.refs = M.refs + 1
  open_db()
  reload_manual(true)
  reload_block(true)
  import_android(true)
  env.ifb_conn = env.engine.context.commit_notifier:connect(function(ctx)
    pcall(on_commit, env, ctx)
  end)
end

local function fini(env)
  if env.ifb_conn then env.ifb_conn:disconnect() end
  env.ifb_conn = nil
  M.refs = M.refs - 1
  if M.refs <= 0 then
    M.refs = 0
    close_db()
  end
end

M.init = init
M.func = filter
M.fini = fini
return M
