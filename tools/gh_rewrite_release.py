# -*- coding: utf-8 -*-
"""给指定 tag 覆写 release 说明，并核对资产大小与 digest 是否和本地 APK 一致。

发下一版只改 TAG 和 BODY 两处。
"""
import hashlib
import json
import os
import ssl
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = "MidasadiM/foodcam"
TAG = "v0.1.34"
APK = os.path.join(ROOT, "app", "build", "outputs", "apk", "debug", "app-debug.apk")

BODY = """**食光 0.1.34（vc49）** · 2026-12-15

这一版加的是触感反馈：以前点哪儿都只有视觉变化，手上没感觉，用起来偏生硬。

**三档手感，各管一件事**
- 轻点：选滤镜格、拖亮度/强度滑杆、点照片进看图、返回、删除前
- 中档：开滤镜面板、切比例、切镜头倍数、开关锐化、保存、再调色
- 最实一下：真正按快门、保存成功、删除成功、长按「食光」进关于页

**几个刻意的细节**
- 快门那一下给在按下去的瞬间，不等保存回调——中间隔几百毫秒，等存完再震只会让人觉得按键没反应
- 滑杆节流：强度每跨 5%、亮度每跨 2 格才震一次，一路拖过去不会变成电钻
- 按住看原图，按下和松开各给一下（画面会跳回原图，没反馈容易以为是手抖）
- 跟系统「触感反馈」总开关走，系统里关了应用就全静音
- 机器不支持这几个原生预置效果时，退回一次极短的普通振动，不会变成「点了没感觉」

顺带保留 0.1.33 的全部内容：横拍不再存成 3:4 竖图、滤镜卡片 10dp 间距、上游的更新兜底与安装权限检查。

debug 包，装的时候系统会拦一下，选「仍要安装」。

固定下载地址（永远指向最新一版）：
`https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk`
"""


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

    rel = call("https://api.github.com/repos/%s/releases/tags/%s" % (REPO, TAG))
    print("release id=%d tag=%s body_len=%d" % (rel["id"], rel["tag_name"], len(rel["body"] or "")))

    call(
        "https://api.github.com/repos/%s/releases/%d" % (REPO, rel["id"]),
        method="PATCH",
        data=json.dumps({"body": BODY}).encode(),
        ctype="application/json",
    )
    print("说明已覆写")

    rel = call("https://api.github.com/repos/%s/releases/tags/%s" % (REPO, TAG))
    local = open(APK, "rb").read()
    sha = hashlib.sha256(local).hexdigest()
    asset = rel["assets"][0]
    print("本地 size=%d sha256=%s" % (len(local), sha))
    print("远端 size=%s digest=%s" % (asset["size"], asset.get("digest")))
    ok = asset["size"] == len(local) and (asset.get("digest") or "").replace("sha256:", "") == sha
    print("一致性：" + ("通过" if ok else "不一致，需要重传"))
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())