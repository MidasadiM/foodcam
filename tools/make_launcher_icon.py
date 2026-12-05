"""生成 App 启动图标：深底 + 暖橙光圈，不带文字。

光圈的叶片缝是斜的，不是径向放射线——每条缝从八边形一个顶点沿着边的方向
延长到外圆，八条拼起来才有「叶片在转」的感觉。

按 4 倍超采样再缩小，避免 PIL 画线没有抗锯齿。

用法：
    python tools/make_launcher_icon.py
"""

import math
import os

from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
DOCS = os.path.join(ROOT, "docs", "design")

DENSITIES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

BG = (18, 16, 14, 255)        # #12100E
FG = (196, 101, 58, 255)      # #C4653A


def ray_hits_circle(x0, y0, dx, dy, cx, cy, r):
    """从 (x0,y0) 沿 (dx,dy) 走，和圆的交点；取正方向那个。"""
    ox, oy = x0 - cx, y0 - cy
    a = dx * dx + dy * dy
    b = 2 * (ox * dx + oy * dy)
    c = ox * ox + oy * oy - r * r
    disc = b * b - 4 * a * c
    if disc < 0:
        return None
    t = (-b + math.sqrt(disc)) / (2 * a)
    if t <= 0:
        return None
    return x0 + t * dx, y0 + t * dy


def render(size: int) -> Image.Image:
    scale = 4
    s = size * scale
    im = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)

    radius = int(s * 0.22)
    d.rounded_rectangle([0, 0, s - 1, s - 1], radius=radius, fill=BG)

    cx = cy = s / 2.0
    line = max(int(s * 0.034), scale * 2)
    outer = s * 0.34
    inner = s * 0.15

    # 外圈：把叶片收住，不然线条悬空像碎线
    d.ellipse(
        [cx - outer, cy - outer, cx + outer, cy + outer],
        outline=(196, 101, 58, 145),
        width=max(int(line * 0.6), scale),
    )

    # 中间八边形孔
    pts = []
    for i in range(8):
        a = math.radians(-90 + i * 45)
        pts.append((cx + inner * math.cos(a), cy + inner * math.sin(a)))

    d.polygon(pts, outline=FG, width=line)

    # 叶片缝：从每个顶点沿该条边的方向延长到外圆
    for i in range(8):
        p1 = pts[i]
        p2 = pts[(i + 1) % 8]
        dx = p2[0] - p1[0]
        dy = p2[1] - p1[1]
        hit = ray_hits_circle(p2[0], p2[1], dx, dy, cx, cy, outer * 0.95)
        if hit:
            d.line([p2, hit], fill=FG, width=line)

    return im.resize((size, size), Image.LANCZOS)


def main():
    for folder, size in DENSITIES.items():
        path = os.path.join(RES, folder, "ic_launcher.png")
        render(size).save(path)
        print("%-16s %dpx  %.1f KB" % (folder, size, os.path.getsize(path) / 1024))

    big = os.path.join(DOCS, "ic_launcher_512.png")
    render(512).save(big)
    print("%-16s %dpx  %.1f KB" % ("docs/design", 512, os.path.getsize(big) / 1024))


if __name__ == "__main__":
    main()
