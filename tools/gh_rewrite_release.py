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
TAG = "v0.1.35"
APK = os.path.join(ROOT, "app", "build", "outputs", "apk", "debug", "app-debug.apk")

BODY = """**食光 0.1.35（vc50）** · 2026-12-15

这一版补的是页面之间的动画：以前点一下画面直接换一页，返回是瞬间跳回，整体偏生硬。

**页面之间**
- 主界面点拍照键：那颗黄圆原地长成整屏，再换成拍摄页（容器变换）
- 拍摄页按快门存完：同样的动作从快门里长出来，再进调色页
  - 不用系统转场的原因：拍摄页要等相机绑上才有画面，系统转场早跑完了，露出来是黑的；自己的遮罩能顶住这段空窗
- 调色页的返回 / 取消 / 保存成功三条路统一「缩回快门」，不再有时有动画有时没有

**返回跟手（预测性返回）**
- 开了 `enableOnBackInvokedCallback`，调色页和看图页接管了返回手势的进度回调
- 手指划到哪儿整页缩到哪儿（退 6%、略淡、朝滑动方向偏最多 24dp），松手才真的退出，抬手就弹回
- 横屏下不做「缩回快门」，改成淡出：调色页横过来窗口是真转了，和拍摄页那个锁竖屏的坐标系对不上，硬缩会缩到屏幕中间

**页面内部**
- 调色页图解码完 180ms 淡入，遮罩盖过来时是黑的，图直接蹦出来会闪
- 看图页大图同样淡入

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