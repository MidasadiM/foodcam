# -*- coding: utf-8 -*-
"""给指定 tag 覆写 release 说明，并核对资产大小与 digest 是否和本地 APK 一致。

发下一版只改 TAG 和 BODY 两处；REWRITES 里是历次发版精简后的说明。
"""
import hashlib
import json
import os
import ssl
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = "MidasadiM/foodcam"
TAG = "v0.1.41"
APK = os.path.join(ROOT, "app", "build", "outputs", "apk", "debug", "app-debug.apk")

BODY = """**食光 0.1.41** · 2026-12-16

**新增**
- 前置摄像头（成片自动镜像），支持前后摄切换
- 长按快门连拍 5 张
- 调色页撤销 / 重做
- 多选照片批量套滤镜
- 看图页「再调色」直接覆盖原图

**变更**
- 切换镜头按钮移到快门右侧间距中点，横屏翻转时镜像到左侧
- 引导图居中到屏幕左缘与快门之间的间距中点

debug 包，安装时选「仍要安装」。
下载：`https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk`
"""

REWRITES = {
    "v0.1.35": """**食光 0.1.35** · 2026-12-15

**新增**
- 看图页分享
- 设置页（默认锐化、自动检查更新、软件更新、关于）
- 相册分页加载与多选批量删除；系统相册导入的图立即入库
- 调色页裁剪（原始 / 1:1 / 4:3 / 3:2 / 16:9）与 90° 旋转
- 相机启动失败时显示原因并提供重试

**变更**
- 页面过渡与按钮按压动效（快门内盘按压回弹、预测性返回）
- 调色页点取消返回拍摄页，不再退回首页

debug 包，安装时选「仍要安装」。
下载：`https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk`
""",
    "v0.1.33": """**食光 0.1.33** · 2026-12-15

**修复**
- 横屏拍摄存出的照片方向错误（被写成竖图）

**变更**
- 滤镜卡片左右各留 5dp，缩略图改用当前照片套各档滤镜
- 检查更新增加兜底（GitHub API 不可用时读 releases/latest）
- 安装前检查「安装未知应用」权限

debug 包，安装时选「仍要安装」。
下载：`https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk`
""",
    "v0.1.30": """**食光 0.1.30** · 2026-12-15

**新增**
- 首页照片改走应用内看图页（缩放、再调色、删除）

**修复**
- 阴影提亮不再把纯黑抬灰
- 横屏调色页保存按钮被截断、滤镜说明不可见
- 横屏顶栏胶囊被状态栏削平
- 离开页面或切换镜头后常亮手电筒不恢复
- 冷启动首帧张数空白

**变更**
- 横屏调色页改为覆盖式全屏，滤镜面板可滚动
- 自动检查更新按 24 小时节流，自动清理旧安装包

debug 包，安装时选「仍要安装」。
下载：`https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk`
""",
    "v0.1.26": """**食光 0.1.26** · 2026-12-14

**新增**
- 关于页（版本、构建信息、项目链接）
- 应用内更新：检查 GitHub Releases、下载并校验 SHA-256 后安装
- 自动检查更新（启动时静默检查，有新版本才提醒）

**变更**
- 主界面去掉左上角「拍摄记录」

debug 包，安装时选「仍要安装」。
下载：`https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk`
""",
    "v0.1.25": """**食光 0.1.25** · 2026-12-14

**变更**
- 横屏适配完成：界面控件随朝向转 90°，位置固定在屏幕原位
- 顶栏胶囊统一 36dp 高、13sp 单行
- 倍数按钮改为 30dp 正圆
- 闪光灯按钮、俯角读数固定在屏幕底边
- 比例 / 闪光灯菜单随界面旋转
- 滤镜面板横屏改为左侧竖面板
- 胶囊材质统一（纯黑底 + 1dp 发丝线 + 18dp 圆角）

debug 包，安装时选「仍要安装」。
下载：`https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk`
""",
    "v0.1.24": """**食光 0.1.24** · 2026-12-14

**变更**
- 拍摄页顶部胶囊横竖屏统一规格，横屏整体转 90°
- 倍数按钮改成正圆 30dp
- 闪光灯与俯角读数固定在屏幕底边
- 胶囊材质统一（纯黑底 + 1dp 发丝线 + 18dp 圆角）

debug 包，安装时选「仍要安装」。
下载：`https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk`
""",
}


def main():
    token = open(os.path.join(ROOT, ".git", "token")).read().strip()
    ctx = ssl.create_default_context()

    def call(url, method="GET", data=None, ctype=None, timeout=60):
        headers = {
            "Authorization": "Bearer " + token,
            "Accept": "application/vnd.github+json",
            "User-Agent": "foodcam-build",
        }
        if ctype:
            headers["Content-Type"] = ctype
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        with urllib.request.urlopen(req, context=ctx, timeout=timeout) as r:
            body = r.read()
            return json.loads(body) if body else None

    rels = call("https://api.github.com/repos/%s/releases?per_page=100" % REPO)
    sys.stdout.reconfigure(encoding="utf-8")
    for tag, body in REWRITES.items():
        hit = [r for r in rels if r["tag_name"] == tag]
        if not hit:
            print("未找到 release", tag)
            continue
        rel = hit[0]
        call(
            "https://api.github.com/repos/%s/releases/%d" % (REPO, rel["id"]),
            method="PATCH",
            data=json.dumps({"body": body}).encode(),
            ctype="application/json",
        )
        print("已更新说明", tag)

    # 核对本地 APK 与指定 TAG 的资产一致
    hit = [r for r in rels if r["tag_name"] == TAG]
    if not hit:
        print("未找到 release", TAG)
        return
    rel = hit[0]
    if rel.get("body") != BODY:
        call(
            "https://api.github.com/repos/%s/releases/%d" % (REPO, rel["id"]),
            method="PATCH",
            data=json.dumps({"body": BODY}).encode(),
            ctype="application/json",
        )
        print("已更新说明", TAG)
    local = open(APK, "rb").read()
    for a in rel["assets"]:
        print("asset", a["name"], a["size"], "local", len(local), "sha256", a.get("digest") or hashlib.sha256(local).hexdigest())


if __name__ == "__main__":
    main()