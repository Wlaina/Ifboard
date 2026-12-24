#pragma once
#include <windows.h>
#include <algorithm>
#include <cstdint>
#include <vector>

// 方案可以自带「中 / 英」图标（雾凇系就是一套纯白的字），放在浅色背景上看不见。
// 单色的图标在这里按背景换色或加描边，彩色图标原样不动。
namespace mono_icon {

struct Pixels {
  int w = 0, h = 0;
  std::vector<uint32_t> argb;  // 从上到下，不预乘
};

inline bool Read(HICON icon, Pixels& out) {
  ICONINFO info = {};
  if (!icon || !GetIconInfo(icon, &info))
    return false;
  bool ok = false;
  BITMAP bm = {};
  if (info.hbmColor && GetObjectW(info.hbmColor, sizeof(bm), &bm) &&
      bm.bmWidth > 0 && bm.bmHeight > 0 && bm.bmWidth <= 512 &&
      bm.bmHeight <= 512) {
    out.w = bm.bmWidth;
    out.h = bm.bmHeight;
    out.argb.assign((size_t)out.w * out.h, 0);
    BITMAPINFO bi = {};
    bi.bmiHeader.biSize = sizeof(bi.bmiHeader);
    bi.bmiHeader.biWidth = out.w;
    bi.bmiHeader.biHeight = -out.h;
    bi.bmiHeader.biPlanes = 1;
    bi.bmiHeader.biBitCount = 32;
    bi.bmiHeader.biCompression = BI_RGB;
    HDC dc = GetDC(NULL);
    ok = GetDIBits(dc, info.hbmColor, 0, out.h, out.argb.data(), &bi,
                   DIB_RGB_COLORS) == out.h;
    ReleaseDC(NULL, dc);
  }
  if (info.hbmColor)
    DeleteObject(info.hbmColor);
  if (info.hbmMask)
    DeleteObject(info.hbmMask);
  return ok;
}

inline HICON Make(const Pixels& p) {
  BITMAPINFO bi = {};
  bi.bmiHeader.biSize = sizeof(bi.bmiHeader);
  bi.bmiHeader.biWidth = p.w;
  bi.bmiHeader.biHeight = -p.h;
  bi.bmiHeader.biPlanes = 1;
  bi.bmiHeader.biBitCount = 32;
  bi.bmiHeader.biCompression = BI_RGB;
  void* bits = nullptr;
  HBITMAP color =
      CreateDIBSection(NULL, &bi, DIB_RGB_COLORS, &bits, NULL, 0);
  if (!color || !bits) {
    if (color)
      DeleteObject(color);
    return NULL;
  }
  std::copy(p.argb.begin(), p.argb.end(), static_cast<uint32_t*>(bits));
  const std::vector<BYTE> zeros((size_t)((p.w + 15) / 16 * 2) * p.h, 0);
  HBITMAP mask = CreateBitmap(p.w, p.h, 1, 1, zeros.data());
  ICONINFO info = {TRUE, 0, 0, mask, color};
  HICON icon = mask ? CreateIconIndirect(&info) : NULL;
  if (mask)
    DeleteObject(mask);
  DeleteObject(color);
  return icon;
}

// 1 = 单色浅字，-1 = 单色深字，0 = 彩色、有明暗，或者没有透明背景
inline int ToneOf(const Pixels& p) {
  size_t light = 0, dark = 0, clear = 0;
  for (uint32_t c : p.argb) {
    const int a = c >> 24;
    if (a < 32)
      ++clear;
    if (a < 128)
      continue;
    const int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
    if ((std::max)({r, g, b}) - (std::min)({r, g, b}) > 24)
      return 0;
    if (r >= 200)
      ++light;
    else if (r <= 70)
      ++dark;
    else
      return 0;
  }
  if (clear * 5 < p.argb.size())
    return 0;
  if (light && !dark)
    return 1;
  return dark && !light ? -1 : 0;
}

// 看不清时返回换好颜色的新图标（原来的会销毁），否则原样返回
inline HICON ForTaskbar(HICON icon, bool light_taskbar) {
  Pixels p;
  if (!Read(icon, p) || ToneOf(p) != (light_taskbar ? 1 : -1))
    return icon;
  const uint32_t rgb = light_taskbar ? 0x1f1f1f : 0xffffff;
  for (uint32_t& c : p.argb)
    c = (c & 0xff000000) | rgb;
  HICON made = Make(p);
  if (!made)
    return icon;
  DestroyIcon(icon);
  return made;
}

// 光标旁的提示没有底色，单色字加一圈反色描边，放在什么页面上都看得见
inline HICON WithOutline(HICON icon) {
  Pixels p;
  if (!Read(icon, p))
    return icon;
  const int tone = ToneOf(p);
  if (!tone)
    return icon;
  const int radius = (std::max)(1, p.w / 16);
  const int inner = tone > 0 ? 0xff : 0x1f, outer = tone > 0 ? 0x1f : 0xff;
  Pixels o = p;
  for (int y = 0; y < p.h; ++y)
    for (int x = 0; x < p.w; ++x) {
      int around = 0;
      for (int dy = -radius; dy <= radius; ++dy)
        for (int dx = -radius; dx <= radius; ++dx) {
          const int xx = x + dx, yy = y + dy;
          if (dx * dx + dy * dy <= radius * radius + 1 && xx >= 0 && yy >= 0 &&
              xx < p.w && yy < p.h)
            around = (std::max)(around, (int)(p.argb[yy * p.w + xx] >> 24));
        }
      const int a = p.argb[y * p.w + x] >> 24;
      // 字叠在描边上面
      const int alpha = a + around * (255 - a) / 255;
      const int v =
          alpha ? (inner * a * 255 + outer * around * (255 - a)) / (alpha * 255)
                : 0;
      const int tint = (std::min)(255, v);
      o.argb[y * p.w + x] =
          ((uint32_t)alpha << 24) | (tint << 16) | (tint << 8) | tint;
    }
  HICON made = Make(o);
  if (!made)
    return icon;
  DestroyIcon(icon);
  return made;
}

}  // namespace mono_icon
