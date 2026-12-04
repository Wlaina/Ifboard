#!/usr/bin/env python3
"""把安卓自适应图标（background shape + foreground vector）转换成 iOS 用的方形 SVG。

用法: android-icon-to-svg.py <res目录> <输出.svg>
只截取自适应图标 108dp 画布中间 72dp 的可见区域，和安卓启动器显示的范围一致。
"""
import sys
import xml.etree.ElementTree as ET

A = '{http://schemas.android.com/apk/res/android}'


def color(c):
    c = c.strip()
    if len(c) == 9:  # #AARRGGBB
        a = int(c[1:3], 16) / 255
        return f'#{c[3:]}', a
    return c, 1.0


def group(el, out):
    if el.tag == 'group':
        tx, ty = el.get(A + 'translateX', '0'), el.get(A + 'translateY', '0')
        sx, sy = el.get(A + 'scaleX', '1'), el.get(A + 'scaleY', '1')
        out.append(f'<g transform="translate({tx},{ty}) scale({sx},{sy})">')
        for ch in el:
            group(ch, out)
        out.append('</g>')
    elif el.tag == 'path':
        fill, alpha = color(el.get(A + 'fillColor', '#000000'))
        rule = 'evenodd' if el.get(A + 'fillType') == 'evenOdd' else 'nonzero'
        out.append(f'<path d="{el.get(A + "pathData")}" fill="{fill}" fill-opacity="{alpha}" fill-rule="{rule}"/>')


def main(res, dst):
    bg = ET.parse(f'{res}/drawable/ic_launcher_background.xml').getroot()
    bg_color, _ = color(bg.find('solid').get(A + 'color'))
    fg = ET.parse(f'{res}/drawable/ic_launcher_foreground.xml').getroot()
    vw, vh = fg.get(A + 'viewportWidth'), fg.get(A + 'viewportHeight')
    assert vw == vh == '108', '只支持 108x108 的自适应图标画布'
    out = ['<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="18 18 72 72">',
           f'<rect x="0" y="0" width="108" height="108" fill="{bg_color}"/>']
    for ch in fg:
        group(ch, out)
    out.append('</svg>')
    open(dst, 'w', encoding='utf-8').write('\n'.join(out))


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
