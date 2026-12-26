#!/bin/bash
# 主题色的默认值：全新安装 = 键盘跟主色；从 1.7.3 覆盖更新 = 键盘颜色一点不变、开关是关的。
# 用法：update-test.sh <1.7.3 的 Ifboard.app> <新的 Ifboard.app> <截图目录>
set -u
OLD=$1; NEW=$2; OUT=$3; mkdir -p "$OUT"
ID=io.github.wlaina.ifboard; KB=$ID.keyboard; FAIL=0
read -r TYPE RT < <(xcrun simctl list runtimes -j | python3 -c "
import json, sys
r = [r for r in json.load(sys.stdin)['runtimes'] if r['platform'] == 'iOS' and r['isAvailable'] and r['version'].startswith('18')][-1]
print([d for d in r['supportedDeviceTypes'] if d['name'] == 'iPhone 16'][0]['identifier'], r['identifier'])")
boot() { xcrun simctl boot "$DEV"; xcrun simctl bootstatus "$DEV" -b > /dev/null; }
# 每种情况一台新手机，互不影响
phone() {
  DEV=$(xcrun simctl create "upd-$1" "$TYPE" "$RT") || exit 1
  boot; xcrun simctl install "$DEV" "$2"
  xcrun simctl spawn "$DEV" defaults write -g AppleKeyboards -array "$KB" "en_US@sw=QWERTY;hw=Automatic"
  xcrun simctl spawn "$DEV" defaults write -g AppleKeyboardsExpanded -int 1
  xcrun simctl spawn "$DEV" defaults write com.apple.keyboard.preferences KeyboardLastUsed -string "$KB"
  xcrun simctl spawn "$DEV" defaults write com.apple.keyboard.preferences KeyboardsCurrentAndNext -array "$KB"
  xcrun simctl shutdown "$DEV"; boot
}
# 打开带输入框的测试页，等键盘出来截图。第一次启动键盘要准备词库，慢
look() {
  xcrun simctl launch --terminate-running-process "$DEV" $ID; sleep 45
  xcrun simctl io "$DEV" screenshot "$OUT/$1.png" > /dev/null 2>&1
  xcrun simctl terminate "$DEV" $ID; sleep 3
}
# 开关存的值：没有就打印 none
stored() {
  { xcrun simctl get_app_container "$DEV" $ID groups | cut -f2; xcrun simctl get_app_container "$DEV" $ID data; } | while read -r d; do
    [ -n "$d" ] && find "$d/Library/Preferences" -name '*ifboard*.plist' 2>/dev/null
  done | while read -r f; do plutil -extract 'ifboard\.theme\.unified_color' raw "$f" 2>/dev/null && break; done | grep -E '^(true|false)$' | head -1 | grep . || echo none
}
check() { if [ "$2" = "$3" ]; then echo "通过 $1：$2"; else echo "::error::$1：应为 $3，实际 $2"; FAIL=1; fi; }
# 键盘区域最多的几种颜色（底色、字母键、功能键）
colors() { python3 - "$OUT/$1.png" <<'PY'
import sys
from collections import Counter
from PIL import Image
im = Image.open(sys.argv[1]).convert('RGB'); w, h = im.size
c = Counter(im.crop((0, int(h * .68), w, int(h * .90))).getdata())
print(' '.join('%02x%02x%02x' % k for k, _ in sorted(c.most_common(3))))
PY
}

export SIMCTL_CHILD_IFB_TYPING=text

phone fresh "$NEW"
SIMCTL_CHILD_IFB_KEEP=1 look 全新安装
check "全新安装，开关" "$(stored)" true
FRESH=$(colors 全新安装); echo "全新安装的键盘颜色 $FRESH"
xcrun simctl shutdown "$DEV"

upgrade() { # 名字 旧版里的设置
  phone "$3" "$OLD"
  SIMCTL_CHILD_IFB_SET="$2" look "$1-1.7.3"
  check "$1，1.7.3 里没有这个开关" "$(stored)" none
  xcrun simctl install "$DEV" "$NEW"
  SIMCTL_CHILD_IFB_KEEP=1 look "$1-更新后"
  check "$1，更新后开关" "$(stored)" false
  A=$(colors "$1-1.7.3"); B=$(colors "$1-更新后")
  check "$1，更新后键盘颜色" "$B" "$A"
  [ "$B" != "$FRESH" ] || { echo "::error::$1：和跟主色时一样，等于没测出来"; FAIL=1; }
  xcrun simctl shutdown "$DEV"
}
upgrade 没挑过皮肤 "" plain
upgrade 挑过绿色 "ifboard.theme.style=custom|ifboard.theme.custom_seed=#4CAF50" picked
exit $FAIL
