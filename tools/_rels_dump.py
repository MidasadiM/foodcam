import json, os, ssl, urllib.request
ROOT = os.getcwd()
token = open(os.path.join(ROOT, ".git", "token")).read().strip()
req = urllib.request.Request("https://api.github.com/repos/MidasadiM/foodcam/releases?per_page=100",
    headers={"Authorization": "Bearer " + token, "Accept": "application/vnd.github+json", "User-Agent": "x"})
rels = json.loads(urllib.request.urlopen(req, context=ssl.create_default_context(), timeout=60).read())
out = []
for r in rels:
    out.append("===== %s | %s | %d chars" % (r["tag_name"], r["created_at"], len(r.get("body") or "")))
    out.append(r.get("body") or "")
open("tools/_rels.txt", "w", encoding="utf-8").write("\n".join(out))
print(len(rels), "releases")
