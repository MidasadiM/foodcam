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
import xml.etree.ElementTree as ET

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
        """按三段式 SemVer 取已有 release 与本地 versionName 的最大值，最后一位 +1。"""
        releases = call("https://api.github.com/repos/%s/releases?per_page=100" % REPO)
        versions = []
        for r in releases:
            m = re.match(r"^v(\d+)\.(\d+)\.(\d+)$", r["tag_name"])
            if m:
                versions.append(tuple(int(x) for x in m.groups()))
        try:
            gradle = open(os.path.join(ROOT, "app", "build.gradle.kts"), encoding="utf-8").read()
            m = re.search(r'versionName\s*=\s*"(\d+)\.(\d+)\.(\d+)"', gradle)
            if m:
                versions.append(tuple(int(x) for x in m.groups()))
        except Exception:
            pass
        if not versions:
            return "v0.1.0"
        major, minor, patch = max(versions)
        return "v%d.%d.%d" % (major, minor, patch + 1)

    tag = sys.argv[1] if len(sys.argv) > 1 else next_tag()

    # 说明直接取 App 里同一份更新日志（strings.xml: changelog_<版本>），
    # 不再拿 git commit 标题凑数——提交标题是给开发看的，不是给用户看的。
    stamp = time.strftime("%Y-%m-%d %H:%M")
    head = ""
    try:
        head = subprocess.check_output(
            ["git", "-C", ROOT, "rev-parse", "--short", "HEAD"],
            stderr=subprocess.DEVNULL,
        ).decode().strip()
    except Exception:
        pass

    version = tag[1:] if tag.startswith("v") else tag
    key = "changelog_" + re.sub(r"[^0-9A-Za-z]", "_", version)
    note = ""
    try:
        tree = ET.parse(os.path.join(ROOT, "app", "src", "main", "res", "values", "strings.xml"))
        for el in tree.getroot().findall("string"):
            if el.attrib.get("name") == key and el.text:
                note = el.text.strip()
                break
    except Exception:
        pass
    if not note:
        note = "本版更新内容见仓库 docs 与关于页更新日志。"

    lines = ["## 更新内容", "", note, "", "---", ""]
    if head:
        lines.append("构建提交 `%s` · %s" % (head, stamp))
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
