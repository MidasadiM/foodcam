import json, ssl, urllib.request, os, sys

ROOT = r"D:\Users\zandw\foodcam"
TOKEN = open(os.path.join(ROOT, ".git", "token")).read().strip()
REPO = "MidasadiM/foodcam"
TAG = "v0.1.35"


def call(url, method):
    req = urllib.request.Request(url, method=method)
    req.add_header("Authorization", "Bearer " + TOKEN)
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("User-Agent", "foodcam-build")
    try:
        with urllib.request.urlopen(req, context=ssl.create_default_context(), timeout=60) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


status, body = call(f"https://api.github.com/repos/{REPO}/releases/tags/{TAG}", "GET")
if status == 200:
    rid = json.loads(body)["id"]
    s, _ = call(f"https://api.github.com/repos/{REPO}/releases/{rid}", "DELETE")
    print("release delete", rid, s)
else:
    print("release not found", status)

s, _ = call(f"https://api.github.com/repos/{REPO}/git/refs/tags/{TAG}", "DELETE")
print("tag delete", s)

s, body = call(f"https://api.github.com/repos/{REPO}/releases/latest", "GET")
if s == 200:
    d = json.loads(body)
    print("now latest:", d["tag_name"], d["id"])
else:
    print("latest query", s)