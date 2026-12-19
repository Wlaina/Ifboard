#!/usr/bin/env bash
# Prepare prebuilt librime XCFramework and precompiled rime-ice shared data for iOS.
# Runs on macOS CI before `xcodegen generate` and `xcodebuild`.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IOS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
CACHE_DIR="${RIME_CACHE_DIR:-$IOS_DIR/.rime-cache}"
VENDOR_DIR="$IOS_DIR/Vendor"
SHARED_DATA_OUT="$IOS_DIR/Keyboard/RimeSharedData"

XCFRAMEWORK_TAG="1.18.0-pack.0.0.0"
XCFRAMEWORK_ZIP="librime-static.xcframework.zip"
XCFRAMEWORK_SHA256="9abea526a506ca343bdd46faef76af7cd5281f545232057596b0b094e1486194"
XCFRAMEWORK_BASE_URL="https://github.com/ghostflyby/librime-xcframework/releases/download/${XCFRAMEWORK_TAG}"
XCFRAMEWORK_SRC_URL="https://github.com/ghostflyby/librime-xcframework/archive/refs/tags/${XCFRAMEWORK_TAG}.tar.gz"

LIBRIME_VERSION="1.18.0"
DEPLOYER_TAR="rime-${LIBRIME_VERSION}-macOS-universal.tar.bz2"
DEPLOYER_URL="https://github.com/rime/librime/releases/download/${LIBRIME_VERSION}/${DEPLOYER_TAR}"

mkdir -p "$CACHE_DIR" "$VENDOR_DIR"

download_if_missing() {
  local url="$1"
  local dest="$2"
  if [[ ! -f "$dest" ]]; then
    echo "Downloading $(basename "$dest") ..."
    curl -fsSL --retry 3 --retry-delay 2 -o "${dest}.tmp" "$url"
    mv "${dest}.tmp" "$dest"
  else
    echo "Using cached $(basename "$dest")"
  fi
}

echo "=== 1. Fetch librime-static.xcframework (${XCFRAMEWORK_TAG}) ==="
download_if_missing "${XCFRAMEWORK_BASE_URL}/${XCFRAMEWORK_ZIP}" "${CACHE_DIR}/${XCFRAMEWORK_ZIP}"
ACTUAL_SHA="$(shasum -a 256 "${CACHE_DIR}/${XCFRAMEWORK_ZIP}" | awk '{print $1}')"
if [[ "$ACTUAL_SHA" != "$XCFRAMEWORK_SHA256" ]]; then
  echo "SHA-256 mismatch for ${XCFRAMEWORK_ZIP}: expected ${XCFRAMEWORK_SHA256}, got ${ACTUAL_SHA}" >&2
  rm -f "${CACHE_DIR}/${XCFRAMEWORK_ZIP}"
  exit 1
fi

download_if_missing "${XCFRAMEWORK_BASE_URL}/LICENSE.txt" "${CACHE_DIR}/LIBRIME_LICENSE.txt"
download_if_missing "${XCFRAMEWORK_BASE_URL}/THIRD_PARTY_NOTICES.md" "${CACHE_DIR}/THIRD_PARTY_NOTICES.md"
download_if_missing "${XCFRAMEWORK_BASE_URL}/third-party-notices.zip" "${CACHE_DIR}/third-party-notices.zip"
download_if_missing "${XCFRAMEWORK_SRC_URL}" "${CACHE_DIR}/librime-xcframework-src-${XCFRAMEWORK_TAG}.tar.gz"

rm -rf "${VENDOR_DIR}/librime-static.xcframework"
unzip -q -o "${CACHE_DIR}/${XCFRAMEWORK_ZIP}" -d "${VENDOR_DIR}"
test -d "${VENDOR_DIR}/librime-static.xcframework"
echo "Unpacked XCFramework slices:"
ls -la "${VENDOR_DIR}/librime-static.xcframework"

echo "=== 2. Extract OpenCC data from librime-xcframework (${XCFRAMEWORK_TAG}) ==="
OPENCC_EXTRACT="${CACHE_DIR}/opencc-${XCFRAMEWORK_TAG}"
if [[ ! -d "$OPENCC_EXTRACT" ]]; then
  rm -rf "${OPENCC_EXTRACT}.tmp"
  mkdir -p "${OPENCC_EXTRACT}.tmp"
  tar -xzf "${CACHE_DIR}/librime-xcframework-src-${XCFRAMEWORK_TAG}.tar.gz" \
    -C "${OPENCC_EXTRACT}.tmp" --strip-components=1
  mkdir -p "$OPENCC_EXTRACT"
  cp -R "${OPENCC_EXTRACT}.tmp/Sources/RimeOpenCCData/opencc/." "$OPENCC_EXTRACT/"
  rm -rf "${OPENCC_EXTRACT}.tmp"
fi
echo "OpenCC files: $(ls -1 "$OPENCC_EXTRACT" | wc -l | tr -d ' ')"

echo "=== 3. Fetch macOS rime_deployer (${LIBRIME_VERSION}) ==="
download_if_missing "${DEPLOYER_URL}" "${CACHE_DIR}/${DEPLOYER_TAR}"
TOOLS_DIR="${CACHE_DIR}/rime-tools-${LIBRIME_VERSION}"
if [[ ! -d "$TOOLS_DIR" ]]; then
  rm -rf "${TOOLS_DIR}.tmp"
  mkdir -p "${TOOLS_DIR}.tmp"
  tar -xjf "${CACHE_DIR}/${DEPLOYER_TAR}" -C "${TOOLS_DIR}.tmp"
  mv "${TOOLS_DIR}.tmp" "$TOOLS_DIR"
fi

DEPLOYER_BIN="$(find "$TOOLS_DIR" -type f -name rime_deployer | head -n 1)"
if [[ -z "$DEPLOYER_BIN" ]]; then
  echo "rime_deployer not found in ${TOOLS_DIR}" >&2
  find "$TOOLS_DIR" -maxdepth 3
  exit 1
fi
DEPLOYER_LIB_DIR="$(cd "$(dirname "$DEPLOYER_BIN")/../lib" && pwd)"
echo "Using rime_deployer: ${DEPLOYER_BIN}"

echo "=== 4. Precompile rime-ice dictionaries ==="
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

STAGING_DIR="${WORK_DIR}/staging"
mkdir -p "$STAGING_DIR"
cp -R "${IOS_DIR}/RimeData/." "$STAGING_DIR/"

# Merge OpenCC traditionalization files (s2t.json, STCharacters.ocd2, STPhrases.ocd2, etc.)
# without overwriting rime-ice's emoji.json / emoji.txt.
mkdir -p "${STAGING_DIR}/opencc"
for f in "$OPENCC_EXTRACT"/*; do
  base="$(basename "$f")"
  if [[ ! -e "${STAGING_DIR}/opencc/${base}" ]]; then
    cp "$f" "${STAGING_DIR}/opencc/${base}"
  fi
done

# Ensure no .gram file ever enters staging
find "$STAGING_DIR" -name '*.gram' -delete

echo "=== 4a. Generate fuzzy-pinyin & raw/expanded double-pinyin schema variants ==="
python3 - "$STAGING_DIR" <<'PYEOF'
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

rime_ice_base = read_text("rime_ice.schema.yaml")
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
    dp_base = read_text(f"{base_id}.schema.yaml")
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
PYEOF

mkdir -p "${STAGING_DIR}/build"
DYLD_LIBRARY_PATH="${DEPLOYER_LIB_DIR}:${DYLD_LIBRARY_PATH:-}" \
  "$DEPLOYER_BIN" --build "$STAGING_DIR" "$STAGING_DIR" "${STAGING_DIR}/build"

echo "Compiled build/ artifacts:"
ls -lh "${STAGING_DIR}/build"
echo "Variant prism total size:"
du -ch "${STAGING_DIR}/build"/rime_ice*.prism.bin "${STAGING_DIR}/build"/double_pinyin*.prism.bin | tail -n 1
echo "Variant compiled schema total size:"
du -ch "${STAGING_DIR}/build"/rime_ice*.schema.yaml "${STAGING_DIR}/build"/double_pinyin*.schema.yaml | tail -n 1

DOUBLE_PINYIN_SCHEMAS=(
  double_pinyin_flypy
  double_pinyin
  double_pinyin_mspy
  double_pinyin_sogou
  double_pinyin_abc
  double_pinyin_ziguang
  double_pinyin_jiajia
)

for req in default.yaml rime_ice.schema.yaml rime_ice_f011.schema.yaml \
           rime_ice.table.bin rime_ice.prism.bin rime_ice_f011.prism.bin; do
  if [[ ! -f "${STAGING_DIR}/build/${req}" ]]; then
    echo "Missing expected prebuilt artifact: build/${req}" >&2
    exit 1
  fi
done

for dp in "${DOUBLE_PINYIN_SCHEMAS[@]}"; do
  for req in "${dp}.schema.yaml" "${dp}_f011.schema.yaml" \
             "${dp}_exp.schema.yaml" "${dp}_exp_f011.schema.yaml" \
             "${dp}.prism.bin" "${dp}_f011.prism.bin"; do
    if [[ ! -f "${STAGING_DIR}/build/${req}" ]]; then
      echo "Missing expected prebuilt double-pinyin artifact: build/${req}" >&2
      exit 1
    fi
  done
done

# Ensure expanded double-pinyin variants did NOT generate duplicate prism files
# (matches both double_pinyin_exp*.prism.bin and double_pinyin_<name>_exp*.prism.bin)
if find "${STAGING_DIR}/build" -name 'double_pinyin*_exp*.prism.bin' | grep -q .; then
  echo "Unexpected duplicate prism for expanded double_pinyin variant!" >&2
  find "${STAGING_DIR}/build" -name 'double_pinyin*_exp*.prism.bin' >&2
  exit 1
fi

echo "=== 5. Assemble appex RimeSharedData (without raw *.dict.yaml or *.gram) ==="
rm -rf "$SHARED_DATA_OUT"
mkdir -p "$SHARED_DATA_OUT/en_dicts"

cp -R "${STAGING_DIR}/build" "$SHARED_DATA_OUT/"
cp -R "${STAGING_DIR}/lua" "$SHARED_DATA_OUT/"
cp -R "${STAGING_DIR}/opencc" "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}"/en_dicts/cn_en*.txt "$SHARED_DATA_OUT/en_dicts/"
cp "${STAGING_DIR}/custom_phrase.txt" "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}/custom_phrase_double.txt" "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}/default.yaml" "$SHARED_DATA_OUT/"
for base_schema in rime_ice.schema.yaml melt_eng.schema.yaml radical_pinyin.schema.yaml; do
  cp "${STAGING_DIR}/${base_schema}" "$SHARED_DATA_OUT/"
done
for dp in "${DOUBLE_PINYIN_SCHEMAS[@]}"; do
  cp "${STAGING_DIR}/${dp}.schema.yaml" "$SHARED_DATA_OUT/"
done
cp "${STAGING_DIR}"/symbols_*.yaml "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}/LICENSE" "$SHARED_DATA_OUT/RIME_ICE_LICENSE"
cp "${CACHE_DIR}/LIBRIME_LICENSE.txt" "$SHARED_DATA_OUT/"
cp "${CACHE_DIR}/THIRD_PARTY_NOTICES.md" "$SHARED_DATA_OUT/"
cp "${CACHE_DIR}/third-party-notices.zip" "$SHARED_DATA_OUT/"

echo "=== 5b. Prebuild compact glide & typo dictionaries (glide/*.tsv) ==="
python3 "${SCRIPT_DIR}/build-glide-dicts.py" "${IOS_DIR}/RimeData" "${SHARED_DATA_OUT}/glide"
for req_g in glide_pinyin.tsv glide_flypy.tsv glide_en.tsv; do
  if [[ ! -s "${SHARED_DATA_OUT}/glide/${req_g}" ]]; then
    echo "Missing expected glide dictionary: glide/${req_g}" >&2
    exit 1
  fi
done

# Double-check no .gram or raw .dict.yaml leaked
if find "$SHARED_DATA_OUT" \( -name '*.gram' -o -name '*.dict.yaml' \) | grep -q .; then
  echo "Unexpected .gram or .dict.yaml found in RimeSharedData!" >&2
  exit 1
fi

echo "=== 6. Smoke-test prebuilt RimeSharedData with librime-static macOS slice ==="
MACOS_SLICE="$(find "${VENDOR_DIR}/librime-static.xcframework" -maxdepth 1 -type d -name 'macos*' | head -n 1)"
MACOS_LIB="$(find "$MACOS_SLICE" -type f -name 'librime.a' | head -n 1)"
MACOS_INC="${MACOS_SLICE}/Headers"
if [[ ! -d "$MACOS_INC" ]]; then
  MACOS_INC="$(find "$MACOS_SLICE" -type d -name 'include' | head -n 1)"
fi

if [[ -n "$MACOS_LIB" && -d "$MACOS_INC" ]]; then
  SMOKE_CPP="${WORK_DIR}/smoke.cpp"
  SMOKE_BIN="${WORK_DIR}/smoke_test"
  SMOKE_USER="${WORK_DIR}/user_data"
  mkdir -p "$SMOKE_USER"

  cat > "$SMOKE_CPP" <<'EOF'
#include <rime_api.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <mach/mach.h>
#include <sstream>
#include <string>
#include <sys/wait.h>
#include <unistd.h>
#include <vector>

namespace fs = std::filesystem;

void rime_declare_module_dependencies();

static double current_rss_mb() {
  mach_task_basic_info_data_t info;
  mach_msg_type_number_t count = MACH_TASK_BASIC_INFO_COUNT;
  if (task_info(mach_task_self(), MACH_TASK_BASIC_INFO, (task_info_t)&info, &count) == KERN_SUCCESS) {
    return (double)info.resident_size / (1024.0 * 1024.0);
  }
  return -1.0;
}

static std::string get_preedit(RimeApi* api, RimeSessionId sid) {
  RIME_STRUCT(RimeContext, ctx);
  std::string out;
  if (api->get_context(sid, &ctx)) {
    if (ctx.composition.length > 0 && ctx.composition.preedit != nullptr) {
      out = ctx.composition.preedit;
    }
    api->free_context(&ctx);
  }
  return out;
}

static std::vector<std::string> get_candidates(RimeApi* api, RimeSessionId sid, int limit) {
  std::vector<std::string> out;
  RimeCandidateListIterator iter = {0};
  if (api->candidate_list_from_index(sid, &iter, 0)) {
    while (api->candidate_list_next(&iter) && (int)out.size() < limit) {
      if (iter.candidate.text) out.emplace_back(iter.candidate.text);
    }
    api->candidate_list_end(&iter);
  }
  return out;
}

static bool contains(const std::vector<std::string>& v, const std::string& target) {
  for (const auto& s : v) {
    if (s == target) return true;
  }
  return false;
}

static int index_of(const std::vector<std::string>& v, const std::string& target) {
  for (size_t i = 0; i < v.size(); ++i) {
    if (v[i] == target) return (int)i;
  }
  return -1;
}

static std::string read_file_all(const fs::path& p) {
  std::ifstream ifs(p, std::ios::binary);
  std::ostringstream oss;
  oss << ifs.rdbuf();
  return oss.str();
}

static void init_traits(RimeTraits& traits, const std::string& shared_dir, const std::string& user_dir, const std::string& build_dir) {
  RIME_STRUCT_INIT(RimeTraits, traits);
  traits.shared_data_dir = shared_dir.c_str();
  traits.user_data_dir = user_dir.c_str();
  traits.prebuilt_data_dir = build_dir.c_str();
  traits.staging_dir = build_dir.c_str();
  traits.distribution_name = "Ifboard";
  traits.distribution_code_name = "Ifboard";
  traits.distribution_version = "0.7.0";
  traits.app_name = "rime.ifboard.smoke";
  traits.log_dir = "";
  traits.min_log_level = 2;
}

int main(int argc, char** argv) {
  if (argc < 3) return 2;
  std::string shared_dir = argv[1];
  std::string user_dir = argv[2];
  std::string build_dir = shared_dir + "/build";
  std::string sync_dir = user_dir + "/sync";
  fs::create_directories(sync_dir);

  // Write installation.yaml with unique iOS installation_id and sync_dir
  {
    std::ofstream inst(fs::path(user_dir) / "installation.yaml");
    inst << "distribution_code_name: Ifboard\n";
    inst << "distribution_name: Ifboard\n";
    inst << "distribution_version: \"0.7.0\"\n";
    inst << "installation_id: \"ifboard-ios-smoke01\"\n";
    inst << "sync_dir: \"" << sync_dir << "\"\n";
  }

  rime_declare_module_dependencies();
  RimeApi* api = rime_get_api();
  RIME_STRUCT(RimeTraits, traits);
  init_traits(traits, shared_dir, user_dir, build_dir);

  api->setup(&traits);
  api->initialize(&traits);
  api->deployer_initialize(&traits);

  bool has_lua = api->find_module("lua") != nullptr;
  bool has_octagram = api->find_module("octagram") != nullptr;
  bool has_levers = api->find_module("levers") != nullptr;
  printf("Modules: lua=%d octagram=%d levers=%d\n", has_lua ? 1 : 0, has_octagram ? 1 : 0, has_levers ? 1 : 0);
  if (!has_lua || !has_levers) {
    fprintf(stderr, "FAIL: required module missing (lua=%d levers=%d)!\n", has_lua ? 1 : 0, has_levers ? 1 : 0);
    return 1;
  }

  RimeSessionId sid = api->create_session();
  if (!sid) {
    fprintf(stderr, "FAIL: create_session returned 0\n");
    return 1;
  }

  char schema_id[128] = {0};
  api->get_current_schema(sid, schema_id, sizeof(schema_id));
  printf("Default schema: %s (RSS after cold init: %.2f MB)\n", schema_id, current_rss_mb());

  // Test 1: rime_ice full pinyin "nihao" -> "你好"
  api->select_schema(sid, "rime_ice");
  api->simulate_key_sequence(sid, "nihao");
  auto cands1 = get_candidates(api, sid, 8);
  printf("Full pinyin 'nihao' candidates:");
  for (const auto& c : cands1) printf(" [%s]", c.c_str());
  printf("\n");
  if (!contains(cands1, "你好")) {
    fprintf(stderr, "FAIL: expected '你好' for rime_ice 'nihao'\n");
    return 1;
  }
  api->clear_composition(sid);

  // Test 1b: Fuzzy pinyin on rime_ice_f011 (en=eng, in=ing ON; z=zh OFF)
  if (!api->select_schema(sid, "rime_ice_f011")) {
    fprintf(stderr, "FAIL: select_schema(rime_ice_f011) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "rengzheng");
  auto fuzzy_en = get_candidates(api, sid, 8);
  printf("Fuzzy rime_ice_f011 'rengzheng' candidates:");
  for (const auto& c : fuzzy_en) printf(" [%s]", c.c_str());
  printf("\n");
  if (!contains(fuzzy_en, "认真")) {
    fprintf(stderr, "FAIL: expected '认真' for rime_ice_f011 'rengzheng'\n");
    return 1;
  }
  api->clear_composition(sid);

  api->simulate_key_sequence(sid, "jinsheng");
  auto fuzzy_in = get_candidates(api, sid, 8);
  printf("Fuzzy rime_ice_f011 'jinsheng' candidates:");
  for (const auto& c : fuzzy_in) printf(" [%s]", c.c_str());
  printf("\n");
  if (!contains(fuzzy_in, "精神")) {
    fprintf(stderr, "FAIL: expected '精神' for rime_ice_f011 'jinsheng'\n");
    return 1;
  }
  api->clear_composition(sid);

  // Test 1c: Fuzzy z=zh on rime_ice_f100
  if (!api->select_schema(sid, "rime_ice_f100")) {
    fprintf(stderr, "FAIL: select_schema(rime_ice_f100) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "zongguo");
  auto fuzzy_zh = get_candidates(api, sid, 8);
  printf("Fuzzy rime_ice_f100 'zongguo' candidates:");
  for (const auto& c : fuzzy_zh) printf(" [%s]", c.c_str());
  printf("\n");
  if (!contains(fuzzy_zh, "中国")) {
    fprintf(stderr, "FAIL: expected '中国' for rime_ice_f100 'zongguo'\n");
    return 1;
  }
  api->clear_composition(sid);

  // Test 2: Lua date_translator "rq"
  api->select_schema(sid, "rime_ice");
  api->simulate_key_sequence(sid, "rq");
  auto cands_lua = get_candidates(api, sid, 8);
  printf("Lua 'rq' candidates:");
  bool has_date = false;
  for (const auto& c : cands_lua) {
    printf(" [%s]", c.c_str());
    if (c.find('-') != std::string::npos && c.size() >= 8) has_date = true;
  }
  printf("\n");
  if (!has_date) {
    fprintf(stderr, "FAIL: Lua date_translator did not produce a date for 'rq'\n");
    return 1;
  }
  api->clear_composition(sid);

  // Test 3: double_pinyin_flypy raw preedit ("ksjm" -> preedit "ks jm" & candidate "空间")
  if (!api->select_schema(sid, "double_pinyin_flypy")) {
    fprintf(stderr, "FAIL: select_schema(double_pinyin_flypy) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "ksjm");
  auto raw_preedit = get_preedit(api, sid);
  auto cands2 = get_candidates(api, sid, 8);
  printf("Flypy raw 'ksjm' preedit=[%s] candidates:", raw_preedit.c_str());
  for (const auto& c : cands2) printf(" [%s]", c.c_str());
  printf("\n");
  if (raw_preedit != "ks jm") {
    fprintf(stderr, "FAIL: expected raw preedit 'ks jm', got '%s'\n", raw_preedit.c_str());
    return 1;
  }
  if (!contains(cands2, "空间")) {
    fprintf(stderr, "FAIL: expected '空间' for double_pinyin_flypy 'ksjm'\n");
    return 1;
  }
  api->clear_composition(sid);

  // Test 3b: double_pinyin_flypy_exp expanded full-pinyin preedit ("ksjm" -> preedit "kong jian")
  if (!api->select_schema(sid, "double_pinyin_flypy_exp")) {
    fprintf(stderr, "FAIL: select_schema(double_pinyin_flypy_exp) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "ksjm");
  auto exp_preedit = get_preedit(api, sid);
  auto cands_exp = get_candidates(api, sid, 8);
  printf("Flypy exp 'ksjm' preedit=[%s] candidates:", exp_preedit.c_str());
  for (const auto& c : cands_exp) printf(" [%s]", c.c_str());
  printf("\n");
  if (exp_preedit != "kong jian") {
    fprintf(stderr, "FAIL: expected expanded preedit 'kong jian', got '%s'\n", exp_preedit.c_str());
    return 1;
  }
  if (!contains(cands_exp, "空间")) {
    fprintf(stderr, "FAIL: expected '空间' for double_pinyin_flypy_exp 'ksjm'\n");
    return 1;
  }
  api->clear_composition(sid);

  // Test 3c: Fuzzy double_pinyin_flypy_f011 ("rgvg" -> "认真", "jbug" -> "精神") & f100 ("zsgo" -> "中国")
  if (!api->select_schema(sid, "double_pinyin_flypy_f011")) {
    fprintf(stderr, "FAIL: select_schema(double_pinyin_flypy_f011) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "rgvg");
  auto flypy_fuzzy_en = get_candidates(api, sid, 8);
  printf("Flypy fuzzy f011 'rgvg' preedit=[%s] candidates:", get_preedit(api, sid).c_str());
  for (const auto& c : flypy_fuzzy_en) printf(" [%s]", c.c_str());
  printf("\n");
  if (!contains(flypy_fuzzy_en, "认真")) {
    fprintf(stderr, "FAIL: expected '认真' for double_pinyin_flypy_f011 'rgvg'\n");
    return 1;
  }
  api->clear_composition(sid);

  api->simulate_key_sequence(sid, "jbug");
  auto flypy_fuzzy_in = get_candidates(api, sid, 8);
  if (!contains(flypy_fuzzy_in, "精神")) {
    fprintf(stderr, "FAIL: expected '精神' for double_pinyin_flypy_f011 'jbug'\n");
    return 1;
  }
  api->clear_composition(sid);

  if (!api->select_schema(sid, "double_pinyin_flypy_f100")) {
    fprintf(stderr, "FAIL: select_schema(double_pinyin_flypy_f100) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "zsgo");
  auto flypy_fuzzy_zh = get_candidates(api, sid, 8);
  if (!contains(flypy_fuzzy_zh, "中国")) {
    fprintf(stderr, "FAIL: expected '中国' for double_pinyin_flypy_f100 'zsgo'\n");
    return 1;
  }
  api->clear_composition(sid);

  // Test 3d: Newly added double-pinyin schemas (natural, mspy with ';', sogou, abc, ziguang with ';', jiajia)
  if (!api->select_schema(sid, "double_pinyin")) {
    fprintf(stderr, "FAIL: select_schema(double_pinyin) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "nihk");
  auto nat_cands = get_candidates(api, sid, 8);
  if (!contains(nat_cands, "你好")) {
    fprintf(stderr, "FAIL: expected '你好' for double_pinyin 'nihk'\n");
    return 1;
  }
  api->clear_composition(sid);

  if (!api->select_schema(sid, "double_pinyin_mspy")) {
    fprintf(stderr, "FAIL: select_schema(double_pinyin_mspy) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "m;");
  auto mspy_cands = get_candidates(api, sid, 8);
  if (!contains(mspy_cands, "明")) {
    fprintf(stderr, "FAIL: expected '明' for double_pinyin_mspy 'm;'\n");
    return 1;
  }
  api->clear_composition(sid);

  if (!api->select_schema(sid, "double_pinyin_ziguang")) {
    fprintf(stderr, "FAIL: select_schema(double_pinyin_ziguang) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "m;");
  auto zg_cands = get_candidates(api, sid, 8);
  if (!contains(zg_cands, "明")) {
    fprintf(stderr, "FAIL: expected '明' for double_pinyin_ziguang 'm;'\n");
    return 1;
  }
  api->clear_composition(sid);
  printf("RSS after testing fuzzy & double-pinyin variants: %.2f MB\n", current_rss_mb());

  // Test 4: User frequency learning + restart persistence (without calling setup() twice)
  api->select_schema(sid, "rime_ice");
  api->simulate_key_sequence(sid, "ceshi");
  auto before_cands = get_candidates(api, sid, 8);
  if (before_cands.size() < 3) {
    fprintf(stderr, "FAIL: expected >= 3 candidates for 'ceshi'\n");
    return 1;
  }
  std::string learned_word = before_cands[2];
  printf("Learning non-top candidate for 'ceshi': [%s] (initial rank 2)\n", learned_word.c_str());
  api->clear_composition(sid);
  for (int rep = 0; rep < 3; ++rep) {
    api->simulate_key_sequence(sid, "ceshi");
    auto cur = get_candidates(api, sid, 8);
    int idx = index_of(cur, learned_word);
    if (idx < 0) {
      fprintf(stderr, "FAIL: learned_word disappeared at rep %d\n", rep);
      return 1;
    }
    api->select_candidate(sid, (size_t)idx);
    RIME_STRUCT(RimeCommit, commit);
    if (api->get_commit(sid, &commit)) {
      api->free_commit(&commit);
    }
  }

  // Test 5: sync_user_data exports sync/ifboard-ios-smoke01/rime_ice.userdb.txt
  if (!api->sync_user_data()) {
    fprintf(stderr, "FAIL: sync_user_data() returned false\n");
    return 1;
  }
  api->join_maintenance_thread();

  fs::path self_snapshot = fs::path(sync_dir) / "ifboard-ios-smoke01" / "rime_ice.userdb.txt";
  if (!fs::exists(self_snapshot) || fs::file_size(self_snapshot) == 0) {
    fprintf(stderr, "FAIL: expected non-empty snapshot at %s\n", self_snapshot.c_str());
    return 1;
  }
  std::string snap_text = read_file_all(self_snapshot);
  printf("Exported snapshot size: %zu bytes\n", snap_text.size());
  if (snap_text.find(learned_word) == std::string::npos) {
    fprintf(stderr, "FAIL: exported userdb.txt does not contain learned word [%s]\n", learned_word.c_str());
    return 1;
  }

  // Test 6: Merge another device's snapshot from sync/Android-mock/rime_ice.userdb.txt
  fs::path other_dir = fs::path(sync_dir) / "Android-mock";
  fs::create_directories(other_dir);
  {
    std::ofstream ofs(other_dir / "rime_ice.userdb.txt");
    ofs << "# Rime user dictionary\n";
    ofs << "#@/db_name\trime_ice\n";
    ofs << "#@/db_type\tuserdb\n";
    ofs << "#@/rime_version\t1.18.0\n";
    ofs << "#@/tick\t10\n";
    ofs << "#@/user_id\tAndroid-mock\n";
    ofs << "ce shi \t跨端同步词\tc=5 d=1 t=10\n";
  }
  if (!api->sync_user_data()) {
    fprintf(stderr, "FAIL: second sync_user_data() for merge returned false\n");
    return 1;
  }
  api->join_maintenance_thread();

  // Also test custom_phrase.txt placed in user_data_dir overrides/adds phrase after engine restart
  {
    std::ofstream cp(fs::path(user_dir) / "custom_phrase.txt");
    cp << "# Rime table\n";
    cp << "自定义短语验证\tzdyyz\t999\n";
  }

  // Restart engine (finalize + initialize WITHOUT calling setup again)
  api->destroy_session(sid);
  api->finalize();

  if (!fs::is_directory(fs::path(user_dir) / "rime_ice.userdb")) {
    fprintf(stderr, "FAIL: rime_ice.userdb directory missing in user_data_dir!\n");
    return 1;
  }

  init_traits(traits, shared_dir, user_dir, build_dir);
  api->initialize(&traits);
  api->deployer_initialize(&traits);
  sid = api->create_session();
  api->select_schema(sid, "rime_ice");

  api->simulate_key_sequence(sid, "ceshi");
  auto after_cands = get_candidates(api, sid, 8);
  printf("Post-restart & merge 'ceshi' candidates:");
  for (const auto& c : after_cands) printf(" [%s]", c.c_str());
  printf("\n");
  int learned_rank = index_of(after_cands, learned_word);
  int merged_rank = index_of(after_cands, "跨端同步词");
  if (learned_rank < 0 || learned_rank > 1) {
    fprintf(stderr, "FAIL: learned word [%s] did not persist near top (rank=%d)\n", learned_word.c_str(), learned_rank);
    return 1;
  }
  if (merged_rank < 0) {
    fprintf(stderr, "FAIL: merged cross-device word [跨端同步词] not found after sync!\n");
    return 1;
  }
  api->clear_composition(sid);

  api->simulate_key_sequence(sid, "zdyyz");
  auto cp_cands = get_candidates(api, sid, 5);
  printf("Custom phrase 'zdyyz' candidates:");
  for (const auto& c : cp_cands) printf(" [%s]", c.c_str());
  printf("\n");
  if (!contains(cp_cands, "自定义短语验证")) {
    fprintf(stderr, "FAIL: user_data_dir/custom_phrase.txt entry not loaded after restart!\n");
    return 1;
  }

  api->destroy_session(sid);
  api->finalize();

  // Test 7: Simulate Jetsam abrupt kill (_exit without finalize) after learning a new word
  std::string jetsam_dir = user_dir + "_jetsam";
  fs::create_directories(jetsam_dir);
  std::string jetsam_word;
  {
    pid_t pid = fork();
    if (pid == 0) {
      RIME_STRUCT(RimeTraits, jtraits);
      init_traits(jtraits, shared_dir, jetsam_dir, build_dir);
      api->initialize(&jtraits);
      api->deployer_initialize(&jtraits);
      RimeSessionId jsid = api->create_session();
      api->select_schema(jsid, "rime_ice");
      api->set_option(jsid, "emoji", False);
      api->simulate_key_sequence(jsid, "ceshi");
      auto jc = get_candidates(api, jsid, 6);
      if (jc.size() >= 3) {
        std::string target = jc[2];
        std::ofstream marker(fs::path(jetsam_dir) / "target_word.txt");
        marker << target;
        marker.flush();
        api->clear_composition(jsid);
        for (int r = 0; r < 3; ++r) {
          api->simulate_key_sequence(jsid, "ceshi");
          auto cur = get_candidates(api, jsid, 6);
          int idx = index_of(cur, target);
          if (idx >= 0) {
            api->select_candidate(jsid, (size_t)idx);
            RIME_STRUCT(RimeCommit, c);
            if (api->get_commit(jsid, &c)) api->free_commit(&c);
          }
        }
      }
      // Abrupt exit without destroy_session / finalize to mimic iOS Jetsam SIGKILL
      _exit(0);
    }
    int st = 0;
    waitpid(pid, &st, 0);
  }
  jetsam_word = read_file_all(fs::path(jetsam_dir) / "target_word.txt");
  if (!jetsam_word.empty()) {
    RIME_STRUCT(RimeTraits, jtraits);
    init_traits(jtraits, shared_dir, jetsam_dir, build_dir);
    api->initialize(&jtraits);
    api->deployer_initialize(&jtraits);
    RimeSessionId jsid = api->create_session();
    api->select_schema(jsid, "rime_ice");
    api->set_option(jsid, "emoji", False);
    api->simulate_key_sequence(jsid, "ceshi");
    auto after_jetsam = get_candidates(api, jsid, 6);
    int jrank = index_of(after_jetsam, jetsam_word);
    printf("Jetsam abrupt-kill test for 'ceshi' [%s]: post-restart rank=%d\n", jetsam_word.c_str(), jrank);
    if (jrank < 0 || jrank > 1) {
      fprintf(stderr, "FAIL: Jetsam abrupt-kill lost learned word [%s] (rank=%d)\n", jetsam_word.c_str(), jrank);
      return 1;
    }
    api->destroy_session(jsid);
    api->finalize();
  }

  printf("Smoke test (including userdb learning, Jetsam persistence, sync_user_data merge & custom_phrase) PASSED!\n");
  return 0;
}
EOF

  clang++ -std=c++17 -I"$MACOS_INC" "$SMOKE_CPP" "$MACOS_LIB" -o "$SMOKE_BIN"
  "$SMOKE_BIN" "$SHARED_DATA_OUT" "$SMOKE_USER"
else
  echo "Warning: macOS slice not found in XCFramework, skipping smoke test"
fi

echo "=== 7. RimeSharedData size summary ==="
du -sh "$SHARED_DATA_OUT"
du -sh "$SHARED_DATA_OUT"/*
