"""把当前 debug APK 发成一个新的 GitHub Release。

为什么每次发新版而不是替换旧资产：Releases 列表页显示的是「发布时间」，
替换同一 Release 里的 APK 不会改它，页面永远停在创建那天，看着像没更新。
每次建一个新 tag，列表最上面就是当天。

用法：
    python tools/gh_upload_apk.py            # 自动算下一个版本号
    python tools/gh_upload_apk.py v0.2.0     # 指定 tag

走 urllib + 显式 CA 路径，因为这台机器上 git/curl 的 schannel 读不到证书存储。
"""

import json
import os
import re
import ssl
import subprocess
import sys
import time
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = "MidasadiM/foodcam"
TOKEN_FILE = os.path.join(ROOT, ".git", "token")
# 这台机器的系统证书存储读不到，得显式指定 CA；别的机器不用设
CA_FILE = os.environ.get("FOODCAM_CA", "")
APK = os.path.join(ROOT, "app", "build", "outputs", "apk", "debug", "app-debug.apk")
ASSET_NAME = "app-debug.apk"


def ssl_context():
    if CA_FILE and os.path.isfile(CA_FILE):
        return ssl.create_default_context(cafile=CA_FILE)
    return ssl.create_default_context()


def main():
    if not os.path.isfile(APK):
        print("先打包：%s 不存在" % APK)
        return 1

    token = open(TOKEN_FILE).read().strip()
    ctx = ssl_context()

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

    def next_tag():
        """沿着已有的 v0.1.N 往上加。"""
        releases = call("https://api.github.com/repos/%s/releases?per_page=100" % REPO)
        best = -1
        for r in releases:
            m = re.match(r"^v0\.1\.(\d+)$", r["tag_name"])
            if m:
                best = max(best, int(m.group(1)))
        return "v0.1.%d" % (best + 1)

    tag = sys.argv[1] if len(sys.argv) > 1 else next_tag()

    # 说明里带上时间和那次提交的标题，看一眼就知道这版是什么
    stamp = time.strftime("%Y-%m-%d %H:%M")
    head = subject = ""
    try:
        head = subprocess.check_output(
            ["git", "-C", ROOT, "rev-parse", "--short", "HEAD"],
            stderr=subprocess.DEVNULL,
        ).decode().strip()
        subject = subprocess.check_output(
            ["git", "-C", ROOT, "log", "-1", "--format=%s"],
            stderr=subprocess.DEVNULL,
        ).decode().strip()
    except Exception:
        pass

    lines = ["**%s 构建**" % stamp]
    if head:
        lines.append("提交 `%s`" % head)
    if subject:
        lines += ["", "> " + subject]
    lines += [
        "",
        "debug 包，装的时候系统会拦一下，选「仍要安装」。",
        "",
        "固定下载地址（永远指向最新一版）：",
        "`https://github.com/%s/releases/latest/download/%s`" % (REPO, ASSET_NAME),
    ]

    rel = call(
        "https://api.github.com/repos/%s/releases" % REPO,
        method="POST",
        data=json.dumps({
            "tag_name": tag,
            "name": "食光 " + tag,
            "body": "\n".join(lines),
            "draft": False,
            "prerelease": False,
        }).encode(),
        ctype="application/json",
    )
    print("新建 release %s" % rel["tag_name"])

    payload = open(APK, "rb").read()
    info = call(
        "https://uploads.github.com/repos/%s/releases/%d/assets?name=%s"
        % (REPO, rel["id"], ASSET_NAME),
        method="POST",
        data=payload,
        ctype="application/vnd.android.package-archive",
        timeout=600,
    )
    print("已上传 %s  %.1f MB" % (info["name"], info["size"] / 1024 / 1024))
    print("固定链接 https://github.com/%s/releases/latest/download/%s" % (REPO, ASSET_NAME))
    print(info["browser_download_url"])
    return 0


if __name__ == "__main__":
    sys.exit(main())
