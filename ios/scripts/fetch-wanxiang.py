#!/usr/bin/env python3
"""下载固定版本的万象词库，去掉声调换成和雾凇一样的编码，生成指向它的 rime_ice.dict.yaml。
用法：fetch-wanxiang.py 缓存目录 目标目录（目标目录里要先有雾凇的 rime_ice.dict.yaml）

转换规则和安卓 WanxiangDict.kt 一致。换版本时改 VERSION、ZIP_SHA256 和 FILES。
万象词库 https://github.com/amzxyz/rime-wanxiang 由 amzxyz 以 CC BY 4.0 发布。
"""
import hashlib
import io
import os
import re
import sys
import urllib.request
import zipfile

VERSION = "18.4.1"
URLS = [
    f"https://github.com/amzxyz/rime-wanxiang/releases/download/v{VERSION}/rime-wanxiang-base.zip",
    f"https://cnb.cool/amzxyz/rime-wanxiang/-/releases/download/v{VERSION}/rime-wanxiang-base.zip",
]
FILES = {
    "zi": "72d19be950e11a71688b1991534f35ddc9a56fcbf6692baa7524cdf8be478777",
    "jichu": "66ea65073cc04f25b54d330d05e0272a971fe969592ded81e55ae27d02fb73cc",
    "cuoyin": "cdf3acd5626cf67a0fb255b1017a85064e0c395f08a778a76cc0b3087df7babb",
    "duoyin": "b1a4ecf0ce2d9cb047b186f5bc1c1c48e21cd22537d0104bc0a4390736331222",
    "diming": "86052a3f42cabd25b31ff1e114028f29e3867e93a58e1c8b0a96f7200c708f8f",
    "mingren": "57b18decd3247f487c1f4e5ca0b5c3ccee981c0f631b2efe512ddcc895e90880",
    "yiren": "188d718f5a8e0a0eda4002666ea4714489b051555b06ba2e5be7ff423ee2248b",
}
BIG = "jichu"  # 一百多万条，本来就没有重复，不去重
DIR = "wanxiang_dicts"
TONES = str.maketrans("āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüńňǹḿ", "aaaaeeeeiiiioooouuuuvvvvvnnnm", "\u0300\u0301\u0304\u030c")
# 「嗯」「哼」标了不带元音的读音，双拼打到第三键会被拆开，改成雾凇的写法
NO_VOWEL = {"n": "en", "ng": "en", "m": "mu", "hm": "heng", "hng": "heng"}


def verified(data):
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        out = {}
        for name, sha in FILES.items():
            raw = z.read(f"dicts/{name}.dict.yaml")
            if hashlib.sha256(raw).hexdigest() != sha:
                raise ValueError(f"{name}: sha256 mismatch")
            out[name] = raw.decode("utf-8")
        return out


def load(cache):
    path = os.path.join(cache, f"wanxiang-base-{VERSION}.zip")
    if os.path.exists(path):
        try:
            return verified(open(path, "rb").read())
        except (ValueError, KeyError, zipfile.BadZipFile):
            os.remove(path)
    error = None
    for url in URLS + URLS[:1]:
        try:
            data = urllib.request.urlopen(url, timeout=120).read()
            dicts = verified(data)
            os.makedirs(cache, exist_ok=True)
            with open(path + ".tmp", "wb") as f:
                f.write(data)
            os.replace(path + ".tmp", path)
            return dicts
        except (OSError, ValueError, KeyError, zipfile.BadZipFile) as e:
            error = e
    raise SystemExit(f"Cannot download wanxiang dictionary: {error}")


def plain(code):
    return " ".join(NO_VOWEL.get(s, s) for s in code.translate(TONES).split(" "))


def convert(name, text):
    rows, merged, body = [], {}, False
    for line in text.splitlines():
        if not body:
            body = line == "..."
            continue
        if not line or line[0] == "#":
            continue
        a = line.split("\t")
        if len(a) < 2:
            continue
        key = f"{a[0]}\t{plain(a[1])}"
        m = re.match(r"\d+", a[2]) if len(a) > 2 else None
        weight = int(m[0]) if m else 0
        if name == BIG:
            rows.append(f"{key}\t{weight}")
        elif weight > merged.get(key, -1):  # 去掉声调后几个读音会变成同一条，只留权重最大的
            merged[key] = weight
    rows += [f"{k}\t{w}" for k, w in merged.items()]
    return f"---\nname: {name}\nversion: \"{VERSION}\"\nsort: by_weight\n...\n" + "\n".join(rows) + "\n", len(rows)


def main(cache, out):
    main_dict = os.path.join(out, "rime_ice.dict.yaml")
    text = open(main_dict, encoding="utf-8").read().replace("\r\n", "\n")
    tables = "".join(f"  - {DIR}/{name}\n" for name in FILES)
    text, n = re.subn(r"\nimport_tables:.*?\n\.\.\.", lambda _: f"\nimport_tables:\n{tables}...", text, count=1, flags=re.S)
    if n != 1:
        raise SystemExit("rime_ice.dict.yaml: import_tables not found")
    os.makedirs(os.path.join(out, DIR), exist_ok=True)
    for name, raw in load(cache).items():
        body, count = convert(name, raw)
        with open(os.path.join(out, DIR, f"{name}.dict.yaml"), "w", encoding="utf-8", newline="\n") as f:
            f.write(body)
        print(f"wanxiang {name}: {count}")
    with open(main_dict, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


if __name__ == "__main__":
    main(*sys.argv[1:])
