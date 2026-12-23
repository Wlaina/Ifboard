"""重做标题字体 ifb_title.ttf（安卓和电脑共用）：常用字加上界面里出现过的所有字。
用法: python make-title-font.py NotoSerifSC[wght].ttf
原字体: https://github.com/google/fonts/tree/main/ofl/notoserifsc （OFL）"""
import glob,os,shutil,sys
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer
from fontTools import subset
R=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))+'/'
old=TTFont(R+'app/src/main/res/font/ifb_title.ttf'); w=old['OS/2'].usWeightClass
cs=set(old.getBestCmap())
for a in range(0xB0,0xD8):          # GB2312 一级汉字：常用字
    for b in range(0xA1,0xFF):
        try: cs.add(ord(bytes([a,b]).decode('gb2312')))
        except UnicodeDecodeError: pass
for g in ('app/src/main/res/values*/*.xml','app/src/main/java/**/*.kt','windows/IfboardWin/**/*.xaml','windows/IfboardWin/**/*.cs'):
    for f in glob.glob(R+g,recursive=True):
        if '/obj/' in f.replace('\\','/'): continue
        cs|={ord(c) for c in open(f,encoding='utf8',errors='ignore').read() if 0x4E00<=ord(c)<=0x9FFF or 0x3000<=ord(c)<0x3040 or 0xFF00<=ord(c)<0xFFF0}
f=TTFont(sys.argv[1]); f=instancer.instantiateVariableFont(f,{'wght':w})
o=subset.Options(); o.hinting=False; o.notdef_outline=True
s=subset.Subsetter(o); s.populate(unicodes=cs); s.subset(f)
for r in list(f['name'].names):
    if r.nameID in (1,4): r.string='Noto Serif SC'   # 电脑端按这个名字找字体
    if r.nameID in (16,17,21,22,25): f['name'].names.remove(r)
f['OS/2'].usWeightClass=w; A=R+'app/src/main/res/font/ifb_title.ttf'; f.save(A); shutil.copy(A,R+'windows/IfboardWin/Assets/ifb_title.ttf')
print(len(cs),'个字',os.path.getsize(A),'字节')
