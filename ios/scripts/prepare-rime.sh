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

mkdir -p "${STAGING_DIR}/build"
DYLD_LIBRARY_PATH="${DEPLOYER_LIB_DIR}:${DYLD_LIBRARY_PATH:-}" \
  "$DEPLOYER_BIN" --build "$STAGING_DIR" "$STAGING_DIR" "${STAGING_DIR}/build"

echo "Compiled build/ artifacts:"
ls -lh "${STAGING_DIR}/build"

for req in default.yaml rime_ice.schema.yaml double_pinyin_flypy.schema.yaml \
           rime_ice.table.bin rime_ice.prism.bin double_pinyin_flypy.prism.bin; do
  if [[ ! -f "${STAGING_DIR}/build/${req}" ]]; then
    echo "Missing expected prebuilt artifact: build/${req}" >&2
    exit 1
  fi
done

echo "=== 5. Assemble appex RimeSharedData (without raw *.dict.yaml or *.gram) ==="
rm -rf "$SHARED_DATA_OUT"
mkdir -p "$SHARED_DATA_OUT/en_dicts"

cp -R "${STAGING_DIR}/build" "$SHARED_DATA_OUT/"
cp -R "${STAGING_DIR}/lua" "$SHARED_DATA_OUT/"
cp -R "${STAGING_DIR}/opencc" "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}/en_dicts/cn_en.txt" "$SHARED_DATA_OUT/en_dicts/"
cp "${STAGING_DIR}/en_dicts/cn_en_flypy.txt" "$SHARED_DATA_OUT/en_dicts/"
cp "${STAGING_DIR}/custom_phrase.txt" "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}/custom_phrase_double.txt" "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}/default.yaml" "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}"/*.schema.yaml "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}"/symbols_*.yaml "$SHARED_DATA_OUT/"
cp "${STAGING_DIR}/LICENSE" "$SHARED_DATA_OUT/RIME_ICE_LICENSE"
cp "${CACHE_DIR}/LIBRIME_LICENSE.txt" "$SHARED_DATA_OUT/"
cp "${CACHE_DIR}/THIRD_PARTY_NOTICES.md" "$SHARED_DATA_OUT/"
cp "${CACHE_DIR}/third-party-notices.zip" "$SHARED_DATA_OUT/"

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
#include <string>
#include <vector>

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

int main(int argc, char** argv) {
  if (argc < 3) return 2;
  std::string shared_dir = argv[1];
  std::string user_dir = argv[2];
  std::string build_dir = shared_dir + "/build";

  RimeApi* api = rime_get_api();
  RIME_STRUCT(RimeTraits, traits);
  traits.shared_data_dir = shared_dir.c_str();
  traits.user_data_dir = user_dir.c_str();
  traits.prebuilt_data_dir = build_dir.c_str();
  traits.staging_dir = build_dir.c_str();
  traits.distribution_name = "Ifboard";
  traits.distribution_code_name = "Ifboard";
  traits.distribution_version = "0.1.0";
  traits.app_name = "rime.ifboard.smoke";
  traits.log_dir = "";
  traits.min_log_level = 2;

  api->setup(&traits);
  api->initialize(&traits);

  bool has_lua = api->find_module("lua") != nullptr;
  bool has_octagram = api->find_module("octagram") != nullptr;
  printf("Modules: lua=%d octagram=%d\n", has_lua ? 1 : 0, has_octagram ? 1 : 0);
  if (!has_lua) {
    fprintf(stderr, "FAIL: lua module not registered!\n");
    return 1;
  }

  RimeSessionId sid = api->create_session();
  if (!sid) {
    fprintf(stderr, "FAIL: create_session returned 0\n");
    return 1;
  }

  char schema_id[128] = {0};
  api->get_current_schema(sid, schema_id, sizeof(schema_id));
  printf("Default schema: %s\n", schema_id);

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

  // Test 2: Lua date_translator "rq"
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

  // Test 3: double_pinyin_flypy "nihc" -> "你好"
  if (!api->select_schema(sid, "double_pinyin_flypy")) {
    fprintf(stderr, "FAIL: select_schema(double_pinyin_flypy) failed\n");
    return 1;
  }
  api->simulate_key_sequence(sid, "nihc");
  auto cands2 = get_candidates(api, sid, 8);
  printf("Flypy 'nihc' candidates:");
  for (const auto& c : cands2) printf(" [%s]", c.c_str());
  printf("\n");
  if (!contains(cands2, "你好")) {
    fprintf(stderr, "FAIL: expected '你好' for double_pinyin_flypy 'nihc'\n");
    return 1;
  }

  api->destroy_session(sid);
  api->finalize();
  printf("Smoke test PASSED!\n");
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
