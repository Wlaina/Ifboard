#!/usr/bin/env python3
"""把安卓设置里的矢量图标转成 iOS 资源（单色模板图），两端图标完全一样。

用法: android-icons-to-assets.py <安卓 res 目录> <Assets.xcassets>
安卓那边换了图标再跑一次，把结果一起提交。
"""
import json
import os
import sys
import xml.etree.ElementTree as ET

A = '{http://schemas.android.com/apk/res/android}'
ICONS = {
    'common': 'ic_ifb_cat_common', 'languages': 'ic_baseline_language_24', 'dictionary': 'ic_ifb_cat_dictionary',
    'candidates': 'ic_ifb_cat_candidates', 'translate': 'ic_gb_g_translate', 'gestures': 'ic_ifb_cat_gestures',
    'keys': 'ic_ifb_cat_keys', 'feedback': 'ic_ifb_cat_feedback', 'toolbar': 'ic_ifb_cat_toolbar',
    'autofill': 'ic_ifb_cat_autofill', 'tablet': 'ic_ifb_cat_tablet', 'appearance': 'ic_ifb_cat_appearance',
    'keystyle': 'ic_ifb_cat_keystyle', 'size': 'ic_ifb_cat_size', 'clipboard': 'ic_baseline_content_paste_24',
    'sync': 'ic_ifb_cat_sync', 'backup': 'ic_ifb_cat_backup', 'advanced': 'ic_ifb_cat_advanced', 'about': 'ic_ifb_cat_about',
}


def visible(c):
    return bool(c) and 'transparent' not in c and not (len(c) == 9 and c[1:3] == '00')


def walk(el, out):
    if el.tag == 'group':
        assert not el.get(A + 'rotation'), '没处理旋转'
        t = f"translate({el.get(A + 'translateX', '0')},{el.get(A + 'translateY', '0')})"
        out.append(f"<g transform=\"{t} scale({el.get(A + 'scaleX', '1')},{el.get(A + 'scaleY', '1')})\">")
        for ch in el:
            walk(ch, out)
        out.append('</g>')
    elif el.tag == 'path':
        at = [f'd="{el.get(A + "pathData")}"', f'fill="{"#000" if visible(el.get(A + "fillColor")) else "none"}"']
        if el.get(A + 'fillType') == 'evenOdd':
            at.append('fill-rule="evenodd"')
        if visible(el.get(A + 'strokeColor')):
            at += ['stroke="#000"', f'stroke-width="{el.get(A + "strokeWidth", "0")}"',
                   f'stroke-linecap="{el.get(A + "strokeLineCap", "butt")}"',
                   f'stroke-linejoin="{el.get(A + "strokeLineJoin", "miter")}"']
        out.append(f'<path {" ".join(at)}/>')


def main(res, assets):
    for name, src in ICONS.items():
        root = ET.parse(f'{res}/drawable/{src}.xml').getroot()
        w, h = root.get(A + 'viewportWidth'), root.get(A + 'viewportHeight')
        out = [f'<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 {w} {h}">']
        for ch in root:
            walk(ch, out)
        out.append('</svg>\n')
        d = f'{assets}/cat_{name}.imageset'
        os.makedirs(d, exist_ok=True)
        open(f'{d}/icon.svg', 'w', encoding='utf-8', newline='\n').write('\n'.join(out))
        json.dump({'images': [{'filename': 'icon.svg', 'idiom': 'universal'}], 'info': {'author': 'xcode', 'version': 1},
                   'properties': {'preserves-vector-representation': True, 'template-rendering-intent': 'template'}},
                  open(f'{d}/Contents.json', 'w', encoding='utf-8', newline='\n'), indent=2)
    print(len(ICONS), '个图标')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
