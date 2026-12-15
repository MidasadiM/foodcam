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

BODY = """**食光 0.1.35（vc52）** · 2026-12-15

这一版是一次集中补课：动效、手的反馈、分享、设置、相册翻页与多选、导入入库、相机出错、裁剪旋转，全在一版里。

**动效与手感**
- 点拍照键：那颗圆原地长满整屏再换页；按快门存完，同样的动作从快门里长出来进调色页
- 快门拆成「外环 + 内盘」两层，按下去只缩里面的白盘（0.86，松手回弹），外环不动
- 其余按钮统一按下去缩一点、松手带过冲弹回：主界面、拍摄页、调色页、看图页、关于页、更新页、滤镜格
- 页面过渡放慢了：长满整屏 320→420ms，缩回快门 240→320ms，图片淡入 180→260ms，滤镜面板 200→260ms
- 调色页和看图页接管了预测性返回：手指划到哪儿整页缩到哪儿，松手才真退出

**分享**
- 看图页新增「分享」，直接走系统分享面板；不再需要退回主屏去翻系统相册

**设置**
- 主界面右上角新增齿轮，进设置页：默认锐化、自动检查更新、软件更新、关于
- 以前这些只在「长按标题 → 关于」里，等于没有设置

**相册**
- 列表改成翻页加载：滚到底自动接下一页，不再只列最近 300 张
- 长按照片进多选，可批量删除（选中那张不加暗罩，能看清要删的是哪张）
- 从系统相册导入的图现在会立刻收进自己的相册：在调色页点取消也不会丢；
  调完色存盘是覆盖这一条，不会多出一张重复的

**拍摄**
- 相机起不来时不再只是一句 toast + 黑屏：中间给出原因和「点一下重试」

**调色**
- 新增裁剪（原始 / 1:1 / 4:3 / 3:2 / 16:9，居中裁）和 90° 旋转，预览与存盘走同一套变换
- 转屏后裁剪与旋转不会被还原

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