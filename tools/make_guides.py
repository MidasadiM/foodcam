"""生成拍摄引导图：矢量稿（SVG）+ 位预览（PNG）。

同一套几何两种输出，改参数只改一处。几何定义在 build()，渲染在 render_svg()
和 render_png()，两边共用 G 里的图元列表。

图本身不带文字——96dp 的图上放字看不清，角度靠手机倾斜和基准虚线表达。

用法：
    python tools/make_guides.py
"""

import math
import os
import sys

from PIL import Image, ImageDraw, ImageFont

OUT_SVG = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                       "docs", "design", "guides")
OUT_PNG = r"E:\Backups\Documents\deepseek-harness\default-workspace\tools\_scratch\guide-preview"

SIZE = 240
BRAND = (0xC4, 0x65, 0x3A)
INK = (0x3A, 0x34, 0x2E)
SCREEN = (0x55, 0x50, 0x4A)
CARD = (0x14, 0x12, 0x10)

# id, 名字, 手机角度(0=水平, 正=顺时针), 手机中心, 食物中心, 食物色, 桌面色, 是否画基准虚线
GUIDES = [
    ("braise",  "酱色",   0,  (120, 64),  (120, 178), (0x6B, 0x2D, 0x1A), (0xC9, 0xB3, 0x95), False),
    ("caramel", "焦糖",  45,  (74, 88),   (162, 176), (0xC2, 0x60, 0x1F), (0x35, 0x31, 0x2D), True),
    ("wok",     "锅香",  45,  (74, 88),   (162, 176), (0x3F, 0x7A, 0x2A), (0xD4, 0xC3, 0xA6), True),
    ("rice",    "奶白",   0,  (120, 64),  (120, 178), (0xF2, 0xED, 0xE2), (0x4A, 0x40, 0x38), False),
    ("clear",   "清爽",   0,  (120, 64),  (120, 178), (0xE8, 0x83, 0x6A), (0xD3, 0xC2, 0xA9), False),
    ("icy",     "冰镇",  45,  (74, 88),   (162, 176), (0xF3, 0xC7, 0xC7), (0xA8, 0xC6, 0xDB), True),
    ("none",    "原图", -16,  (120, 78),  (120, 178), (0x8C, 0x84, 0x7A), (0x6B, 0x63, 0x5A), True),
    ("bright",  "提亮", -16,  (120, 78),  (120, 178), (0xB9, 0xAE, 0x9C), (0x4F, 0x47, 0x3F), True),
    # 第 4 条要求的通用示例，当前没有预设用到平视，留作扩展
    ("sample-flat",   "示例·俯拍", 0,  (120, 64),  (120, 178), (0xD9, 0xB5, 0x8A), (0xC9, 0xB3, 0x95), False),
    ("sample-angle",  "示例·45°", 45,  (74, 88),   (162, 176), (0xD9, 0xB5, 0x8A), (0xC9, 0xB3, 0x95), True),
    ("sample-level",  "示例·平视", 90, (44, 164),  (150, 178), (0xD9, 0xB5, 0x8A), (0xC9, 0xB3, 0x95), True),
]

PHONE_LEN = 76
PHONE_THICK = 12
TABLE_Y = 198
FOOD_RX = 46
FOOD_RY = 17
# 视锥半角。手机主摄垂直视场大约 50°，示意图里照这个开，两条线在食物处
# 的间距刚好等于盘子的直径，包得住又不宽得离谱。
HALF_FOV = 25.0


def rot(px, py, cx, cy, deg):
    rad = math.radians(deg)
    c, s = math.cos(rad), math.sin(rad)
    dx, dy = px - cx, py - cy
    return (cx + dx * c - dy * s, cy + dx * s + dy * c)


def phone_corners(cx, cy, deg, length=PHONE_LEN):
    hl, ht = length / 2, PHONE_THICK / 2
    base = [(cx - hl, cy - ht), (cx + hl, cy - ht), (cx + hl, cy + ht), (cx - hl, cy + ht)]
    return [rot(x, y, cx, cy, deg) for x, y in base]


def lighten(rgb, amount):
    return tuple(min(255, int(c + (255 - c) * amount)) for c in rgb)


def font(size):
    for name in ("msyh.ttc", "msyhbd.ttc", "simhei.ttf"):
        path = os.path.join(r"C:\Windows\Fonts", name)
        if os.path.isfile(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default()


def build(guide):
    gid, _label, deg, phone_c, food_c, food_col, table_col, show_axis = guide
    prims = []

    # 卡片底
    prims.append(("rect", 0, 0, SIZE, SIZE, 22, CARD, None, 0))

    # 桌面
    prims.append(("line", 18, TABLE_Y, SIZE - 18, TABLE_Y, table_col, 3.0, None))

    # 食物：底色 + 提亮的内圈，缩到 96dp 才看得出是个圆的东西而不是一滩色块
    prims.append(("ellipse", food_c[0], food_c[1] + 4, FOOD_RX, FOOD_RY, None, table_col, 2.0))
    prims.append(("ellipse", food_c[0], food_c[1], FOOD_RX, FOOD_RY, food_col, None, 0))
    prims.append(("ellipse", food_c[0], food_c[1] - 3, FOOD_RX - 13, FOOD_RY - 7,
                  lighten(food_col, 0.22), None, 0))

    # 基准水平虚线（只在有角度的图上画，一眼能看出偏了多少）
    if show_axis and abs(deg) > 5:
        prims.append(("line", max(8, phone_c[0] - 46), phone_c[1],
                      min(SIZE - 8, phone_c[0] + 46), phone_c[1],
                      (0x7A, 0x72, 0x68), 1.4, (5, 5)))

    # 手机。竖着的在侧视图里会显得过长，缩短一点找平
    length = 62 if abs(deg) >= 75 else PHONE_LEN
    corners = phone_corners(phone_c[0], phone_c[1], deg, length)
    prims.append(("poly", corners, INK, None, 0))
    # 屏幕面：角 3 和角 2 那一边，画一条亮线当屏幕
    prims.append(("line", corners[3][0], corners[3][1], corners[2][0], corners[2][1], SCREEN, 5, None))

    # 视锥：顶点在屏幕面中点的镜头上，两条边向外张开，食物在开口中间。
    # 交点就是摄像头本身，不是食物——线是"从这里看出去"的意思。
    lens = ((corners[3][0] + corners[2][0]) / 2, (corners[3][1] + corners[2][1]) / 2)
    dx, dy = food_c[0] - lens[0], food_c[1] - lens[1]
    dist = math.hypot(dx, dy)
    base = math.degrees(math.atan2(dx, dy))  # 以"朝正下方"为 0
    reach = dist * 1.15

    for delta in (-HALF_FOV, HALF_FOV):
        a = math.radians(base + delta)
        ux, uy = math.sin(a), math.cos(a)
        # 碰到桌面或画布边缘就停，别让线拖着穿出画面
        t = reach
        if uy > 0.01:
            t = min(t, (TABLE_Y - lens[1]) / uy)
        if ux > 0.01:
            t = min(t, (SIZE - 14 - lens[0]) / ux)
        elif ux < -0.01:
            t = min(t, (14 - lens[0]) / ux)
        t = max(t, 24.0)
        ex = lens[0] + ux * t
        ey = lens[1] + uy * t
        prims.append(("line", lens[0], lens[1], ex, ey, BRAND, 3.6, None))

    # 镜头点：两条线的交汇处，实心标出来
    prims.append(("circle", lens[0], lens[1], 4.2, BRAND, None, 0))

    return prims


def hexs(rgb, alpha=None):
    r, g, b = rgb
    if alpha is None:
        return f"#{r:02X}{g:02X}{b:02X}"
    return f"#{r:02X}{g:02X}{b:02X}" if alpha >= 1 else f"rgba({r},{g},{b},{alpha})"


def render_svg(prims, path):
    parts = [
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{SIZE}" height="{SIZE}" '
        f'viewBox="0 0 {SIZE} {SIZE}">'
    ]
    for p in prims:
        kind = p[0]
        if kind == "rect":
            _, x, y, w, h, r, fill, stroke, sw = p
            parts.append(
                f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}" '
                f'fill="{hexs(fill)}" />'
            )
        elif kind == "line":
            _, x1, y1, x2, y2, color, width, dash = p
            dash_attr = f' stroke-dasharray="{dash[0]} {dash[1]}"' if dash else ""
            parts.append(
                f'<line x1="{x1:.1f}" y1="{y1:.1f}" x2="{x2:.1f}" y2="{y2:.1f}" '
                f'stroke="{hexs(color)}" stroke-width="{width}" stroke-linecap="round"{dash_attr} />'
            )
        elif kind == "poly":
            _, pts, fill, stroke, sw = p
            d = " ".join(f"{x:.1f},{y:.1f}" for x, y in pts)
            parts.append(f'<polygon points="{d}" fill="{hexs(fill)}" />')
        elif kind == "ellipse":
            _, cx, cy, rx, ry, fill, stroke, sw = p
            fill_attr = hexs(fill) if fill else "none"
            if stroke:
                parts.append(
                    f'<ellipse cx="{cx}" cy="{cy}" rx="{rx}" ry="{ry}" '
                    f'fill="{fill_attr}" stroke="{hexs(stroke)}" stroke-width="{sw}" />'
                )
            else:
                parts.append(f'<ellipse cx="{cx}" cy="{cy}" rx="{rx}" ry="{ry}" fill="{fill_attr}" />')
        elif kind == "circle":
            _, cx, cy, r, fill, stroke, sw = p
            fill_attr = hexs(fill) if fill else "none"
            attrs = f'fill="{fill_attr}"'
            if stroke:
                attrs += f' stroke="{hexs(stroke)}" stroke-width="{sw}"'
            parts.append(f'<circle cx="{cx}" cy="{cy}" r="{r}" {attrs} />')
    parts.append("</svg>")
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(parts))


def render_png(prims, path, scale=2):
    img = Image.new("RGBA", (SIZE * scale, SIZE * scale), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    s = scale

    def pt(t):
        return (t[0] * s, t[1] * s)

    for p in prims:
        kind = p[0]
        if kind == "rect":
            _, x, y, w, h, r, fill, stroke, sw = p
            draw.rounded_rectangle([x * s, y * s, (x + w) * s, (y + h) * s], r * s, fill=fill)
        elif kind == "line":
            _, x1, y1, x2, y2, color, width, dash = p
            if dash:
                # 手动画虚线
                total = math.hypot(x2 - x1, y2 - y1)
                if total > 0:
                    dx, dy = (x2 - x1) / total, (y2 - y1) / total
                    step, on = dash[0] + dash[1], True
                    d = 0.0
                    while d < total:
                        end = min(d + (dash[0] if on else dash[1]), total)
                        if on:
                            draw.line([pt((x1 + dx * d, y1 + dy * d)),
                                       pt((x1 + dx * end, y1 + dy * end))],
                                      fill=color, width=max(1, int(width * s)))
                        d = end
                        on = not on
            else:
                draw.line([pt((x1, y1)), pt((x2, y2))], fill=color,
                          width=max(1, int(round(width * s))))
        elif kind == "poly":
            _, pts, fill, stroke, sw = p
            draw.polygon([pt(q) for q in pts], fill=fill)
        elif kind == "ellipse":
            _, cx, cy, rx, ry, fill, stroke, sw = p
            box = [(cx - rx) * s, (cy - ry) * s, (cx + rx) * s, (cy + ry) * s]
            if fill:
                draw.ellipse(box, fill=fill)
            if stroke:
                draw.ellipse(box, outline=stroke, width=max(1, int(sw * s)))
        elif kind == "circle":
            _, cx, cy, r, fill, stroke, sw = p
            box = [(cx - r) * s, (cy - r) * s, (cx + r) * s, (cy + r) * s]
            if fill:
                draw.ellipse(box, fill=fill)
            if stroke:
                draw.ellipse(box, outline=stroke, width=max(1, int(sw * s)))

    img.save(path)


def render_ui_position(path):
    """竖屏和横屏各画一张摆位示意，单位是 dp 缩到 0.73 倍。"""
    k = 0.728
    pad, gap = 16, 24
    portrait_w, portrait_h = int(412 * k), int(892 * k)
    landscape_w, landscape_h = portrait_h, portrait_w

    total_w = pad * 2 + portrait_w + gap + landscape_w
    total_h = pad * 2 + portrait_h + 20
    sheet = Image.new("RGB", (total_w, total_h), (10, 9, 8))
    draw = ImageDraw.Draw(sheet)
    f = font(12)

    def screen(x, y, w, h):
        draw.rounded_rectangle([x, y, x + w, y + h], 14, outline=(70, 64, 58), width=2)
        # 取景内容用一条淡淡的斜线示意
        draw.line([x + 10, y + h - 10, x + w - 10, y + 10], fill=(30, 28, 26), width=2)

    def shutter(cx, by, d=78 * k):
        r = d / 2
        draw.ellipse([cx - r, by - d, cx + r, by], outline=(196, 101, 58), width=3)
        draw.ellipse([cx - r + 4, by - d + 4, cx + r - 4, by - 4], outline=(120, 62, 36), width=2)

    def guide_block(x, y, s, label):
        draw.rounded_rectangle([x, y, x + s, y + s], 10, fill=(30, 26, 22),
                               outline=(196, 101, 58), width=2)
        draw.text((x + 6, y + s / 2 - 7), label, fill=(240, 230, 220), font=f)

    def note(x, y, text):
        draw.text((x, y), text, fill=(150, 140, 130), font=f)

    # 竖屏
    px, py = pad, pad + 18
    note(px, pad - 2, "竖屏")
    screen(px, py, portrait_w, portrait_h)
    sx = px + portrait_w / 2
    sby = py + portrait_h - 36 * k
    shutter(sx, sby)
    g = 88 * k
    gx = sx - 39 * k - 16 * k - g
    guide_block(gx, sby - g, g, "引导图")
    draw.line([gx + g + 4, sby - g / 2, sx - 39 * k - 10, sby - g / 2],
              fill=(196, 101, 58), width=1)

    # 横屏
    lx, ly = pad + portrait_w + gap, pad + 18
    note(lx, pad - 2, "横屏")
    screen(lx, ly, landscape_w, landscape_h)
    sxx = lx + landscape_w - 24 * k - 39 * k
    sbyy = ly + landscape_h - 16 * k
    shutter(sxx, sbyy)
    g2 = 96 * k
    guide_block(sxx + 39 * k - g2, sbyy - 78 * k - 12 * k - g2, g2, "引导图")

    sheet.save(path)
    print(path)


RES_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                       "app", "src", "main", "res", "drawable-nodpi")


def export_drawables():
    """导出给 Android 用的位图。

    引导图显示 88–96dp，480px 已经是 5x 密度，够清楚了。纯色块压成 WebP
    每张只有几 KB，比转 VectorDrawable 省事——SVG 留作设计源。
    """
    os.makedirs(RES_DIR, exist_ok=True)
    for guide in GUIDES:
        gid = guide[0].replace("-", "_")
        prims = build(guide)
        render_png(prims, os.path.join(RES_DIR, f"guide_{gid}.webp"), scale=2)
    print(f"导出了 {len(GUIDES)} 张到 {RES_DIR}")


def main():
    os.makedirs(OUT_SVG, exist_ok=True)
    os.makedirs(OUT_PNG, exist_ok=True)

    for guide in GUIDES:
        gid = guide[0]
        prims = build(guide)
        svg_path = os.path.join(OUT_SVG, f"guide_{gid}.svg")
        png_path = os.path.join(OUT_PNG, f"guide_{gid}.png")
        render_svg(prims, svg_path)
        render_png(prims, png_path)
        print(f"{gid}: {svg_path}")

    # 全部拼一张，方便一眼横向比对（前八张是预设，后三张是通用示例）
    tiles = [Image.open(os.path.join(OUT_PNG, f"guide_{g[0]}.png")) for g in GUIDES]
    gap = 8
    tw = tiles[0].width
    cols = 4
    rows = (len(tiles) + cols - 1) // cols
    sheet = Image.new(
        "RGB",
        (tw * cols + gap * (cols - 1), tw * rows + gap * (rows - 1)),
        (10, 9, 8),
    )
    for i, tile in enumerate(tiles):
        x = (i % cols) * (tw + gap)
        y = (i // cols) * (tw + gap)
        sheet.paste(tile, (x, y), tile)
    out = os.path.join(OUT_PNG, "guides_all.png")
    sheet.save(out)
    print(out)

    render_ui_position(os.path.join(OUT_PNG, "ui_position.png"))
    export_drawables()


if __name__ == "__main__":
    main()
