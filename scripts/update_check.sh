#!/bin/bash
#
# End-to-end test of the Mac update check, with no release published.
#
# Builds three copies with build_app.sh: a signed 99.0.0 to offer, an ad-hoc
# signed 99.0.0 as an impostor, and the current version as the running app.
# Then runs the running app's `--update-selftest` against made-up feeds that
# offer each zip with its real SHA-256, and checks:
#
#   1. the signed 99.0.0 is downloaded, unzipped and accepted;
#   2. the same file with a wrong SHA-256 is refused and deleted;
#   3. the ad-hoc signed impostor is refused, though its checksum matches.
#
# With REAL_FEED=1 it also builds the running app as 1.0.0 and reads the real
# GitHub feed: the newest real release must download and pass the same checks.
# That needs the network and proves the release zip and the app carry the
# same team, which is what a real update depends on.
#
# Usage: SIGN_IDENTITY=<Developer ID Application hash> ./scripts/update_check.sh
#
set -euo pipefail
cd "$(dirname "$0")/.."

: "${SIGN_IDENTITY:?set SIGN_IDENTITY to a Developer ID Application identity (security find-identity -v -p codesigning)}"
work="$(mktemp -d -t pauselet-update-check)"
trap 'rm -rf "$work"' EXIT

build() { # <version> <identity> <zip-dir>
  echo "==> building $1 ($([ "$2" = "-" ] && echo ad-hoc || echo signed))"
  VERSION="$1" SIGN_IDENTITY="$2" ./scripts/build_app.sh > "$work/build.log" 2>&1 \
    || { cat "$work/build.log"; exit 1; }
  mkdir -p "$3"
  ditto -c -k --keepParent dist/Pauselet.app "$3/Pauselet-macOS.zip"
}

feed() { # <zip> <sha256> <feed-file>
  python3 - "$1" "$2" > "$3" <<'PY'
import json, os, sys
zip_path, sha = sys.argv[1], sys.argv[2]
print(json.dumps({
    "tag_name": "v99.0.0", "draft": False, "prerelease": False,
    "html_url": "https://github.com/Crypto69/pauselet/releases/tag/v99.0.0",
    "body": "## What's new in 99.0.0\n\nA **test** release.\n\n## Install\n\nUnzip it.",
    "assets": [{
        "name": "Pauselet-macOS.zip", "size": os.path.getsize(zip_path),
        "digest": "sha256:" + sha, "browser_download_url": "file://" + zip_path,
    }],
}))
PY
}

failures=0
expect() { # <label> <want-exit> [feed-file]
  local label="$1" want="$2" got
  echo "--- $label"
  set +e
  if [ -n "${3:-}" ]; then
    PAUSELET_UPDATE_FEED="$3" "$work/Running.app/Contents/MacOS/Pauselet" --update-selftest "$work/updates-$label"
  else
    env -u PAUSELET_UPDATE_FEED "$work/Running.app/Contents/MacOS/Pauselet" --update-selftest "$work/updates-$label"
  fi
  got=$?
  set -e
  if [ "$got" = "$want" ]; then
    echo "ok: exit $got"
  else
    echo "FAIL: exit $got, expected $want"
    failures=$((failures + 1))
  fi
}

build 99.0.0 "$SIGN_IDENTITY" "$work/signed"
build 99.0.0 - "$work/adhoc"
build "$(tr -d '[:space:]' < VERSION)" "$SIGN_IDENTITY" "$work/running"
rm -rf "$work/Running.app"
ditto dist/Pauselet.app "$work/Running.app"

signed_sha="$(shasum -a 256 "$work/signed/Pauselet-macOS.zip" | cut -d' ' -f1)"
adhoc_sha="$(shasum -a 256 "$work/adhoc/Pauselet-macOS.zip" | cut -d' ' -f1)"
feed "$work/signed/Pauselet-macOS.zip" "$signed_sha" "$work/good.json"
feed "$work/signed/Pauselet-macOS.zip" "$(printf '0%.0s' {1..64})" "$work/wrong-sha.json"
feed "$work/adhoc/Pauselet-macOS.zip" "$adhoc_sha" "$work/impostor.json"

expect accepted 0 "$work/good.json"
expect wrong-checksum 1 "$work/wrong-sha.json"
expect impostor 1 "$work/impostor.json"

if [ "${REAL_FEED:-0}" = "1" ]; then
  build 1.0.0 "$SIGN_IDENTITY" "$work/old"
  rm -rf "$work/Running.app"
  ditto dist/Pauselet.app "$work/Running.app"
  expect real-feed 0
fi

# Leave dist/ holding the current version, as a plain build would.
VERSION="$(tr -d '[:space:]' < VERSION)" SIGN_IDENTITY="$SIGN_IDENTITY" ./scripts/build_app.sh > /dev/null 2>&1

if [ "$failures" -gt 0 ]; then
  echo "update check: $failures case(s) failed"
  exit 1
fi
echo "update check: all cases passed"
