"""把当前 debug APK 传到 GitHub Release，替换同名资产。

用法：
    python tools/gh_upload_apk.py [tag]

不指定 tag 就用 v0.1.0。走 urllib + 显式 CA 路径，
因为这台机器上 git/curl 的 schannel 读不到证书存储。
"""

import json
import os
import ssl
import sys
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
    tag = sys.argv[1] if len(sys.argv) > 1 else "v0.1.0"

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

    if not os.path.isfile(APK):
        print("先打包：%s 不存在" % APK)
        return 1

    rel = call("https://api.github.com/repos/%s/releases/tags/%s" % (REPO, tag))
    rel_id = rel["id"]

    for asset in rel.get("assets", []):
        if asset["name"] == ASSET_NAME:
            call(
                "https://api.github.com/repos/%s/releases/assets/%d" % (REPO, asset["id"]),
                method="DELETE",
            )
            print("删掉旧资产 %d" % asset["id"])

    payload = open(APK, "rb").read()
    info = call(
        "https://uploads.github.com/repos/%s/releases/%d/assets?name=%s"
        % (REPO, rel_id, ASSET_NAME),
        method="POST",
        data=payload,
        ctype="application/vnd.android.package-archive",
        timeout=600,
    )
    print("已上传 %s  %.1f MB" % (info["name"], info["size"] / 1024 / 1024))
    print(info["browser_download_url"])
    return 0


if __name__ == "__main__":
    sys.exit(main())
