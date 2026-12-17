# -*- coding: utf-8 -*-
"""删除指定 tag 的 release 以及同名 tag 引用，便于用同一版本号重新发布。

用法：python tools/_scratch/drop_tag.py v0.2.4
"""
import json
import os
import ssl
import sys
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
REPO = "MidasadiM/foodcam"


def main():
    if len(sys.argv) < 2:
        print("缺 tag")
        return 1
    tag = sys.argv[1]
    token = open(os.path.join(ROOT, ".git", "token")).read().strip()
    ctx = ssl.create_default_context()
    sys.stdout.reconfigure(encoding="utf-8")

    def call(url, method="GET"):
        req = urllib.request.Request(url, method=method)
        req.add_header("Authorization", "Bearer " + token)
        req.add_header("Accept", "application/vnd.github+json")
        req.add_header("User-Agent", "foodcam-build")
        try:
            with urllib.request.urlopen(req, context=ctx, timeout=60) as r:
                return r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode()

    status, body = call("https://api.github.com/repos/%s/releases/tags/%s" % (REPO, tag))
    if status == 200:
        rid = json.loads(body)["id"]
        s, _ = call("https://api.github.com/repos/%s/releases/%d" % (REPO, rid), "DELETE")
        print("release delete", rid, s)
    else:
        print("release not found", status)

    s, _ = call("https://api.github.com/repos/%s/git/refs/tags/%s" % (REPO, tag), "DELETE")
    print("tag delete", s)
    return 0


if __name__ == "__main__":
    sys.exit(main())
