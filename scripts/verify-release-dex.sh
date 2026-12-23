#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

./gradlew :sample-android:assembleDebug :sample-android:assembleRelease

python3 - <<'PY'
import sys
import zipfile
from pathlib import Path

apks = {
    "debug": Path("sample-android/build/outputs/apk/debug/sample-android-debug.apk"),
    "release": Path("sample-android/build/outputs/apk/release/sample-android-release-unsigned.apk"),
}
needles = [
    b"LoopbackMcpHttpServer",
    b"DefaultInAppMcpServer",
    b"MiniJson",
    b"api_set_mock",
    b"mcp_get_server_info",
]

header = f"{'APK':<10} {'Size (MB)':>10} " + " ".join(f"{n.decode():>23}" for n in needles)
print(header)
print("-" * len(header))

release_leaks = 0
for label, apk_path in apks.items():
    if not apk_path.exists():
        print(f"Missing APK: {apk_path}", file=sys.stderr)
        sys.exit(1)
    counts = {n: 0 for n in needles}
    with zipfile.ZipFile(apk_path, "r") as zf:
        for name in zf.namelist():
            if name.startswith("classes") and name.endswith(".dex"):
                data = zf.read(name)
                for n in needles:
                    counts[n] += data.count(n)
    size_mb = apk_path.stat().st_size / (1024 * 1024)
    row = f"{label:<10} {size_mb:>10.2f} " + " ".join(f"{counts[n]:>23}" for n in needles)
    print(row)
    if label == "release":
        release_leaks = sum(counts.values())

print("\nCore JAR sizes:")
for jar in sorted(Path(".").glob("inapp-mcp-*/build/libs/inapp-mcp-*-0.1.0.jar")):
    print(f"  {jar.name:<38} {jar.stat().st_size / 1024:>7.1f} KB")

if release_leaks > 0:
    print(f"\nFAIL: Found {release_leaks} debug MCP runtime references in release DEX!", file=sys.stderr)
    sys.exit(1)

print("\nPASS: Release DEX contains 0 In-App MCP server/runtime references.")
PY
