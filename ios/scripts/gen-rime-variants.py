#!/usr/bin/env python3
"""生成模糊音 / 双拼 / 九键等预编译变体，并写好 default.yaml 的方案列表。prepare-rime.sh 调用。"""
import os
import re
import sys

staging = sys.argv[1]

DOUBLE_PINYIN_BASES = [
    "double_pinyin_flypy",
    "double_pinyin",
    "double_pinyin_mspy",
    "double_pinyin_sogou",
    "double_pinyin_abc",
    "double_pinyin_ziguang",
    "double_pinyin_jiajia",
]

def read_text(name):
    with open(os.path.join(staging, name), "r", encoding="utf-8") as f:
        return f.read().replace("\r\n", "\n")

def write_text(name, content):
    with open(os.path.join(staging, name), "w", encoding="utf-8", newline="\n") as f:
        f.write(content)

def fuzzy_rules(zh, en, inn):
    rules = []
    if zh:
        rules.append("    - derive/^([zcs])h/$1/")
        rules.append("    - derive/^([zcs])([^h])/$1h$2/")
    if en:
        rules.append("    - derive/eng$/en/")
        rules.append("    - derive/en$/eng/")
    if inn:
        rules.append("    - derive/ing$/in/")
        rules.append("    - derive/in$/ing/")
    return rules

def replace_double_pinyin_preedit_to_raw(text, base_id):
    pattern = re.compile(
        r"(  preedit_format:[^\n]*\n)(?:    - [^\n]*\n)+",
        re.MULTILINE,
    )
    replacement = (
        "  preedit_format:\n"
        "    - xform/(?<=[A-Z])\\s(?=[A-Z])//\n"
    )
    new_text, count = pattern.subn(lambda _: replacement, text, count=1)
    if count != 1:
        raise RuntimeError(f"Expected 1 preedit_format block in {base_id}, matched {count}")
    return new_text

def patch_rime_ice(base_text, schema_id, rules):
    target_id = "  schema_id: rime_ice\n"
    if target_id not in base_text:
        raise RuntimeError("Missing 'schema_id: rime_ice' in rime_ice.schema.yaml")
    text = base_text.replace(target_id, f"  schema_id: {schema_id}\n", 1)
    # Explicitly set prism so each fuzzy variant compiles its own tiny .prism.bin
    # while still sharing rime_ice.table.bin and rime_ice.userdb.
    marker = "  dictionary: rime_ice"
    idx = text.find(marker)
    if idx < 0:
        raise RuntimeError("Missing 'dictionary: rime_ice' in rime_ice.schema.yaml")
    line_end = text.find("\n", idx)
    text = text[:line_end + 1] + f"  prism: {schema_id}\n" + text[line_end + 1:]
    if rules:
        if not text.endswith("\n"):
            text += "\n"
        text += "    # Generated fuzzy pinyin rules\n" + "\n".join(rules) + "\n"
    return text

def patch_double_pinyin(base_text, base_id, schema_id, prism_name, raw_preedit, rules):
    target_id = f"  schema_id: {base_id}\n"
    if target_id not in base_text:
        raise RuntimeError(f"Missing 'schema_id: {base_id}' in {base_id}.schema.yaml")
    text = base_text.replace(target_id, f"  schema_id: {schema_id}\n", 1)
    text, prism_cnt = re.subn(
        rf"^  prism:\s*{re.escape(base_id)}(?=\s|$).*$",
        f"  prism: {prism_name}",
        text,
        count=1,
        flags=re.MULTILINE,
    )
    if prism_cnt != 1:
        raise RuntimeError(f"Expected 1 prism line for {base_id}, matched {prism_cnt}")
    if raw_preedit:
        text = replace_double_pinyin_preedit_to_raw(text, base_id)
    if rules:
        anchor = "    - erase/^xx$/\n"
        if anchor not in text:
            raise RuntimeError(f"Missing '- erase/^xx$/' in {base_id}.schema.yaml")
        text = text.replace(anchor, anchor + "\n".join(rules) + "\n", 1)
    return text

# 万象语法模型的参数，和安卓 stage-data.sh 一致。没下载模型时引擎会跳过打分，照常能打字
GRAMMAR = """grammar:
  language: wanxiang-lts-zh-hans
  collocation_max_length: 6
  collocation_min_length: 3
  collocation_penalty: -14
  non_collocation_penalty: -6
  weak_collocation_penalty: -100
  rear_penalty: -20

"""

def with_grammar(text, sid):
    text, n = re.subn(r"^translator:\n(?:  .*\n)*?  dictionary: rime_ice\b.*\n",
                      lambda m: GRAMMAR + m[0] + "  max_homophones: 8\n", text, count=1, flags=re.MULTILINE)
    if n != 1:
        raise RuntimeError(f"Failed to add grammar to {sid}")
    return text

rime_ice_base = with_grammar(read_text("rime_ice.schema.yaml"), "rime_ice")
write_text("rime_ice.schema.yaml", rime_ice_base)
default_yaml = read_text("default.yaml")

combos = [
    (0, 0, 0),
    (0, 0, 1),
    (0, 1, 0),
    (0, 1, 1),
    (1, 0, 0),
    (1, 0, 1),
    (1, 1, 0),
    (1, 1, 1),
]

all_schema_ids = []

# 1. rime_ice variants (8 total)
for zh, en, inn in combos:
    suffix = "" if (zh, en, inn) == (0, 0, 0) else f"_f{zh}{en}{inn}"
    sid = f"rime_ice{suffix}"
    all_schema_ids.append(sid)
    if suffix:
        write_text(f"{sid}.schema.yaml", patch_rime_ice(rime_ice_base, sid, fuzzy_rules(zh, en, inn)))

# 2. All double-pinyin schemas: each generates 8 raw preedit + 8 expanded preedit variants
#    (16 per schema, sharing 8 .prism.bin files and the single rime_ice.table.bin + rime_ice.userdb)
for base_id in DOUBLE_PINYIN_BASES:
    dp_base = with_grammar(read_text(f"{base_id}.schema.yaml"), base_id)
    # 2a. raw preedit variants (default base_id itself is patched to raw)
    for zh, en, inn in combos:
        suffix = "" if (zh, en, inn) == (0, 0, 0) else f"_f{zh}{en}{inn}"
        prism = f"{base_id}{suffix}"
        all_schema_ids.append(prism)
        write_text(
            f"{prism}.schema.yaml",
            patch_double_pinyin(dp_base, base_id, prism, prism, raw_preedit=True, rules=fuzzy_rules(zh, en, inn)),
        )
    # 2b. expanded full-pinyin preedit variants (share identical .prism.bin!)
    for zh, en, inn in combos:
        suffix = "" if (zh, en, inn) == (0, 0, 0) else f"_f{zh}{en}{inn}"
        prism = f"{base_id}{suffix}"
        sid = f"{base_id}_exp{suffix}"
        all_schema_ids.append(sid)
        write_text(
            f"{sid}.schema.yaml",
            patch_double_pinyin(dp_base, base_id, sid, prism, raw_preedit=False, rules=fuzzy_rules(zh, en, inn)),
        )

# 3. 九键与 14 / 18 键：几个字母合在一个键上，模糊音要赶在合键之前生效
for base_id in ["t9", "ifb_pinyin_14", "ifb_pinyin_18"]:
    base = re.sub(r"^  packs:.*\n", "", read_text(f"{base_id}.schema.yaml"), flags=re.MULTILINE)
    base = with_grammar(base, base_id)
    for zh, en, inn in combos:
        suffix = "" if (zh, en, inn) == (0, 0, 0) else f"_f{zh}{en}{inn}"
        sid = base_id + suffix
        text = base.replace(f"  schema_id: {base_id}\n", f"  schema_id: {sid}\n", 1)
        text = text.replace(f"  prism: {base_id}\n", f"  prism: {sid}\n", 1)
        rules = fuzzy_rules(zh, en, inn)
        if rules:
            text = text.replace("  algebra:\n", "  algebra:\n" + "\n".join(rules) + "\n", 1)
        if suffix and (f"schema_id: {sid}\n" not in text or f"prism: {sid}\n" not in text):
            raise RuntimeError(f"Failed to patch {sid}")
        all_schema_ids.append(sid)
        write_text(f"{sid}.schema.yaml", text)

# 4. 不按拼音字母打字的方案与繁体全拼
for sid in ["luna_pinyin", "stroke", "ifb_moqi_xh", "wubi86", "wubi_pinyin", "cangjie5", "quick5", "bopomofo", "jyut6ping3"]:
    if not os.path.exists(os.path.join(staging, f"{sid}.schema.yaml")):
        raise RuntimeError(f"Missing {sid}.schema.yaml")
    all_schema_ids.append(sid)

# 注音打简体时，官方方案会在每个词后面再写一遍繁体（「这个〔這個〕」），去掉
text = read_text("bopomofo.schema.yaml")
quiet = re.sub(r"(\nzh_hans:\n(?:  .*\n)*?  tips: )all\n", r"\1none\n", text)
if quiet == text and "\n  tips: all\n" in text:
    raise RuntimeError("Failed to quiet bopomofo tips")
write_text("bopomofo.schema.yaml", quiet)

# 五笔、笔画原本没有繁简转换：补上，「输出繁体字」对它们才有用
for sid in ["stroke", "wubi86", "wubi_pinyin"]:
    text = read_text(f"{sid}.schema.yaml")
    line = "    - simplifier@traditionalize\n"
    if line in text:
        continue
    if "  filters:\n" in text:
        text = text.replace("    - uniquifier\n", line + "    - uniquifier\n", 1)
    else:
        text = text.replace("\nspeller:\n", "  filters:\n" + line + "    - uniquifier\n\nspeller:\n", 1)
    if line not in text:
        raise RuntimeError(f"Failed to add traditionalize filter to {sid}")
    text += "\ntraditionalize:\n  option_name: traditionalization\n  opencc_config: s2t.json\n  tips: none\n"
    write_text(f"{sid}.schema.yaml", text)

# Put default cold-start variant (rime_ice_f011: en/eng + in/ing ON, zh/z OFF) first in schema_list
# so first-ever cold boot only loads 1 schema instead of loading rime_ice then switching.
ordered_ids = ["rime_ice_f011"] + [s for s in all_schema_ids if s != "rime_ice_f011"]
schema_list_block = "schema_list:\n" + "".join(f"  - schema: {s}\n" for s in ordered_ids)
new_default, cnt = re.subn(
    r"schema_list:\n(?:  (?:#[^\n]*|- schema:[^\n]*)\n)+",
    schema_list_block,
    default_yaml,
    count=1,
)
if cnt != 1:
    raise RuntimeError(f"Failed to update schema_list in default.yaml (matched {cnt})")
write_text("default.yaml", new_default)
print(f"Generated {len(ordered_ids)} schema entries in staging/default.yaml")
