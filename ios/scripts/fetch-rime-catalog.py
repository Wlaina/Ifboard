#!/usr/bin/env python3
"""把目录里的方案文件下载进缓存（校验 SHA-256），再放进编译目录。用法：catalog.json 缓存目录 目标目录"""
import hashlib
import json
import os
import shutil
import sys
import urllib.request

WANTED = ["wubi86", "wubi_pinyin", "cangjie5", "quick5", "bopomofo", "jyut6ping3"]


def main(catalog, cache, out):
    entries = {s["id"]: s for s in json.load(open(catalog, encoding="utf-8"))["schemas"]}
    for sid in WANTED:
        for f in entries[sid]["files"]:
            kept = os.path.join(cache, f["sha256"])
            if not os.path.exists(kept):
                os.makedirs(cache, exist_ok=True)
                kept_data = download(f)
                with open(kept + ".tmp", "wb") as fp:
                    fp.write(kept_data)
                os.replace(kept + ".tmp", kept)
            dest = os.path.join(out, f["path"])
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            shutil.copyfile(kept, dest)
        print("catalog schema ready:", sid)


def candidate_urls(f):
    urls = [f["url"]]
    mirror = f.get("mirror")
    if mirror:
        urls.append(mirror)
        if "://cdn.jsdelivr.net/" in mirror:
            urls.append(mirror.replace("://cdn.jsdelivr.net/", "://fastly.jsdelivr.net/", 1))
            urls.append(mirror.replace("://cdn.jsdelivr.net/", "://gcore.jsdelivr.net/", 1))
    urls.append(f["url"])
    return urls


def download(f):
    error = None
    for url in candidate_urls(f):
        if not url:
            continue
        try:
            data = urllib.request.urlopen(url, timeout=60).read()
            if hashlib.sha256(data).hexdigest() == f["sha256"]:
                return data
            error = "sha256 mismatch"
        except OSError as e:
            error = e
    raise SystemExit(f"Cannot download {f['path']}: {error}")


if __name__ == "__main__":
    main(*sys.argv[1:])
