# -*- coding: utf-8 -*-
import json, os, ssl, urllib.request, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = "MidasadiM/foodcam"
token = open(os.path.join(ROOT, ".git", "token")).read().strip()
ctx = ssl.create_default_context()

def call(url, method="GET", data=None, ctype=None):
    h = {"Authorization": "Bearer " + token, "Accept": "application/vnd.github+json", "User-Agent": "foodcam-build"}
    if ctype: h["Content-Type"] = ctype
    req = urllib.request.Request(url, data=data, headers=h, method=method)
    with urllib.request.urlopen(req, context=ctx, timeout=60) as r:
        b = r.read()
        return json.loads(b) if b else None

rel = call("https://api.github.com/repos/%s/releases?per_page=100" % REPO)
sys.stdout.reconfigure(encoding="utf-8")
for r in rel:
    print("=====", r["tag_name"], r["id"], r.get("author", {}).get("login"), r["published_at"])
    print(r.get("body") or "")