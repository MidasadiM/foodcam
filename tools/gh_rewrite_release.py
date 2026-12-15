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
TAG = "v0.1.33"
APK = os.path.join(ROOT, "app", "build", "outputs", "apk", "debug", "app-debug.apk")

BODY = """**食光 0.1.33（vc48）** · 2026-12-15

这一版主要是把「横着拍、存出来却是竖图」这件事堵掉，另外并进了上游的更新兜底，滤镜卡片也松开了间距。

**方向**
- 横着拿手机拍，存出来的就是横向照片（不再被写成 3:4 竖图）
  - 根因：`ImageCapture.targetRotation` 只在朝向回调里赋值，而回调可能比相机绑定更早回来，绑定时又没补一次，于是永远停在竖屏默认值
  - 现在绑定相机时、按快门前各对齐一次，锁屏朝向下也不会漏

**调色页**
- 滤镜卡片左右各留 5dp，八格不再粘成一排；选中黄框周围也有留白
- 卡片缩略图是「当前这张照片套各档滤镜」，横着比的是滤镜本身

**更新与安装**
- 上游并进来的：GitHub API 限流或被拦时退到 `releases/latest` 读版本号，不再直接报错
- 装包前先检查「安装未知应用」权限，缺权限时直接给出可跳转的提示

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