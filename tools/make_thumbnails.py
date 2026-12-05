#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把出好的 8 张 1024 PNG 压成 512 WebP，放进 res/drawable-nodpi/。

用法：
    python tools/make_thumbnails.py <原图目录>

原图文件名要能对上 MAP 里的键（1红烧肉.png 之类）。文件名按 preset id 命名，
PresetAdapter 会按 preset_<id> 自动找到，不用改 Kotlin。
"""

import os
import sys

from PIL import Image

SRC = sys.argv[1] if len(sys.argv) > 1 else "."
DST = os.path.join(
    os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
    "app", "src", "main", "res", "drawable-nodpi",
)

# 出图时的序号 -> FoodPreset.id
MAP = {
    "1红烧肉.png": "braise",
    "2鸡翅.png": "caramel",
    "3青椒肉丝.png": "wok",
    "4白米饭.png": "rice",
    "5白灼虾.png": "clear",
    "6冰淇淋.png": "icy",
    "7面条.png": "none",
    "8番茄炒蛋.png": "bright",
}

SIZE = 512
QUALITY = 85


def main():
    os.makedirs(DST, exist_ok=True)
    total = 0

    for name, pid in MAP.items():
        src = os.path.join(SRC, name)
        if not os.path.isfile(src):
            print(f"缺图：{src}")
            continue

        im = Image.open(src).convert("RGB")
        w, h = im.size
        side = min(w, h)
        box = ((w - side) // 2, (h - side) // 2, (w - side) // 2 + side, (h - side) // 2 + side)
        im = im.crop(box).resize((SIZE, SIZE), Image.LANCZOS)

        dst = os.path.join(DST, f"preset_{pid}.webp")
        im.save(dst, "WEBP", quality=QUALITY, method=6)

        kb = os.path.getsize(dst) / 1024
        total += kb
        print(f"{name:14s} -> preset_{pid}.webp  {kb:6.1f} KB")

    print(f"合计 {total:.0f} KB")


if __name__ == "__main__":
    main()
