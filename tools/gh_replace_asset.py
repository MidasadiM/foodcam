"""把已发布 Release 里的 app-debug.apk 换成当前构建（同一 tag，不新建 release）。

用法：python tools/gh_replace_asset.py v0.5.0
"""
import json
import os
import ssl
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = "MidasadiM/foodcam"
TOKEN_FILE = os.path.join(ROOT, ".git", "token")
CA_FILE = os.environ.get("FOODCAM_CA", "")
APK = os.path.join(ROOT, "app", "build", "outputs", "apk", "debug", "app-debug.apk")
ASSET_NAME = "app-debug.apk"
TAG = sys.argv[1] if len(sys.argv) > 1 else "v0.5.0"

ctx = ssl.create_default_context(cafile=CA_FILE) if CA_FILE and os.path.isfile(CA_FILE) else ssl.create_default_context()
token = open(TOKEN_FILE).read().strip()


def call(url, method="GET", data=None, ctype=None, timeout=600):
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


sys.stdout.reconfigure(encoding="utf-8")
rels = call("https://api.github.com/repos/%s/releases?per_page=100" % REPO)
hit = [r for r in rels if r["tag_name"] == TAG]
if not hit:
    print("未找到 release", TAG)
    sys.exit(1)
rel = hit[0]
for a in rel["assets"]:
    if a["name"] == ASSET_NAME:
        call("https://api.github.com/repos/%s/releases/assets/%d" % (REPO, a["id"]), method="DELETE")
        print("已删除旧资产", a["size"])

payload = open(APK, "rb").read()
info = call(
    "https://uploads.github.com/repos/%s/releases/%d/assets?name=%s" % (REPO, rel["id"], ASSET_NAME),
    method="POST",
    data=payload,
    ctype="application/vnd.android.package-archive",
)
print("已上传 %s  %d 字节  (本地 %d)" % (info["name"], info["size"], len(payload)))
print("sha256", info.get("digest"))