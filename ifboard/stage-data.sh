#!/bin/bash
# Ifboard: stage everything that goes into the single APK.
#   - Rime engine (librime.so + addon conf + base rime-data) taken from the plugin build
#   - rime-ice schemas / dictionaries / lua / opencc (shared data)
#   - the wanxiang grammar model is NOT bundled (~400 MB): the app downloads it on demand (ifboard/GrammarModel.kt)
#   - default clean setup imported on first run (assets/ifboard, gitignored)
# Env: RIME_ICE_DIR (rime-ice user dir on the PC)
set -e
cd "$(dirname "$0")/.."
RIME_ICE_DIR="${RIME_ICE_DIR:-$APPDATA/Rime}"
PLUGIN_APK=$(ls plugin/rime/build/outputs/apk/release/*arm64-v8a-release.apk | head -1)
A=app/src/main/assets
T=$(mktemp -d)
unzip -q -o "$PLUGIN_APK" -d "$T"
# 1. Rime engine as a built-in addon
mkdir -p app/src/main/jniLibs/arm64-v8a
cp "$T"/lib/arm64-v8a/*.so app/src/main/jniLibs/arm64-v8a/
mkdir -p $A/usr/share
cp -r "$T"/assets/usr/share/* $A/usr/share/
# 1b. 日语引擎 Anthy（几百 KB）随主程序带着，不用另装插件；20 MB 的词典由 App 按需下载（ifboard/JapaneseDict.kt）
ANTHY_APK=$(ls -t plugin/anthy/build/outputs/apk/release/*arm64-v8a-release.apk | head -1)
L=$(mktemp -d)
unzip -q -o "$ANTHY_APK" -d "$L"
cp "$L"/lib/arm64-v8a/*.so app/src/main/jniLibs/arm64-v8a/
rm -rf "$L"/assets/usr/share/anthy $A/usr/share/anthy
cp -r "$L"/assets/usr/share/* $A/usr/share/
rm -rf "$L"
# 「Anthy」没人认得，列表里直接叫日语
printf '%s\n' '[InputMethod]' 'Name=Japanese' 'Name[zh_CN]=日语' 'Name[zh_TW]=日語' 'Name[ja]=日本語' \
  'Icon=fcitx-anthy' 'LangCode=ja' 'Addon=anthy' 'Configurable=True' 'Label=あ' > $A/usr/share/fcitx5/inputmethod/anthy.conf
# 1b2. 韩语（Hangul）、越南语 Telex（Unikey）：引擎加起来 0.2 MB，直接带着，不用下载。
#      韩文转汉字的表有 6.7 MB 又很少用到，换成一行的占位（引擎没有这个文件会加载失败）
for p in hangul unikey; do
  X=$(mktemp -d); unzip -q -o "$(ls -t plugin/$p/build/outputs/apk/release/*arm64-v8a-release.apk | head -1)" -d "$X"
  cp "$X"/lib/arm64-v8a/lib$p.so app/src/main/jniLibs/arm64-v8a/
  cp -r "$X"/assets/usr/share/* $A/usr/share/
  rm -rf "$X"
done
echo '가:家:집 가' > $A/usr/share/libhangul/hanja/hanja.txt
printf '%s\n' '[InputMethod]' 'Name=Korean' 'Name[zh_CN]=韩语' 'Name[zh_TW]=韓語' 'Name[ko]=한국어' \
  'Icon=fcitx-hangul' 'LangCode=ko' 'Addon=hangul' 'Configurable=True' 'Label=한' > $A/usr/share/fcitx5/inputmethod/hangul.conf
printf '%s\n' '[InputMethod]' 'Name=Vietnamese (Telex)' 'Name[zh_CN]=越南语（Telex）' 'Name[zh_TW]=越南語（Telex）' 'Name[vi]=Tiếng Việt (Telex)' \
  'Icon=fcitx-unikey' 'LangCode=vi' 'Addon=unikey' 'Configurable=True' > $A/usr/share/fcitx5/inputmethod/unikey.conf
# 1c. 多语言与键盘布局：静态输入法声明（由 androidkeyboard 驱动）
mkdir -p $A/usr/share/fcitx5/inputmethod
cp ifboard/data/inputmethod/keyboard-*.conf $A/usr/share/fcitx5/inputmethod/
# 2. rime-ice shared data (overrides the plugin's default.yaml)
R=$A/usr/share/rime-data
cp -r "$RIME_ICE_DIR"/cn_dicts "$RIME_ICE_DIR"/en_dicts "$RIME_ICE_DIR"/lua "$RIME_ICE_DIR"/opencc $R/
# 随包的雾凇中文词典优先用单独存放的官方最新版（D:\Android\src\rime-ice-dicts，由 GitHub 下载并逐个核对 Git 摘要），
# 不去动电脑上自己用的 Rime 目录；没有这个目录时沿用上面的
ICE_DICTS="${RIME_ICE_DICTS:-$(cd .. && pwd)/rime-ice-dicts}"
if [ -d "$ICE_DICTS/cn_dicts" ]; then
  for f in 8105 41448 base ext others tencent; do cp "$ICE_DICTS/cn_dicts/$f.dict.yaml" $R/cn_dicts/; done
fi
# rime-ice's opencc dir (emoji only) replaces the plugin's rime-data/opencc -> usr/share/opencc symlink,
# so the 简→繁 switch (traditionalize, s2t.json) found no config and silently did nothing. Bring s2t back.
if [ -f $A/usr/share/opencc/s2t.json ]; then
  # 繁→简、香港字形、台湾字形：明月拼音、注音、五笔画要用
  for f in s2t.json STCharacters.ocd2 STPhrases.ocd2 t2s.json TSCharacters.ocd2 TSPhrases.ocd2 \
           t2hk.json HKVariants.ocd2 t2tw.json TWVariants.ocd2; do cp $A/usr/share/opencc/$f $R/opencc/; done
else
  echo "WARNING: usr/share/opencc not staged yet (run the app build once, then stage again); 简→繁 will not work" >&2
fi
# 电脑上换成万象词库后，用户目录里的 rime_ice.dict.yaml 就不是雾凇原版了：用备份的原文件
cp "$RIME_ICE_DIR"/*.schema.yaml "$RIME_ICE_DIR"/*.dict.yaml "$RIME_ICE_DIR"/symbols_*.yaml \
   "$RIME_ICE_DIR"/default.yaml "$R/"
if grep -q '^# Ifboard: wanxiang dictionary' $R/rime_ice.dict.yaml; then
  cp "$RIME_ICE_DIR"/rime_ice.dict.yaml.ifb_orig $R/rime_ice.dict.yaml || { echo "original rime_ice.dict.yaml not found" >&2; exit 1; }
fi
if [ -f "$RIME_ICE_DIR"/recipe.yaml ]; then cp "$RIME_ICE_DIR"/recipe.yaml "$R/"; fi
# the grammar model is downloaded by the app; drop any copy left from older builds
rm -f $R/*.gram
# the full pinyin schema (雾凇拼音, default for new users) must always be there
if [ ! -f "$RIME_ICE_DIR/rime_ice.schema.yaml" ]; then
  cp ifboard/data/rime_ice.schema.yaml $R/ || { echo "rime_ice.schema.yaml not found" >&2; exit 1; }
fi
# 其余双拼方案（和雾凇共用词库；默认不启用，在「输入方案」里勾选）
cp ifboard/data/schemas/*.schema.yaml $R/
# 用户导入的拼音词库（ifboard/UserDicts.kt 生成 ifb_user.dict.yaml）：所有用雾凇词库的方案都带上，没有这份文件时引擎会跳过
for f in $R/*.schema.yaml; do
  grep -q '^  packs: \[ifb_user\]' "$f" || sed -i '/^translator:/,/^[a-z_]*:$/ s/^  dictionary: rime_ice\b.*$/&\n  packs: [ifb_user]/' "$f"
done
# 导入的词库里自带编码的字词（ifb_codes.lua）：全拼和双拼都带上；九键、14/18 键打出来的不是原编码，用不上
for f in $R/rime_ice.schema.yaml $R/double_pinyin*.schema.yaml; do
  grep -q 'lua_filter@\*ifb_codes' "$f" || sed -i '0,/^    - simplifier@emoji/s//    - lua_filter@*ifb_codes\n    - simplifier@emoji/' "$f"
  grep -q 'lua_filter@\*ifb_codes' "$f" || { echo "ifb_codes not added to $f" >&2; exit 1; }
done
# 点拼音栏改前面的拼音（ifb_caret.lua）：放在最前面，键盘发来的键值别的处理器不认识
for f in $R/rime_ice.schema.yaml $R/double_pinyin*.schema.yaml $R/t9.schema.yaml; do
  [ -f "$f" ] || continue
  grep -q 'lua_processor@\*ifb_caret' "$f" || sed -i '0,/^  processors:.*$/s//&\n    - lua_processor@*ifb_caret/' "$f"
  grep -q 'lua_processor@\*ifb_caret' "$f" || { echo "ifb_caret not added to $f" >&2; exit 1; }
done
# 墨奇音形（小鹤双拼 + 开源形码，四码上屏）
mkdir -p $R/lua/sbxlm
cp ifboard/data/schemas/moqi/*.yaml $R/
cp -r ifboard/data/schemas/moqi/moqi_dicts $R/
cp ifboard/data/schemas/moqi/lua/sbxlm/*.lua $R/lua/sbxlm/
# Ifboard 自学习新词 / 个人补全词条（安卓与 Windows 共用的 Lua，Windows 端由 App 写进用户目录）
mkdir -p $R/lua
cp ifboard/data/lua/*.lua $R/lua/
# English word frequencies for glide typing (AOSP LatinIME en_US list, Apache-2.0, see ifboard/data/NOTICE.LatinIME)
cp ifboard/data/ifb_en_freq.tsv $R/en_dicts/
# 3. first-run import (unified public defaults; personal settings/phrases/userdb sync via WebDAV)
U=$A/ifboard
rm -rf $U; mkdir -p $U/rime $U/config/conf
for s in rime_ice double_pinyin_flypy; do
  printf '%s\n' '# Generated by Ifboard Android (Public Default)' 'patch:' '  grammar:' \
    '    language: wanxiang-lts-zh-hans' '    collocation_max_length: 6' \
    '    collocation_min_length: 3' '    collocation_penalty: -14' '    non_collocation_penalty: -6' \
    '    weak_collocation_penalty: -100' '    rear_penalty: -20' '  translator/contextual_suggestions: false' \
    '  translator/max_homophones: 8' '  engine/filters/+: [ lua_filter@*ifb_learn ]' \
    '  engine/processors/@before 0: lua_processor@*ifb_forget' > $U/rime/$s.custom.yaml
done
for s in double_pinyin double_pinyin_mspy double_pinyin_sogou double_pinyin_abc double_pinyin_ziguang double_pinyin_jiajia t9 ifb_pinyin_14 ifb_pinyin_18; do
  cp $U/rime/double_pinyin_flypy.custom.yaml $U/rime/$s.custom.yaml
done
# 可下载中文方案清单（安卓与 Windows 共用同一份）
mkdir -p $U/catalog
cp ifboard/data/catalog/schemas.json $U/catalog/schemas.json
printf '%s\n' '[Groups/0]' 'Name=Default' 'Default Layout=us' 'DefaultIM=rime' '' \
  '[Groups/0/Items/0]' 'Name=rime' 'Layout=' '' \
  '[Groups/0/Items/1]' 'Name=keyboard-us' 'Layout=' '' \
  '[GroupOrder]' '0=Default' > $U/config/profile
printf '%s\n' '[Behavior]' 'ShowInputMethodInformation=False' \
  'ShowInputMethodInformationWhenFocusIn=False' 'ShowFirstInputMethodInformation=False' > $U/config/config
# 一键部署用的 Cloudflare 中转脚本（ifboard/clipsync/RelayDeployer.kt 上传它）
cp cloudflare/relay/src/index.js $U/relay.js
# 自动联想的数据（ifboard/predict/make-predict.py 生成）
cp ifboard/predict/predict.dat $U/predict.dat
# 日语：边打边给候选，第一次按空格就列出全部候选
printf '%s\n' '[General]' 'NTriggersToShowCandWin=1' 'PredictOnInput=True' > $U/config/conf/anthy.conf
printf 'EnableWordHint=True\nPageSize=5\nInsertSpace=True\n' > $U/config/conf/androidkeyboard.conf
rm -rf "$T"
du -sh app/src/main/jniLibs $A/usr/share/rime-data $U
