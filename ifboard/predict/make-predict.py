# SPDX-License-Identifier: LGPL-2.1-or-later
# Ifboard：生成自动联想的数据 app/src/main/assets/ifboard/predict.dat。
#   python make-predict.py <predict.txt> <雾凇词库 cn_dicts 目录>
# predict.txt 来自 https://github.com/rime/librime-predict/releases/tag/data-1.0（BSD-3-Clause），
# 接法里的现代词来自雾凇拼音词库（GPL-3.0），daily.txt 是手写的日常接法。
# 需要 pip install opencc-python-reimplemented
#
# 输出按字节序排好，每行「前文<Tab>候选」，候选前的 a / b / c 表示把握大小（相同就用空格隔开）。
import sys,os,collections,gzip,re
from opencc import OpenCC
cc=OpenCC('t2s'); HERE=os.path.dirname(os.path.abspath(__file__))
rows=[l.rstrip('\n').split('\t') for l in open(sys.argv[1],encoding='utf8')]
# 拼成一大段一次转成简体，快得多
hs=cc.convert('\n'.join(r[0] for r in rows)).split('\n'); ws=cc.convert('\n'.join(r[1] for r in rows)).split('\n')
d=collections.defaultdict(collections.Counter)
for h,w,r in zip(hs,ws,rows): d[h][w]+=float(r[2])
def load(n):
    r={};b=False
    for l in open(sys.argv[2]+'/'+n,encoding='utf8'):
        l=l.rstrip('\n')
        if l=='...': b=True; continue
        if not b or not l or l[0]=='#': continue
        p=l.split('\t'); r[p[0]]=max(r.get(p[0],0),int(p[2]) if len(p)>2 and p[2].isdigit() else 0)
    return r
core=load('base.dict.yaml'); base=dict(load('ext.dict.yaml')); base.update(core)
MORE='人工流产 流产 减肥 妇科 整形 医院 兼职 租车 机票 皮肤 图片 视频网 聊天室 交友 美容 丰胸 代孕 查询 商品 市场 有限'.split()
WEAK=set('的了是在不就都也和及中上对说一我你他她它有这那又再把与之将被给向从为于而或但地得到去来要会能让还很最才可以使用由所其该各每某时后前里下看想没做最新第几两三个只已着过吧啊呢吗呀啦哦嘛咯们小大多少')
GOOD1=set('吗吧呢啊')   # 单字里真有用的
AD=MORE+'下载 免费 论坛 招聘 证券 股市 股票 频道 二手 维修 铃声 楼主 期刊 网站 网址 注册 登录 登陆 首页 代理 加盟 批发 价格表 报价 供应 厂家 点击 发布 博客 新浪 搜狐 网易 网友 帖子 发帖 本站 版权 转载 作者 来源 编辑 在线观看 高清 小说 全文 专题 频道 栏目 广告 黄页 彩铃 彩票 部落 贴吧 吧主 相关 资讯 新闻网 日报 晚报 证监会 本报 记者 讯 董事 股份 有限公司 实践活动 园地 平台 台湾 台独 藏独 共产党 国民党 民进党 法轮 六四 天安门 主席 总书记 总理 江泽民 胡锦涛 温家宝 毛泽东 邓小平 习近平 政府 党 革命 反动 色情 性爱 做爱 裸 性交 激情 成人 一夜情 情色 淫 奸 妓 嫖 赌 毒品 自杀 杀人 杀死 尸 炸弹 恐怖 屄 操你 他妈 傻逼 阴道 阴茎 阴部 乳房 乳头 性感 美女图 婷婷 五月 同性恋 反民 倒塌 坠'.split()
adre=re.compile('|'.join(map(re.escape,AD)))
cjk=re.compile(r'^[\u4e00-\u9fff]+$')
OKSHAPE=re.compile(r'^(的|了)(时候|话|人|事|事情|地方|样子|感觉|一天|那天|原因|问题|朋友|生活|东西)$')
def word(w): return base.get(w,0)>0 or w in base
out={}
HOT=12000 # 词库里太生僻的词不接
for h,c in d.items():
    if not cjk.match(h) or adre.search(h): continue
    tot=sum(c.values()); keep=[]
    for w,v in sorted(c.items(),key=lambda x:-x[1]):
        if not cjk.match(w) or adre.search(w) or len(w)>5: continue
        p=v/tot
        if len(w)==1:
            joined=core.get(h+w,0)
            # 单字：只留本来就是一个词的（我＋们、怎么＋办），或者常见的语气词
            if joined<=0 or (w in WEAK and w not in '们样会要到来去过得' and w not in GOOD1):
                if not (w in GOOD1 and p>.05): continue
        elif not(word(w) or OKSHAPE.match(w)): continue
        elif w[-1] in '一是在和与及把被将' or w in ('中国','的是','你了','上的','我是','他是'): continue
        elif w[0] in '的了' and not OKSHAPE.match(w): continue
        if p<0.012: continue
        keep.append((w,p))
    if keep and len(h)<=4 and (len(h)==1 or core.get(h,0)>=HOT): out[h]=keep
print('from predict',len(out),sum(map(len,out.values())))
# 现代词：词库里「短词＋后半截」
ext=collections.defaultdict(list)
for W,f in base.items():
    if f<2500 or not 3<=len(W)<=6 or not cjk.match(W) or adre.search(W): continue
    for i in range(2,len(W)):
        h,w=W[:i],W[i:]
        if core.get(h,0)<HOT: continue
        if len(w)>1 and not word(w): continue
        if len(w)==1 and w in WEAK: continue
        ext[h].append((w,f))
n=0
for h,l in ext.items():
    l.sort(key=lambda x:-x[1]); have={w for w,_ in out.get(h,[])}
    add=[(w,0.05 if i<2 and h not in out else 0.02) for i,(w,f) in enumerate(l) if w not in have][:3 if h in out else 5]
    if add: out.setdefault(h,[]); out[h]+=add; n+=len(add)
print('ext',n)
# 前文只有一个字时，统计数据里多是半截的怪词（天＋翼、神＋枪手），改用词库里最常用的词。
# 后半截两个字以上的，要它自己也是个常用词（不＋知道），不然是半截（开＋发商）
one=collections.defaultdict(list)
for W,f in core.items():
    h,w=W[:1],W[1:]
    if not 1<=len(w)<=3 or f<HOT or not cjk.match(W) or adre.search(W): continue
    if len(w)>1 and (core.get(w,0)<HOT*3 or w[0] in WEAK or w[-1] in WEAK): continue
    one[h].append((w,f))
for h in [h for h in out if len(h)==1]+list(one):
    l=sorted(one.get(h,[]),key=lambda x:-x[1])[:6]
    top=l[0][1] if l else 1
    # 差得太多的不算很可能
    out[h]=[(w,(.2 if i<3 and f>top*.12 else .05 if f>top*.04 else .02)-i*.001) for i,(w,f) in enumerate(l)]
out={h:l for h,l in out.items() if l}
daily={}
for l in open(os.path.join(HERE,'daily.txt'),encoding='utf8'):
    if l[0]!='#' and l.strip(): p=l.split(); daily[p[0]]=p[1:]
for h,ws in daily.items():
    # 前两个当作很可能，其余当作可能；统计出来的跟在后面
    rest=[(w,min(p,.029)) for w,p in out.get(h,[]) if w not in ws]
    out[h]=[(w,1-i*.01 if i<3 else .06-i*.001) for i,w in enumerate(ws)]+rest
lines=[]
def b(i,p): return 'a' if p>=.08 and i<3 else 'b' if p>=.03 else 'c'
for h,l in out.items():
    s='';last=''
    for i,(w,p) in enumerate(sorted(l,key=lambda x:-x[1])[:7]):
        k=b(i,p); s+=(k if k!=last else ' ')+w; last=k
    lines.append((h.encode(),h+'\t'+s))
lines.sort()
raw='\n'.join(x[1] for x in lines).encode()+b'\n'
open(os.path.join(HERE,'../../app/src/main/assets/ifboard/predict.dat'),'wb').write(raw); print(len(lines),len(raw),len(gzip.compress(raw,9)))
