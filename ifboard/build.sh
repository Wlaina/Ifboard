#!/bin/bash
# Build the single Ifboard APK (arm64). Signing config comes from SIGN_ENV or SIGN_KEY_* env vars.
set -e
cd "$(dirname "$0")/.."
if [ -n "${SIGN_ENV:-}" ] && [ -f "$SIGN_ENV" ]; then
  set -a; . "$SIGN_ENV"; set +a
fi
: "${SIGN_KEY_FILE:?Please set SIGN_KEY_FILE (or pass SIGN_ENV=/path/to/sign.env)}"
: "${SIGN_KEY_ALIAS:?Please set SIGN_KEY_ALIAS}"
: "${SIGN_KEY_PWD:?Please set SIGN_KEY_PWD}"
export BUILD_ABI="${BUILD_ABI:-arm64-v8a}"
if [ -n "${ANDROID_HOME:-}" ]; then
  export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
fi
unset _JAVA_OPTIONS JAVA_TOOL_OPTIONS
export BUILD_VERSION_NAME="${IFB_VERSION:-1.6.0}"
bash ifboard/fetch-sherpa-onnx.sh
bash ifboard/offline-translate/build.sh
./gradlew --no-daemon --console=plain :plugin:rime:assembleRelease :plugin:anthy:assembleRelease
bash ifboard/stage-data.sh
./gradlew --no-daemon --console=plain :app:assembleRelease "$@"
ls -la app/build/outputs/apk/release/*.apk
