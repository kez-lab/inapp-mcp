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
    b"inapp_discover",
    b"db_query",
    b"prefs_set",
    b"datastore_set",
    b"SnapshotCoordinator",
    b"state_snapshot",
    b"state_restore",
]

header = f"{'APK':<9} {'Size (MB)':>9} " + " ".join(f"{n.decode():>21}" for n in needles)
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
    row = f"{label:<9} {size_mb:>9.2f} " + " ".join(f"{counts[n]:>21}" for n in needles)
    print(row)
    if label == "release":
        release_leaks = sum(counts.values())

print("\nPublished artifact sizes:")
version_name = ""
for line in Path("gradle.properties").read_text(encoding="utf-8").splitlines():
    if line.startswith("VERSION_NAME="):
        version_name = line.split("=", 1)[1].strip()
        break
jar_glob = f"inapp-mcp-*/build/libs/inapp-mcp-*-{version_name}.jar" if version_name else "inapp-mcp-*/build/libs/inapp-mcp-*.jar"
artifacts = sorted(
    [p for p in Path(".").glob(jar_glob) if not p.name.endswith(("-sources.jar", "-javadoc.jar"))]
    + list(Path(".").glob("inapp-mcp-*/build/outputs/aar/inapp-mcp-*-release.aar"))
)
for art in artifacts:
    print(f"  {art.name:<44} {art.stat().st_size / 1024:>7.1f} KB")

if release_leaks > 0:
    print(f"\nFAIL: Found {release_leaks} debug MCP runtime references in release DEX!", file=sys.stderr)
    sys.exit(1)

print("\nPASS: Release DEX contains 0 In-App MCP server/runtime/room/prefs/datastore references.")
PY
