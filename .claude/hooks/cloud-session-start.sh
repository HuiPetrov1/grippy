#!/usr/bin/env bash
# SessionStart hook: only does anything in Claude Code cloud sessions. Makes sure the
# Android SDK is installed (scripts/cloud-setup.sh, a no-op when the environment's setup
# script already ran) and points Gradle and the shell at it.
set -euo pipefail
[[ "${CLAUDE_CODE_REMOTE:-}" == "true" ]] || exit 0

repo="${CLAUDE_PROJECT_DIR:-$(cd "$(dirname "$0")/../.." && pwd)}"
out="$(bash "$repo/scripts/cloud-setup.sh")"
echo "$out" >&2
sdk="$(sed -n 's/^cloud-setup: Android SDK ready at //p' <<<"$out")"

echo "sdk.dir=$sdk" > "$repo/android/local.properties"
if [[ -n "${CLAUDE_ENV_FILE:-}" ]]; then
  {
    echo "export ANDROID_HOME=$sdk"
    echo "export PATH=\"\$PATH:$sdk/platform-tools\""
  } >> "$CLAUDE_ENV_FILE"
fi
