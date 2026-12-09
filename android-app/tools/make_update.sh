#!/usr/bin/env bash
# Build the signed release and prepare the self-update files for the server.
#
#   tools/make_update.sh "What changed in this version" [--mandatory]
#
# Output in build/update/:  nasiye-<version>.apk  +  latest.json
# Put the APK in license-server/public/updates/, and latest.json in license-server/resources/updates/
# AND as license-server/resources/updates/releases/<versionCode>.json (so phones not offered the new
# release still get the previous one). A new release starts "test clients only" — Portal → App updates.
# Upload the APK first, so phones never see a manifest pointing to an APK that isn't there yet.
# Remember: raise versionCode in app/build.gradle.kts before every release.
set -euo pipefail
cd "$(dirname "$0")/.."

NOTES="${1:-}"
MANDATORY=false
[[ "${2:-}" == "--mandatory" ]] && MANDATORY=true

./gradlew -q :app:assembleRelease

APK=app/build/outputs/apk/release/app-release.apk
META=app/build/outputs/apk/release/output-metadata.json
VCODE=$(python3 -c "import json;print(json.load(open('$META'))['elements'][0]['versionCode'])")
VNAME=$(python3 -c "import json;print(json.load(open('$META'))['elements'][0]['versionName'])")

OUT=build/update
rm -rf "$OUT" && mkdir -p "$OUT"
NAME="nasiye-$VNAME.apk"
cp "$APK" "$OUT/$NAME"
SHA=$(shasum -a 256 "$OUT/$NAME" | cut -d' ' -f1)

python3 - "$OUT/latest.json" "$VCODE" "$VNAME" "$NAME" "$SHA" "$NOTES" "$MANDATORY" <<'EOF'
import json, sys
path, code, name, apk, sha, notes, mandatory = sys.argv[1:]
json.dump({"versionCode": int(code), "versionName": name, "url": apk, "sha256": sha,
           "notes": notes, "mandatory": mandatory == "true"},
          open(path, "w"), indent=2, ensure_ascii=False)
EOF

echo "Ready: $OUT/$NAME and $OUT/latest.json (versionCode $VCODE)"
cat "$OUT/latest.json"
