# -*- coding: utf-8 -*-
"""给 v0.1.30 覆写 release 说明，并核对资产大小与 digest 是否和本地 APK 一致。"""
import hashlib
import json
import os
import ssl
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = "MidasadiM/foodcam"
TAG = "v0.1.30"
APK = os.path.join(ROOT, "app", "build", "outputs", "apk", "debug", "app-debug.apk")

BODY = """**食光 0.1.30（vc45）** · 2026-12-15

修掉上游 0.1.27–0.1.29 带进来的几处问题，并把横屏这条线整体收拾了一遍。

**调色与画面**
- 阴影提亮不再把纯黑一起抬亮（黑位发灰）：新增 `SHADOW_FLOOR`，亮度 0 处严格不动，AGSL shader 同步
- 横屏调色页重排成覆盖式全屏：收起系统栏，「返回」和当前滤镜名压在照片角上，右侧面板分段、保存钉在最底
  - 顺带修掉保存按钮被切掉大半、滤镜说明被挤成 0dp 看不见

**横屏拍摄页**
- 横屏收起系统栏后顶栏给够上沿间距，整颗转 90° 的胶囊不再被状态栏下沿削平（「胶囊左边被截」）
- 滤镜面板横屏可滚动，档位再多也不会把面板撑破

**交互与稳定性**
- 首页点照片改走应用内看图页：捏合缩放、双击放大、可再调色或删除
- 调色页点「取消」回到拍摄页继续拍，不再一路退回首页
- 常亮手电筒在离开页面、切换镜头后会自动恢复
- 冷启动首帧就带上次的张数，不再先空白再出内容
- 自动检查更新按 24 小时节流；`cache/update` 里的旧包和半截 `.part` 会自己清掉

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