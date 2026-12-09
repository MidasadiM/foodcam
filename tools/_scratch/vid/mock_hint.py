# -*- coding: utf-8 -*-
"""横屏对照图：竖屏帧 + 控件转 90°，把帧整体转过去就是用户看到的样子。

上：手机逆时针转（ROTATION_90）  下：顺时针转（ROTATION_270）
"""
from PIL import Image, ImageDraw

S = 2.0
W, H = 360, 792
BARS = 20   # 从截图反推的 bars.bottom

GUIDE = 88
HW, HH = 200, 30


def dp(v):
    return int(round(v * S))


def frame(flipped):
    img = Image.new("RGB", (dp(W), dp(H)), (16, 16, 18))
    d = ImageDraw.Draw(img, "RGBA")

    def box(x0, y0, x1, y1, fill, outline, w=2):
        d.rectangle([dp(x0), dp(y0), dp(x1), dp(y1)], fill=fill, outline=outline, width=w)

    # 顶部工具条
    box(16, 24, 130, 60, (255, 255, 255, 20), (190, 190, 190, 110))
    box(280, 24, 344, 60, (255, 255, 255, 20), (190, 190, 190, 110))
    # 焦段 + 曝光
    for i in range(3):
        cx = 180 + (i - 1) * 62
        d.ellipse([dp(cx - 24), dp(576), dp(cx + 24), dp(606)], outline=(210, 210, 210, 170), width=2)
    box(68, 612, 292, 648, None, (200, 200, 200, 120))
    # 快门
    d.ellipse([dp(141), dp(658), dp(219), dp(736)], outline=(255, 255, 255, 220), width=3)

    # 说明块
    gl = (W - GUIDE - 37) if flipped else 37
    box(gl, 648, gl + GUIDE, 736, (255, 170, 70, 45), (255, 170, 70, 230))
    cx = (W - 3 - HH // 2) if flipped else (3 + HH // 2)
    cy = H - (BARS + 36) - 15 - 85   # = 636
    box(cx - HH // 2, cy - HW // 2, cx + HH // 2, cy + HW // 2,
        (120, 200, 255, 55), (120, 200, 255, 230))

    return img


def label(view, text):
    d = ImageDraw.Draw(view)
    d.text((10, 6), text, fill=(255, 120, 120))


a = frame(False).rotate(90, expand=True)
label(a, "ROTATION_90 / 逆时针：图在快门下方，词在图左侧那条")
b = frame(True).rotate(-90, expand=True)
label(b, "ROTATION_270 / 顺时针：镜像到快门另一侧")

out = Image.new("RGB", (a.width, a.height * 2 + 16), (0, 0, 0))
out.paste(a, (0, 0))
out.paste(b, (0, a.height + 16))
out.save("mock_hint_check.png")
print("ok", out.size)
