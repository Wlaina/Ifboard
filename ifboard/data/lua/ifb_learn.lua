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
local CASE_WEIGHT = 4        -- 特意打的大写（Ifboard）只要有小写次数的四分之一，就按大写显示
local LEARNED_SENTINEL = "\238\128\129" -- U+E001：候选已学习标记哨兵（由 Android 端渲染为点/笔并剥离）
local SYNC_KEYCODE = 0xffe0  -- F35：Android 端触发恢复/刷新用的无害内部虚拟键

M.refs = 0
M.db = nil
M.manual = {}           -- { {trigger=lower, value=text}, ... }
M.manual_stamp = -1000
M.blocked = {}          -- { [lower] = true }
M.block_stamp = -1000
M.block_text = nil
M.import_stamp = -1000
M.import_text = nil
M.delete_seq = 0
M.last_cancel_seq = nil
M.pending_en = nil      -- 上屏后立即删掉不学习：暂存待确认的英文词 { word, schema, text }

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
  if string.match(schema_id or "", "^double_pinyin") or schema_id == "ifb_moqi_xh" then
    -- 双拼的编码两键一字，几乎任何偶数长度的小写串都可能是没选字的编码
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
    -- 查询留下的游标要赶在关库之前回收掉。关了库再回收，游标会去碰已经没了的数据库，整个输入法跟着闪退
    collectgarbage()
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
  if M.no_learn() then return end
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
            g = { total = 0, best = phrase, bestw = 0 }
            groups[code] = g
            order[#order + 1] = code
          end
          g.total = g.total + c
          local w = phrase ~= string.lower(phrase) and c * CASE_WEIGHT or c
          if w > g.bestw or (w == g.bestw and phrase ~= string.lower(phrase)) then g.best = phrase; g.bestw = w end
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
        -- 文件里一行一条，内容里的换行存成 U+2028，上屏时要是真的换行
        s = string.gsub(s, "\226\128\168", "\n")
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
  if M.locked() then return end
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

-- ---------------------------------------------------------------- 常用英文词的使用频率（补全排序用，第一次用到才读）

-- 同样前两个字母的词放在一个字符串里，不拆成一万多个小对象：
-- 雾凇的 force_gc 每按一键就整理一次内存，表大了每键会多花 1 毫秒以上
local rank = nil
local function word_rank(word)
  if rank == nil then
    rank = {}
    local ok, text = pcall(require, "ifb_en_rank")
    if ok and type(text) == "string" then
      for head, words in string.gmatch(text, "(%a['%a]):([^\n]+)") do rank[head] = words end
    end
    package.loaded["ifb_en_rank"] = nil  -- 原文用不着了，别占内存
  end
  local words = rank[string.sub(word, 1, 2)]
  if not words then return nil end
  local _, last = string.find(words, " " .. word .. "=", 1, true)
  return last and tonumber(string.match(words, "^%d+", last + 1)) or nil
end

local UNRANKED = 60      -- 不在常用词表里的词
local PER_LETTER = 3     -- 每多一个没打出来的字母减这么多分
local MAX_SORT = 40      -- 一次最多拿这么多个英文补全来排
local EMOJI_AFTER = 3    -- 表情排在第几个候选之后（不让它把常用字词挤到后面）
local EXACT_EN = 110     -- 双拼里打全了一个这么常用的英文词，就不让生僻的中文组合压在前面

-- 常用词表里没有的（专有名词、词组）同分，保持词典给的先后
local function en_score(word, typed)
  local r = word_rank(word)
  return r and math.max(r - PER_LETTER * math.max(#word - typed, 0), UNRANKED + 1) or UNRANKED
end

local function is_ascii(text) return not string.find(text, "[\128-\255]") end
-- 汉字（含扩展区）；表情、符号不算
local function has_hanzi(text)
  return string.find(text, "[\227-\233][\128-\191][\128-\191]") ~= nil
    or string.find(text, "\240[\160-\179][\128-\191][\128-\191]") ~= nil
end
local function is_emoji(cand) return cand.type == "simplified" and not has_hanzi(cand.text) end
local function is_double_pinyin(id) return string.match(id or "", "^double_pinyin") ~= nil end

local function commit_count(cand)
  local ok, n = pcall(function()
    local ph = cand:get_genuine():to_phrase()
    return ph and ph.entry.commit_count or 0
  end)
  return ok and n or 0
end

-- 被忘记的词：中文词整个不出现；英文词只是不再拿来补全，完整打出来时仍然给
local function is_forgotten(text, lowcode)
  local low = string.lower(text)
  if not M.blocked[low] then return false end
  if is_ascii(text) then return low ~= lowcode end
  return utf8.len(text) ~= 1
end

local function is_learned_zh(cand, text)
  if is_emoji(cand) or is_ascii(text) then return false end
  local ok_len, len = pcall(utf8.len, text)
  if not ok_len or not len or len < 2 then return false end
  if commit_count(cand) > 0 then return true end
  local ok, t = pcall(function() return cand:get_genuine().type end)
  return ok and (t == "user_phrase" or t == "user_table")
end

local function attach_learned_mark(cand)
  pcall(function()
    local g = cand:get_genuine()
    local cur = g.comment or ""
    if not string.find(cur, LEARNED_SENTINEL, 1, true) then
      g.comment = cur .. LEARNED_SENTINEL
    end
  end)
end

-- ---------------------------------------------------------------- 过滤器

-- 忘了切中文、在英文键盘上连打几次 nihc，也会被学成词；整串能打出中文时不让它挤掉中文首选
local function is_full_chinese(cand, e)
  return cand._end == e and has_hanzi(cand.text)
end

local function filter(input, env)
  pcall(M.process_restore, env)
  local ctx = env.engine.context
  local code = ctx.input or ""
  local lowcode = string.lower(code)
  local seg = ctx.composition:back()
  local schema_id = env.engine.schema and env.engine.schema.schema_id or nil
  local s, e = 0, 0
  local manual, learned, exact = nil, nil, nil   -- 个人词条 / 学到的补全 / 学到的、已经打全的词
  local ambiguous = false
  local seen = {}
  local plain = false     -- 整串是一个分段，没有选过字
  local mark_on = M.mark_learned()

  if code ~= "" then reload_block(false) end
  if seg then s, e = seg.start, seg._end end
  if seg and s == 0 and e == #code and #code >= 2 and #code <= MAX_WORD
      and string.match(code, "^[%a][%w%-_'@%.]*$") then
    plain = true
    reload_manual(false)
    import_android(false)
    for _, v in ipairs(lookup_manual(lowcode)) do
      if not seen[v] then
        seen[v] = true
        manual = manual or {}
        manual[#manual + 1] = v
      end
    end
    if #lowcode >= MIN_PREFIX then
      for _, w in ipairs(lookup_learned(lowcode, 2)) do
        if not seen[w.text] then
          seen[w.text] = true
          if w.exact then
            exact = w.text
            ambiguous = not learnable(w.text, schema_id)
          else
            learned = learned or {}
            learned[#learned + 1] = w.text
          end
        end
      end
    end
  end

  local function emit(list, is_manual)
    local ctype = is_manual and "ifb_manual" or "ifb_learn"
    local comment = (not is_manual and mark_on) and LEARNED_SENTINEL or ""
    for _, t in ipairs(list) do yield(Candidate(ctype, s, e, t, comment)) end
  end
  local function emit_comps()
    if exact then emit({ exact }, false); exact = nil end
    if manual then emit(manual, true); manual = nil end
    if learned then emit(learned, false); learned = nil end
  end

  -- 表情：先放着，等后面有了几个字词再给
  local held, since = {}, 0
  local function release()
    for _, c in ipairs(held) do yield(c) end
    held, since = {}, 0
  end

  local first = true
  local function put(cand)
    if mark_on and is_learned_zh(cand, cand.text) then attach_learned_mark(cand) end
    if #held > 0 and (since >= EMOJI_AFTER or cand._end < held[1]._end) then release() end
    if is_emoji(cand) and not first then
      if #held == 0 then since = 1 end  -- 它自己的那个字词算第一个
      held[#held + 1] = cand
      return
    end
    if first then
      first = false
      -- 学到的词放哪儿：
      --   首选是能盖住整串的中文 → 排在它后面（除非已经完整打出了这个词）；
      --   首选就是完整打出的英文词 → 排在它后面；
      --   首选只是词典里的英文补全（ipho → iPhone 18 Pro）→ 自己常打的排最前
      if exact and not (ambiguous and is_full_chinese(cand, e)) then
        emit({ exact }, false)
        exact = nil
      end
      if learned and not is_full_chinese(cand, e) and string.lower(cand.text) ~= lowcode then
        emit(learned, false)
        learned = nil
      end
      yield(cand)
      emit_comps()
    else
      yield(cand)
    end
    if #held > 0 then since = since + 1 end
  end

  -- 连续的英文补全按常用程度排（词典里是按字母多少排的，under 会落在 undef 后面）
  local buf, sorted = {}, 0
  local function flush()
    if #buf == 0 then return end
    if #buf > 1 then
      table.sort(buf, function(a, b)
        if a.score ~= b.score then return a.score > b.score end
        return a.i < b.i
      end)
    end
    for _, b in ipairs(buf) do put(b.cand) end
    buf = {}
  end

  local function take(cand)
    local text = cand.text
    if seen[text] then return end
    if next(M.blocked) then
      if is_forgotten(text, lowcode) then return end
      -- 词忘掉了，跟着它出来的表情也不留
      if is_emoji(cand) and is_forgotten(cand:get_genuine().text, lowcode) then return end
    end
    if plain and sorted < MAX_SORT and cand.type == "completion" and is_ascii(text) then
      sorted = sorted + 1
      local w = string.lower(text)
      buf[#buf + 1] = { cand = cand, i = sorted,
        score = en_score(w, #code) }
      if sorted >= MAX_SORT then flush() end
      return
    end
    flush()
    put(cand)
  end

  -- 双拼里奇数个字母的串（there、total）本来就凑不成整字，打全的常用英文词排到生僻组合前面；
  -- 自己打过几次的中文（commit_count）仍然优先
  if plain and not exact and #code >= 5 and #code % 2 == 1 and is_double_pinyin(schema_id)
      and (word_rank(lowcode) or 0) >= EXACT_EN then
    local head, at = {}, nil
    for cand in input:iter() do
      head[#head + 1] = cand
      if string.lower(cand.text) == lowcode then at = #head; break end
      if #head >= 10 or (#head == 1 and commit_count(cand) >= 3) then break end
    end
    if at and at > 1 then table.insert(head, 1, table.remove(head, at)) end
    for _, cand in ipairs(head) do take(cand) end
  end
  for cand in input:iter() do take(cand) end
  flush()
  emit_comps()
  release()
end

-- ---------------------------------------------------------------- 忘记候选词
--
-- 安卓长按候选「忘记词汇」、电脑按 Ctrl+Delete 都会走到 Rime 的 delete_notifier：
--   · 自己打过的中文词：清掉学习记录（Rime 自己做），回到词库原来的位置；
--   · 词库自带的中文词、英文词、学到的词、表情：记进共享屏蔽表，以后不再出现，随设置同步；
--   · 单字：不屏蔽，只清学习记录，免得某个字再也打不出来。
-- Rime 的词典会在我们之后收到同一个通知并重排候选，所以要由处理器（先于词典创建）来挂这个回调。

local BLOCK_HEADER = "# Ifboard 已屏蔽的词（安卓与电脑共用，随设置同步）\n"
  .. "# 每行一个词（不区分大小写），列入后不再出现在候选里，也不会再重新学习。\n"

-- 选中的序号指到这里，词典就找不到选中的候选
local HIDDEN_INDEX = 2000

local function block_word(text)
  local low = string.lower(text)
  reload_block(true)
  if M.blocked[low] then return true end
  local path = user_dir() .. "/ifb_learn_block.txt"
  local old = read_file(path)
  if not old or old == "" then old = BLOCK_HEADER end
  if string.sub(old, -1) ~= "\n" then old = old .. "\n" end
  local f = io.open(path, "wb")
  if not f then return false end
  f:write(old, low, "\n")
  f:close()
  reload_block(true)
  return true
end

local function unblock_word(text)
  local low = string.lower(text)
  reload_block(true)
  if not M.blocked[low] then return false end
  local path = user_dir() .. "/ifb_learn_block.txt"
  local kept = {}
  for w in pairs(M.blocked) do
    if w ~= low then kept[#kept + 1] = w end
  end
  table.sort(kept)
  local f = io.open(path, "wb")
  if not f then return false end
  f:write(BLOCK_HEADER)
  for _, w in ipairs(kept) do f:write(w, "\n") end
  if #kept == 0 then f:write("# （已清空）\n") end
  f:close()
  reload_block(true)
  return true
end

local function learned_count_of(word)
  local db = open_db()
  if not db then return 0 end
  local low = string.lower(word)
  local best = 0
  pcall(function()
    for _, v in db:query(low .. " \t"):iter() do
      local c = parse_count(v)
      if c > best then best = c end
    end
  end)
  return best
end

local function erase_learned(word)
  local db = open_db()
  if not db then return end
  local low = string.lower(word)
  local keys = {}
  pcall(function()
    for k in db:query(low .. " \t"):iter() do keys[#keys + 1] = k end
  end)
  for _, k in ipairs(keys) do pcall(function() db:update(k, "c=-1 d=0 t=1") end) end
end

local function sanitize_field(s)
  return (string.gsub(s or "", "[\t\r\n]+", " "))
end

local function ensure_trailing_space(code)
  local trimmed = string.match(code or "", "^%s*(.-)%s*$") or ""
  if trimmed == "" then return "" end
  return trimmed .. " "
end

local function resolve_entry_code(entry, mem)
  if not entry then return "" end
  local ok_cc, cc = pcall(function() return entry.custom_code end)
  if ok_cc and type(cc) == "string" and string.match(cc, "%S") then
    return ensure_trailing_space(cc)
  end
  if mem then
    local ok_dec, parts = pcall(function() return mem:decode(entry.code) end)
    if ok_dec and type(parts) == "table" and #parts > 0 then
      return ensure_trailing_space(table.concat(parts, " "))
    end
  end
  return ""
end

local function record_last_deleted(kind, text, custom_code, count)
  if not text or text == "" then return end
  M.delete_seq = M.delete_seq + 1
  local seq = os.time() * 1000 + (M.delete_seq % 1000)
  local path = user_dir() .. "/ifb_last_deleted.txt"
  local f = io.open(path, "wb")
  if not f then return end
  f:write(string.format(
    "%d\t%s\t%s\t%s\t%d\n",
    seq,
    sanitize_field(kind),
    sanitize_field(text),
    sanitize_field(custom_code or ""),
    tonumber(count) or 0
  ))
  f:close()
end

local function is_manual_cand(cand, text)
  if cand.type == "ifb_manual" then return true end
  if cand.type == "ifb_learn" then
    for _, m in ipairs(M.manual) do
      if m.value == text then return true end
    end
  end
  return false
end

-- 返回 true 表示已经处理完，不用再交给 Rime 的词典
function M.forget(cand)
  local text = cand and cand.text or ""
  if text == "" then return false end
  if is_manual_cand(cand, text) then return true end  -- 个人词条是自己写的，到设置里删
  if cand.type ~= "ifb_learn" and not is_emoji(cand) and not is_ascii(text) then
    if commit_count(cand) > 0 or cand.type == "sentence" or utf8.len(text) == 1 then return false end
  end
  erase_learned(text)
  return block_word(text)
end

-- 处理器（先于词典创建）挂这个：词典收到通知时看不到菜单，表情、英文词背后那个字的学习记录就不会被连累
function M.on_delete_first(ctx, env)
  M.delete_handled = false
  if not ctx:has_menu() then return end
  local seg = ctx.composition:back()
  local cand = seg and seg:get_selected_candidate()
  if not cand then return end
  local text = cand.text or ""
  if text == "" or is_manual_cand(cand, text) then
    if is_manual_cand(cand, text) then
      M.delete_handled = true
      seg.selected_index = HIDDEN_INDEX
    end
    return
  end

  local mem = env and env.ifb_mem or nil
  local prev_zh_count = 0
  local prev_zh_code = ""
  local prev_en_count = 0
  local will_block = cand.type == "ifb_learn" or is_emoji(cand) or is_ascii(text)
  if not will_block then
    prev_zh_count = commit_count(cand)
    local ok_len, len = pcall(utf8.len, text)
    if prev_zh_count > 0 or cand.type == "sentence" or (ok_len and len == 1) then
      if prev_zh_count > 0 then
        local ok_ph, ph = pcall(function() return cand:get_genuine():to_phrase() end)
        if ok_ph and ph and ph.entry then
          prev_zh_code = resolve_entry_code(ph.entry, mem)
        end
      end
    else
      will_block = true
    end
  end
  if will_block then
    prev_en_count = learned_count_of(text)
  end

  local ok, handled = pcall(M.forget, cand)
  if not ok then return end
  if handled then
    record_last_deleted("block", text, "", prev_en_count)
    M.delete_handled = true
    seg.selected_index = HIDDEN_INDEX
  elseif prev_zh_count > 0 and prev_zh_code ~= "" then
    -- 交给 Rime 词典忘记用户词库记录；仅当拿到了真实编码时才记录可恢复项
    record_last_deleted("userdb", text, prev_zh_code, prev_zh_count)
  end
end

-- 过滤器（后于词典创建）挂这个：重新出一遍候选
local function on_delete_last(ctx)
  if not M.delete_handled then return end
  M.delete_handled = false
  ctx:refresh_non_confirmed_composition()
end

-- ---------------------------------------------------------------- 词库学习控制标记

local function has_flag(name)
  local f = io.open(user_dir() .. "/" .. name, "r")
  if f then f:close() end
  return f ~= nil
end

-- 隐私模式：安卓端打开时会在用户目录里放一个 ifb_private 文件（见 ifb_private.lua）
function M.private() return has_flag("ifb_private") end

-- 锁定词序不记新词：保留已有词序与学过的词，不再写入新词或更新词频
function M.locked() return has_flag("ifb_learn_lock") end

-- 任一开关要求禁止写入词库
function M.no_learn() return M.private() or M.locked() end

-- 上屏后立即删掉不学习：暂存上屏条目，确认没被立即删掉再写入
function M.defer_learn() return has_flag("ifb_learn_defer") end

-- 候选已学习标记（点 / 笔）是否启用
function M.mark_learned() return has_flag("ifb_learn_mark") end

-- ---------------------------------------------------------------- 延迟学习 & 删除恢复执行

local function flush_pending_en()
  local p = M.pending_en
  M.pending_en = nil
  if not p or M.no_learn() then return end
  M.learn(p.word, p.schema)
end

function M.flush_pending(env)
  flush_pending_en()
  if not env then return end
  local p = env.ifb_pending_zh
  env.ifb_pending_zh = nil
  if not p or M.no_learn() then return end
  local mem = env.ifb_mem
  if not mem or not p.entries then return end
  for _, item in ipairs(p.entries) do
    if item.text and item.text ~= "" and item.custom_code and item.custom_code ~= "" then
      pcall(function()
        local d = DictEntry()
        d.text = item.text
        d.custom_code = item.custom_code
        mem:update_userdict(d, 1, "")
      end)
    end
  end
end

function M.consume_cancel(env)
  local path = user_dir() .. "/ifb_learn_cancel"
  local raw = read_file(path)
  if not raw or raw == "" then return false end
  local seq, text = string.match(raw, "^(%d+)\t([^\r\n]*)")
  seq = tonumber(seq)
  if not seq then
    pcall(os.remove, path)
    return false
  end
  if M.last_cancel_seq and seq <= M.last_cancel_seq then
    pcall(os.remove, path)
    return false
  end
  M.last_cancel_seq = seq
  pcall(os.remove, path)
  local cancelled = false
  if M.pending_en and (text == "" or text == M.pending_en.text or text == M.pending_en.word) then
    M.pending_en = nil
    cancelled = true
  end
  local mem_env = (env and env.ifb_pending_zh) and env or M.active_mem_env
  if mem_env and mem_env.ifb_pending_zh then
    local zt = mem_env.ifb_pending_zh.text or ""
    if text == "" or zt == "" or text == zt then
      mem_env.ifb_pending_zh = nil
      cancelled = true
    end
  end
  return cancelled
end

function M.process_restore(env)
  local path = user_dir() .. "/ifb_restore_queue.txt"
  local raw = read_file(path)
  if not raw or raw == "" then return false end
  local mem = (env and env.ifb_mem) or M.active_mem
  local restored = false
  local deferred = {}
  for line in string.gmatch(raw, "[^\r\n]+") do
    local kind, text, custom_code, count_s = string.match(line, "^([^\t]+)\t([^\t]+)\t([^\t]*)\t(%d*)$")
    if kind and text and text ~= "" then
      local count = tonumber(count_s) or 0
      if kind == "block" then
        unblock_word(text)
        reload_block(true)
        if count > 0 and learnable(text, nil) then
          M.add(text, 0, count)
        end
        restored = true
      elseif kind == "userdb" and custom_code and custom_code ~= "" then
        if mem then
          local ok = pcall(function()
            local d = DictEntry()
            d.text = text
            d.custom_code = ensure_trailing_space(custom_code)
            mem:update_userdict(d, 1, "")
          end)
          if ok then restored = true end
        else
          deferred[#deferred + 1] = line
        end
      end
    end
  end
  if #deferred > 0 then
    local f = io.open(path, "wb")
    if f then
      for _, l in ipairs(deferred) do f:write(l, "\n") end
      f:close()
    end
  else
    pcall(os.remove, path)
  end
  if restored and env and env.engine and env.engine.context then
    pcall(function()
      local ctx = env.engine.context
      if ctx:is_composing() then ctx:refresh_non_confirmed_composition() end
    end)
  end
  return restored
end

function M.attach_memory(env)
  env.ifb_mem = nil
  env.ifb_pending_zh = nil
  env.ifb_defer_captured = false
  local ok, mem = pcall(function() return Memory(env.engine, env.engine.schema) end)
  if not ok or not mem then return end
  env.ifb_mem = mem
  M.active_mem = mem
  M.active_mem_env = env
  pcall(function()
    mem:memorize(function(commit)
      env.ifb_defer_captured = false
      if M.no_learn() or not M.defer_learn() then return end
      M.consume_cancel(env)
      M.flush_pending(env)
      local entries = {}
      local ok_get, list = pcall(function() return commit:get() end)
      if not ok_get or type(list) ~= "table" then return end
      for _, e in ipairs(list) do
        local t = e and e.text or ""
        local cc = resolve_entry_code(e, mem)
        if t ~= "" and cc ~= "" then
          entries[#entries + 1] = { text = t, custom_code = cc }
        end
      end
      if #entries > 0 then
        local commit_text = ""
        pcall(function() commit_text = env.engine.context:get_commit_text() or "" end)
        env.ifb_pending_zh = { text = commit_text, entries = entries }
        env.ifb_defer_captured = true
      end
    end)
  end)
end

function M.detach_memory(env)
  if not env then return end
  pcall(M.consume_cancel, env)
  pcall(M.flush_pending, env)
  env.ifb_pending_zh = nil
  env.ifb_defer_captured = false
  if M.active_mem == env.ifb_mem then M.active_mem = nil end
  if M.active_mem_env == env then M.active_mem_env = nil end
  if env.ifb_mem then
    env.ifb_mem = nil
    collectgarbage()
  end
end

--- 处理器收到按键时调用；返回 true 表示消费了内部同步键
function M.on_key(key, env)
  if key and key:release() then return false end
  pcall(M.process_restore, env)
  pcall(M.consume_cancel, env)
  local code = key and key.keycode or 0
  if code == SYNC_KEYCODE then
    return true
  end
  -- 非退格且非修饰键：刚才上屏的词未被立即删掉，立即确认落盘
  if code ~= 0xff08 and not (code >= 0xffe1 and code <= 0xffee) then
    pcall(M.flush_pending, env)
  end
  return false
end

local function on_commit(env, ctx)
  if M.no_learn() then
    M.pending_en = nil
    return
  end
  M.consume_cancel(env)
  local text = ctx:get_commit_text()
  if not text or text == "" then return end
  local schema = env.engine.schema and env.engine.schema.schema_id or nil
  -- 整段上屏的英文 / 字母数字词
  local word = string.match(text, "^%s*(%a[%w'%-_]*)%s*$")
  if word then
    if M.defer_learn() then
      flush_pending_en()
      M.pending_en = { word = word, schema = schema, text = text }
    else
      M.learn(word, schema)
    end
  else
    flush_pending_en()
  end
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
  env.ifb_del = env.engine.context.delete_notifier:connect(function(ctx)
    pcall(on_delete_last, ctx)
  end)
end

local function fini(env)
  pcall(M.consume_cancel, env)
  pcall(flush_pending_en)
  if env.ifb_conn then env.ifb_conn:disconnect() end
  env.ifb_conn = nil
  if env.ifb_del then env.ifb_del:disconnect() end
  env.ifb_del = nil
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
