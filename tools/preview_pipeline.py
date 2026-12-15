"""把 ColorPipeline 的处理链复刻到 Python，用真实照片先看效果。

不用装 APK 也能验参数：公式和 app/src/main/java/com/foodcam/ColorPipeline.kt
逐行对应，预设值抄自 FoodPreset.kt。改 Kotlin 那边时记得同步改这里，
否则看到的就不是手机上跑出来的东西。

用法：
    python tools/preview_pipeline.py [输出目录]
"""

import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

SRC = r"E:\剪辑\美食相机APP\滤镜页"
OUT = sys.argv[1] if len(sys.argv) > 1 else r"E:\Backups\Documents\deepseek-harness\default-workspace\tools\_scratch\foodcam-preview"

# 和 ColorPipeline.kt 的常量一一对应
LUMA = np.array([0.2126, 0.7152, 0.0722], dtype=np.float32)
WARM_GAIN = 0.12
TINT_GAIN = 0.10
HIGHLIGHT_KNEE = 0.78
HIGHLIGHT_WIDTH = 0.20
SHADOW_KNEE = 0.42
SHADOW_WIDTH = 0.30

# id, 文件, warmth, saturation, contrast, vignette, tint, highlights, shadows
PRESETS = [
    ("酱色", "1红烧肉.png", 0.55, 1.10, 0.98, 0.10, 0.05, -0.30, 0.12),
    ("焦香", "2鸡翅.png", 0.60, 1.08, 1.06, 0.10, 0.03, -0.35, 0.15),
    ("锅香", "3青椒肉丝.png", 0.52, 1.14, 1.04, 0.06, 0.06, -0.32, 0.10),
    ("奶白", "4白米饭.png", 0.10, 1.00, 1.01, 0.02, 0.08, -0.40, 0.0),
    ("清爽", "5白灼虾.png", 0.02, 1.02, 1.00, 0.02, 0.02, -0.20, 0.0),
    ("冰镇", "6冰淇淋.png", -0.15, 1.12, 0.98, 0.02, 0.00, -0.28, 0.0),
    ("原图", "7面条.png", 0.00, 1.00, 1.00, 0.00, 0.00, 0.00, 0.0),
    ("提亮", "8白粥.png", 0.05, 1.00, 0.92, 0.00, 0.00, -0.15, 0.18),
]


def knee(distance, width):
    return width * (1.0 - np.exp(-np.maximum(distance, 0.0) / width))


def tone_at(level, highlights, shadows):
    return (highlights * knee(level - HIGHLIGHT_KNEE, HIGHLIGHT_WIDTH)
            + shadows * knee(SHADOW_KNEE - level, SHADOW_WIDTH))


def apply_pipeline(rgb, warmth, saturation, contrast, vignette, tint, highlights,
                   shadows=0.0, neutral_protect=1.0, sharpen=0.0):
    """rgb: float32 HxWx3, 0..1 sRGB。顺序必须和 ColorPipeline.apply 一致。

    sharpen 是调色页可选的后置轻度锐化，离线预览只对颜色做对比，这里保留参数但不模拟。
    """
    c = rgb.astype(np.float32).copy()

    # 1. 色温 / tint：低饱和中性色（白、灰）按 neutral_protect 少带色
    chroma0 = c.max(axis=-1) - c.min(axis=-1)
    x = np.clip((chroma0 - 0.02) / 0.06, 0.0, 1.0)
    neutral_mask = 1.0 - x * x * (3.0 - 2.0 * x)
    neutral_keep = 1.0 - neutral_protect * neutral_mask
    warm_eff = warmth * neutral_keep
    tint_eff = tint * neutral_keep

    c[..., 0] *= 1.0 + warm_eff * WARM_GAIN
    c[..., 1] *= 1.0 - tint_eff * TINT_GAIN
    c[..., 2] *= 1.0 - warm_eff * WARM_GAIN

    # 2. 对比
    c = (c - 0.5) * contrast + 0.5
    c = np.clip(c, 0.0, 1.0)

    # 3. 高光 / 阴影：亮度域算曝光量，乘回 RGB 保色相
    level = c @ LUMA
    tone = tone_at(level, highlights, shadows)
    gain = np.where(level > 1e-4, (level + tone) / np.maximum(level, 1e-4), 1.0)
    c = np.clip(c * gain[..., None], 0.0, 1.0)

    # 4. 饱和
    level2 = c @ LUMA
    c = level2[..., None] + (c - level2[..., None]) * saturation
    c = np.clip(c, 0.0, 1.0)

    # 5. 暗角
    if vignette > 0.005:
        h, w = c.shape[:2]
        yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
        dist = np.hypot(xx - w / 2.0, yy - h / 2.0)
        radius = np.hypot(w, h) * 0.55
        t = np.clip((dist / radius - 0.5) / 0.5, 0.0, 1.0)
        alpha = t * (vignette * 0.8)
        c = c * (1.0 - alpha[..., None])

    return c


def load(path, width=420):
    img = Image.open(path).convert("RGB")
    ratio = width / img.width
    img = img.resize((width, int(img.height * ratio)), Image.LANCZOS)
    return np.asarray(img, dtype=np.float32) / 255.0


def to_image(arr):
    return Image.fromarray((np.clip(arr, 0, 1) * 255 + 0.5).astype(np.uint8))


def font(size):
    for name in ("msyh.ttc", "msyhbd.ttc", "simhei.ttf"):
        path = os.path.join(r"C:\Windows\Fonts", name)
        if os.path.isfile(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default()


def pair_sheet(items, title):
    """每组左右并排：原图 | 处理后。items = [(label, orig, processed)]"""
    pad, gap, label_h = 12, 10, 26
    cell_w, cell_h = items[0][1].width, items[0][1].height
    width = pad * 2 + cell_w * 2 + gap
    height = label_h + (cell_h + label_h + gap) * len(items) + pad

    sheet = Image.new("RGB", (width, height), (24, 22, 20))
    draw = ImageDraw.Draw(sheet)
    draw.text((pad, 6), title, fill=(230, 220, 210), font=font(15))

    y = label_h
    for label, orig, processed in items:
        draw.text((pad, y), f"{label}  原图", fill=(150, 140, 130), font=font(13))
        draw.text((pad + cell_w + gap, y), f"{label}  处理后", fill=(196, 101, 58), font=font(13))
        y += label_h - 4
        sheet.paste(orig, (pad, y))
        sheet.paste(processed, (pad + cell_w + gap, y))
        y += cell_h + gap
    return sheet


def highlight_sheet(path):
    """同一张图：不压高光 vs 压高光，专门看反光和白瓷盘。"""
    rgb = load(path, 560)
    before = apply_pipeline(rgb, 0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
    after = apply_pipeline(rgb, 0.0, 1.0, 1.0, 0.0, 0.0, -0.40)

    pad, gap = 12, 10
    w, h = before.shape[1], before.shape[0]
    sheet = Image.new("RGB", (pad * 2 + w * 2 + gap, h + 34 + pad), (24, 22, 20))
    draw = ImageDraw.Draw(sheet)
    draw.text((pad, 8), "高光压制 off", fill=(150, 140, 130), font=font(14))
    draw.text((pad + w + gap, 8), "高光压制 -0.40", fill=(196, 101, 58), font=font(14))
    sheet.paste(to_image(before), (pad, 30))
    sheet.paste(to_image(after), (pad + w + gap, 30))
    return sheet


def vignette_sheet(path, title):
    """同一张图四档暗角，看多重才不显闷。"""
    rgb = load(path, 360)
    levels = [0.0, 0.08, 0.12, 0.18]
    tiles = []
    for v in levels:
        out = apply_pipeline(rgb, 0.55, 1.10, 0.98, v, 0.05, -0.30, 0.0)
        tiles.append((v, out))

    pad, gap, label_h = 12, 8, 24
    w, h = tiles[0][1].shape[1], tiles[0][1].shape[0]
    sheet = Image.new(
        "RGB",
        (pad * 2 + (w + gap) * len(tiles) - gap, h + label_h + pad),
        (24, 22, 20),
    )
    draw = ImageDraw.Draw(sheet)
    draw.text((pad, 5), title, fill=(210, 200, 190), font=font(14))
    for i, (v, img) in enumerate(tiles):
        x = pad + i * (w + gap)
        sheet.paste(to_image(img), (x, label_h))
        color = (240, 230, 220) if v else (150, 140, 130)
        draw.text((x + 5, label_h + 5), f"vignette {v:.2f}", fill=color, font=font(13))
    return sheet


def curve_chart():
    """亮度 → 曝光量。看 knee 的形状和量级合不合手。"""
    w, h, pad = 720, 360, 48
    chart = Image.new("RGB", (w, h), (24, 22, 20))
    draw = ImageDraw.Draw(chart)

    def x_of(level):
        return pad + level * (w - pad * 2)

    def y_of(tone):
        # tone 范围固定 -0.10..0.08：负号压高光，正号提阴影
        return pad + (0.08 - tone) / 0.18 * (h - pad * 2)

    # 网格
    for level in [0.0, 0.25, 0.5, 0.75, 1.0]:
        x = x_of(level)
        draw.line([(x, pad), (x, h - pad)], fill=(48, 44, 40))
        draw.text((x - 8, h - pad + 6), f"{level:.2f}", fill=(120, 112, 104), font=font(11))
    zero_y = y_of(0.0)
    draw.line([(pad, zero_y), (w - pad, zero_y)], fill=(90, 84, 78))
    draw.text((6, zero_y - 7), "0", fill=(150, 140, 130), font=font(11))

    colors = [(196, 101, 58), (230, 160, 70), (200, 90, 90),
              (220, 220, 210), (120, 190, 200), (130, 150, 230)]
    levels = np.linspace(0, 1, 200)
    for (label, _f, _w, _s, _c, _v, _t, hl, shadows), color in zip(PRESETS[:6], colors):
        tones = tone_at(levels, hl, shadows)
        points = [(x_of(l), y_of(t)) for l, t in zip(levels, tones)]
        draw.line(points, fill=color, width=2)
        draw.text((w - pad + 2, y_of(tones[-1]) - 6), label, fill=color, font=font(11))

    draw.text((pad, 10), "亮度 → 曝光量（负值压高光，正值提阴影）", fill=(210, 200, 190), font=font(14))
    return chart


def main():
    os.makedirs(OUT, exist_ok=True)
    items = []
    for label, filename, warmth, sat, contrast, vignette, tint, hl, shadows in PRESETS:
        path = os.path.join(SRC, filename)
        if not os.path.isfile(path):
            print(f"跳过 {filename}：找不到")
            continue
        rgb = load(path)
        processed = apply_pipeline(rgb, warmth, sat, contrast, vignette, tint, hl, shadows)
        items.append((label, to_image(rgb), to_image(processed)))

    for i in range(0, len(items), 4):
        sheet = pair_sheet(items[i:i + 4], "食光 · 调色链第一步（高光压制 + tint）")
        out = os.path.join(OUT, f"compare_{i // 4 + 1}.png")
        sheet.save(out)
        print(out)

    hl = highlight_sheet(os.path.join(SRC, "1红烧肉.png"))
    out = os.path.join(OUT, "highlight.png")
    hl.save(out)
    print(out)

    for filename, title in [
        ("1红烧肉.png", "暗角强度 · 红烧肉（原设定 0.18，最重的一档）"),
        ("2鸡翅.png", "暗角强度 · 鸡翅（原设定 0.16）"),
    ]:
        sheet = vignette_sheet(os.path.join(SRC, filename), title)
        out = os.path.join(OUT, f"vignette_{filename.split('.')[0]}.png")
        sheet.save(out)
        print(out)

    curve = curve_chart()
    out = os.path.join(OUT, "curve.png")
    curve.save(out)
    print(out)


if __name__ == "__main__":
    main()
