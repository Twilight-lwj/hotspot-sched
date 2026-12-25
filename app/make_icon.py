#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成黑底启动图标资源：
  res/drawable/ic_launcher_foreground.xml   自适应图标前景（白色 Wi-Fi 弧线）
  res/mipmap-anydpi-v26/ic_launcher.xml     自适应图标（纯黑底 + 前景 + 单色）
  res/values/colors.xml                     ic_launcher_bg = #000000
  res/mipmap-*/ic_launcher.png              旧式/兜底 PNG（黑底圆角方块 + 白色弧线）

用法：python3 make_icon.py   （需要 Pillow）
"""
import math
import os

from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(ROOT, "res")

DESIGN = 108.0
CX, CY = 54.0, 72.0            # 弧线圆心
RADII = (13.0, 26.0, 39.0)     # 三条弧线半径
A0, A1 = 230.0, 310.0          # 弧线起止角（PIL：3 点钟为 0°，顺时针）
STROKE = 6.0
DOT_CX, DOT_CY, DOT_R = 54.0, 78.0, 5.6
GLYPH_SCALE = 0.82            # 符号缩放（底色不变，仅把 Wi-Fi 符号改小）
GLYPH_CX, GLYPH_CY = 54.0, 56.8

DENSITIES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}


def fmt(v):
    return ("%.2f" % v).rstrip("0").rstrip(".")


def gx(x):
    return (x - GLYPH_CX) * GLYPH_SCALE + GLYPH_CX


def gy(y):
    return (y - GLYPH_CY) * GLYPH_SCALE + GLYPH_CY


def arc_points(r):
    x0 = gx(CX + r * math.cos(math.radians(A0)))
    y0 = gy(CY + r * math.sin(math.radians(A0)))
    x1 = gx(CX + r * math.cos(math.radians(A1)))
    y1 = gy(CY + r * math.sin(math.radians(A1)))
    return x0, y0, x1, y1


def write_vector():
    paths = []
    for r in RADII:
        x0, y0, x1, y1 = arc_points(r)
        rr = r * GLYPH_SCALE
        paths.append(
            '    <path android:strokeColor="#FFFFFF" android:strokeWidth="%s"\n'
            '        android:strokeLineCap="round"\n'
            '        android:pathData="M%s,%s A%s,%s 0 0 1 %s,%s" />' % (
                fmt(STROKE * GLYPH_SCALE), fmt(x0), fmt(y0), fmt(rr), fmt(rr), fmt(x1), fmt(y1)))
    dr = DOT_R * GLYPH_SCALE
    paths.append(
        '    <path android:fillColor="#FFFFFF" android:pathData="M%s,%s m-%s,0 a%s,%s 0 1,0 %s,0 a%s,%s 0 1,0 -%s,0" />' % (
            fmt(gx(DOT_CX)), fmt(gy(DOT_CY)), fmt(dr), fmt(dr), fmt(dr),
            fmt(dr * 2), fmt(dr), fmt(dr), fmt(dr * 2)))
    xml = ('<?xml version="1.0" encoding="utf-8"?>\n'
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
           '    android:width="108dp"\n'
           '    android:height="108dp"\n'
           '    android:viewportWidth="108"\n'
           '    android:viewportHeight="108">\n'
           + "\n".join(paths) + "\n</vector>\n")
    d = os.path.join(RES, "drawable")
    os.makedirs(d, exist_ok=True)
    with open(os.path.join(d, "ic_launcher_foreground.xml"), "w", encoding="utf-8") as f:
        f.write(xml)


def write_adaptive():
    d = os.path.join(RES, "mipmap-anydpi-v26")
    os.makedirs(d, exist_ok=True)
    with open(os.path.join(d, "ic_launcher.xml"), "w", encoding="utf-8") as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n'
                '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
                '    <background android:drawable="@color/ic_launcher_bg" />\n'
                '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
                '    <monochrome android:drawable="@drawable/ic_launcher_foreground" />\n'
                '</adaptive-icon>\n')
    v = os.path.join(RES, "values")
    os.makedirs(v, exist_ok=True)
    cp = os.path.join(v, "colors.xml")
    with open(cp, "w", encoding="utf-8") as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n'
                '<resources>\n'
                '    <color name="ic_launcher_bg">#000000</color>\n'
                '</resources>\n')


def render_png(size):
    """旧式图标：黑底圆角方块 + 白色 Wi-Fi 弧线（4x 超采样后缩小抗锯齿）。"""
    ss = 4
    W = size * ss
    img = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    dr = ImageDraw.Draw(img)
    radius = W * 0.22
    dr.rounded_rectangle([0, 0, W - 1, W - 1], radius=radius, fill=(0, 0, 0, 255))

    scale = 1.28 * GLYPH_SCALE
    ccx, ccy = GLYPH_CX, GLYPH_CY
    u = W / DESIGN

    def tx(x):
        return ((x - ccx) * scale + 54.0) * u

    def ty(y):
        return ((y - ccy) * scale + 54.0) * u

    w = STROKE * scale * u
    cap = w / 2.0
    for r in RADII:
        steps = max(48, int(r * scale * u))
        for i in range(steps + 1):
            ang = math.radians(A0 + (A1 - A0) * i / steps)
            px = tx(CX + r * math.cos(ang))
            py = ty(CY + r * math.sin(ang))
            dr.ellipse([px - cap, py - cap, px + cap, py + cap], fill=(255, 255, 255, 255))
    dr.ellipse([tx(DOT_CX - DOT_R), ty(DOT_CY - DOT_R),
                tx(DOT_CX + DOT_R), ty(DOT_CY + DOT_R)], fill=(255, 255, 255, 255))
    return img.resize((size, size), Image.LANCZOS)


def main():
    write_vector()
    write_adaptive()
    for name, px in DENSITIES.items():
        d = os.path.join(RES, "mipmap-" + name)
        os.makedirs(d, exist_ok=True)
        render_png(px).save(os.path.join(d, "ic_launcher.png"), optimize=True)
        print("res/mipmap-%s/ic_launcher.png (%dpx)" % (name, px))


if __name__ == "__main__":
    main()
