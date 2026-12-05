"""列出仓库的 Release 和资产，排查上传用。

用法：
    python tools/gh_release.py
"""

import json
import os
import ssl
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = "MidasadiM/foodcam"
TOKEN_FILE = os.path.join(ROOT, ".git", "token")
CA_FILE = os.environ.get("FOODCAM_CA", "")


def main():
    token = open(TOKEN_FILE).read().strip()
    ctx = (
        ssl.create_default_context(cafile=CA_FILE)
        if CA_FILE and os.path.isfile(CA_FILE)
        else ssl.create_default_context()
    )

    req = urllib.request.Request(
        "https://api.github.com/repos/%s/releases" % REPO,
        headers={
            "Authorization": "Bearer " + token,
            "Accept": "application/vnd.github+json",
            "User-Agent": "foodcam-build",
        },
    )
    with urllib.request.urlopen(req, context=ctx, timeout=60) as r:
        releases = json.load(r)

    for rel in releases:
        print("release", rel["tag_name"], rel["id"])
        for a in rel["assets"]:
            print("  asset", a["name"], a["id"], a["size"])


if __name__ == "__main__":
    main()
