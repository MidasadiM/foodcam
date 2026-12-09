# -*- coding: utf-8 -*-
"""画一张对照图：横屏时用户到底看到什么（把竖屏帧整体逆时针转 90°）。

只画矩形/圆，验证的是「提示词条」和「引导图」的相对位置。
"""
from PIL import Image, ImageDraw

S = 2.0          # 每 dp 几个像素
W, H = 360, 792  # 竖屏帧（dp）
BARS = 24        # bars.bottom 假设值（dp），只影响整体高度，不影响相对关系


def dp(v):
    return int(round(v * S))


def draw_frame(hint_box, label):
    img = Image.new("RGB", (dp(W), dp(H)), (18, 18, 20))
    d = ImageDraw.Draw(img, "RGBA")

    def rect(x0, y0, x1, y1, fill, outline, width=2, text=None):
        d.rectangle([dp(x0), dp(y0), dp(x1), dp(y1)], fill=fill, outline=outline, width=width)
        if text:
            d.text((dp(x0) + 6, dp(y0) + 4), text, fill=(255, 255, 255))

    # 顶部：滤镜胶囊 / 姿态读数 / 构图 按钮
    rect(16, 24, 130, 60, (255, 255, 255, 24), (200, 200, 200, 120), text="滤镜")
    rect(160, 24, 200, 60, (255, 255, 255, 18), (200, 200, 200, 100))
    rect(280, 24, 344, 60, (255, 255, 255, 18), (200, 200, 200, 100), text="构图")

    # 引导图
    rect(93, 470, 181, 558, (255, 170, 70, 40), (255, 170, 70, 220), text="图")
    # 提示词「框」本身（未旋转的 200x34，可能伸到屏幕外）
    x0, y0 = hint_box
    d.rectangle([dp(x0), dp(y0), dp(x0 + 200), dp(y0 + 34)],
                outline=(120, 200, 255, 90), width=2)
    # 提示词旋转后可见的那根条
    cx, cy = x0 + 100, y0 + 17
    rect(cx - 17, cy - 100, cx + 17, cy + 100, (120, 200, 255, 55), (120, 200, 255, 230), text="词")

    # 焦段三档
    for i, step in enumerate(("1x", "2x", "3x")):
        r = 26
        cxx = 180 + (i - 1) * 62
        d.ellipse([dp(cxx - r), dp(576), dp(cxx + r), dp(606)], outline=(220, 220, 220, 200), width=2)
        d.text((dp(cxx) - 8, dp(582)), step, fill=(230, 230, 230))
    # 曝光条
    d.rectangle([dp(68), dp(612), dp(292), dp(648)], outline=(200, 200, 200, 120), width=2)
    # 快门
    d.ellipse([dp(141), dp(693 - 39), dp(219), dp(693 + 39)], outline=(255, 255, 255, 230), width=3)
    # 手机底部系统条
    d.rectangle([0, dp(792 - BARS + 6), dp(W), dp(792 - BARS + 10)], fill=(120, 120, 120, 120))

    # 这是竖屏帧。用户横着拿，看到的是它逆时针转 90° 后的样子。
    view = img.rotate(90, expand=True)
    dv = ImageDraw.Draw(view)
    dv.text((10, 6), label, fill=(255, 120, 120))
    return view


before = draw_frame((37, 792 - (BARS + 88) - 34), "v0.1.17  提示词在引导图右边")
after = draw_frame((-32, 792 - (BARS + 237) - 34), "v0.1.18  提示词到引导图正下方")

gap = Image.new("RGB", (before.width, before.height * 2 + 20), (10, 10, 10))
gap.paste(before, (0, 0))
gap.paste(after, (0, before.height + 20))
gap.save("mock_hint_check.png")
print("ok", gap.size)
