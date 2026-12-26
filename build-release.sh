#!/usr/bin/env bash
# Next 正式包构建脚本：读 signing 注入签名、release 构建、验签门禁、可选安装。
# 用法：./build-release.sh [--install] [--bump N]
set -euo pipefail

PROJ_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SIGN_DIR="$PROJ_DIR/signing"
ENV_FILE="$SIGN_DIR/Next.keystore.env"
EXPECTED_SHA_PREFIX="75f9aff1"

INSTALL=0
BUMP=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --install) INSTALL=1; shift ;;
    --bump) BUMP="$2"; shift 2 ;;
    *) echo "未知参数：$1" >&2; exit 2 ;;
  esac
done

[[ -f "$ENV_FILE" ]] || { echo "缺少 $ENV_FILE" >&2; exit 3; }
# shellcheck disable=SC1090
source "$ENV_FILE"
export ETA_RELEASE_STORE_FILE="$SIGN_DIR/Next.keystore"
export ETA_RELEASE_STORE_PASSWORD="$storepass"
export ETA_RELEASE_KEY_ALIAS="$alias"
export ETA_RELEASE_KEY_PASSWORD="$keypass"

if [[ -z "${JAVA_HOME:-}" ]]; then
  for candidate in /usr/lib/jvm/java-25-openjdk-arm64 "$HOME/.gradle/jdks/eclipse_adoptium-25-aarch64-linux.2"; do
    if [[ -x "$candidate/bin/java" ]]; then JAVA_HOME="$candidate"; break; fi
  done
fi
[[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/java" ]] || { echo "未找到 JDK 25" >&2; exit 4; }
export PATH="$JAVA_HOME/bin:$PATH"

SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/root/android/sdk}}"
[[ -d "$SDK_DIR/platforms" ]] || { echo "SDK 不可用：$SDK_DIR" >&2; exit 5; }
export ANDROID_HOME="$SDK_DIR"
export ANDROID_SDK_ROOT="$SDK_DIR"
printf 'sdk.dir=%s\n' "$SDK_DIR" > "$PROJ_DIR/local.properties"

BUILD_TOOLS="$(ls -d "$SDK_DIR"/build-tools/* 2>/dev/null | sort -V | tail -1)"
[[ -n "$BUILD_TOOLS" ]] || { echo "build-tools 缺失" >&2; exit 6; }
APKSIGNER="$BUILD_TOOLS/apksigner"
ZIPALIGN="$BUILD_TOOLS/zipalign"
AAPT2="${AAPT2_OVERRIDE:-$BUILD_TOOLS/aapt2}"

if [[ -n "$BUMP" ]]; then
  python3 - "$PROJ_DIR/app/build.gradle.kts" "$BUMP" <<'PY'
import re, sys
path, bump = sys.argv[1], int(sys.argv[2])
s = open(path).read()
m = re.search(r"versionCode = (\d+)", s)
if not m:
    sys.exit("未找到 versionCode")
value = int(m.group(1)) + bump
s = s[:m.start()] + f"versionCode = {value}" + s[m.end():]
open(path, "w").write(s)
print(f"versionCode -> {value}")
PY
fi

# 无执行权限的 fuse 缓存（/storage 为 noexec）会让 aapt2 守护进程启动失败；
# 设置 AAPT2_OVERRIDE=<可执行的 arm64 aapt2 路径> 即可覆盖，例如 /workspace/aapt2run/aapt2。
AAPT2_ARGS=()
if [[ -n "${AAPT2_OVERRIDE:-}" && -x "$AAPT2_OVERRIDE" ]]; then
  AAPT2_ARGS+=("-Pandroid.aapt2FromMavenOverride=$AAPT2_OVERRIDE")
fi

cd "$PROJ_DIR"
sh ./gradlew :app:assembleRelease --offline --no-configuration-cache "${AAPT2_ARGS[@]}"

APK="$(ls -t app/build/outputs/apk/release/*.apk | head -1)"
[[ -f "$APK" ]] || { echo "未产出 APK" >&2; exit 7; }
echo "APK: $APK"

CERT_SHA="$("$APKSIGNER" verify --print-certs "$APK" 2>/dev/null | grep -i 'SHA-256 digest' | head -1 | tr -d ' ' | cut -d: -f2)"
[[ -n "$CERT_SHA" ]] || { echo "APK 未签名" >&2; exit 8; }
if [[ "$CERT_SHA" != "$EXPECTED_SHA_PREFIX"* ]]; then
  echo "证书指纹不符：$CERT_SHA" >&2; exit 9
fi
echo "证书 SHA-256: $CERT_SHA"

if "$ZIPALIGN" -c -v 4 "$APK" >/dev/null 2>&1; then
  echo "zipalign: OK"
else
  # 宿主 build-tools 的 zipalign 非本机架构时，用 Python 复核所有 STORED 条目 4 字节对齐。
  python3 - "$APK" <<'PYCHECK' || { echo "zipalign 校验失败" >&2; exit 10; }
import struct, sys, zipfile
apk = sys.argv[1]
with open(apk, 'rb') as f:
    data = f.read()
bad = []
with zipfile.ZipFile(apk) as z:
    for info in z.infolist():
        if info.compress_type != zipfile.ZIP_STORED:
            continue
        off = info.header_offset
        name_len, extra_len = struct.unpack_from('<HH', data, off + 26)
        data_off = off + 30 + name_len + extra_len
        if data_off % 4 != 0:
            bad.append((info.filename, data_off))
if bad:
    print('未对齐条目:', bad[:10])
    sys.exit(1)
print('zipalign: OK (python verify)')
PYCHECK
fi
"$AAPT2" dump badging "$APK" | sed -n '1p'
python3 - "$APK" <<'PYENTRIES' || { echo "APK 缺 Manifest 或 resources.arsc" >&2; exit 11; }
import sys, zipfile
names = set(zipfile.ZipFile(sys.argv[1]).namelist())
missing = [n for n in ('AndroidManifest.xml', 'resources.arsc') if n not in names]
if missing:
    print('缺少条目:', missing)
    sys.exit(1)
PYENTRIES
echo "包结构: OK"

if [[ $INSTALL -eq 1 ]]; then
  adb install -r "$APK" || echo "adb 不可用，请用 pm install -r 手动安装" >&2
fi

echo "完成：$(basename "$APK")"
