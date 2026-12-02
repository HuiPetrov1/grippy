#!/usr/bin/env bash
# Gets a fresh Ubuntu machine ready to build the Android app: the Android SDK pieces CI
# installs (platform 37, build-tools 36) plus platform-tools. Made for Claude Code cloud
# sessions, which ship OpenJDK 21 and Gradle but no Android SDK.
#
# Two ways it runs, both safe to repeat (it does nothing once the SDK is there):
#   1. Pasted as the cloud environment's Setup script at claude.ai/code. That run is
#      snapshotted, so later sessions start with the SDK already installed.
#   2. From .claude/hooks/cloud-session-start.sh at the start of every cloud session,
#      as a fallback for an environment that has no setup script yet.
#
# Needs dl.google.com in the environment's Allowed domains (Limited network access);
# the Maven and Gradle hosts are on the default package-manager allowlist.
set -euo pipefail

CMDLINE_TOOLS_ZIP="commandlinetools-linux-16111833_latest.zip"
CMDLINE_TOOLS_SHA1="e025545c62a8e64c7559119566a569fb1dec5f60"
SDK_PACKAGES=("platforms;android-37.0" "build-tools;36.0.0" "platform-tools")

if [[ -n "${ANDROID_HOME:-}" ]]; then
  SDK="$ANDROID_HOME"
elif [[ -w /opt || "$(id -u)" == 0 ]]; then
  SDK=/opt/android-sdk
else
  SDK="$HOME/android-sdk"
fi

# Java does not read http(s)_proxy from the environment, so hand an environment proxy to
# sdkmanager as flags and to Gradle (wrapper included) as system properties.
proxy="${https_proxy:-${HTTPS_PROXY:-${http_proxy:-${HTTP_PROXY:-}}}}"
sdk_proxy_args=()
if [[ -n "$proxy" ]]; then
  hostport="${proxy#*://}"; hostport="${hostport%%/*}"
  creds=""
  if [[ "$hostport" == *@* ]]; then creds="${hostport%@*}"; hostport="${hostport##*@}"; fi
  proxy_host="${hostport%:*}"
  proxy_port="${hostport##*:}"
  [[ "$hostport" == *:* ]] || proxy_port=80
  sdk_proxy_args=(--proxy=http "--proxy_host=$proxy_host" "--proxy_port=$proxy_port")

  gradle_props="${GRADLE_USER_HOME:-$HOME/.gradle}/gradle.properties"
  mkdir -p "$(dirname "$gradle_props")"
  touch "$gradle_props"
  sed -i '/^# >>> cloud-setup proxy/,/^# <<< cloud-setup proxy/d' "$gradle_props"
  {
    echo "# >>> cloud-setup proxy (written by scripts/cloud-setup.sh)"
    for scheme in http https; do
      echo "systemProp.$scheme.proxyHost=$proxy_host"
      echo "systemProp.$scheme.proxyPort=$proxy_port"
      if [[ -n "$creds" ]]; then
        echo "systemProp.$scheme.proxyUser=${creds%%:*}"
        echo "systemProp.$scheme.proxyPassword=${creds#*:}"
      fi
      no_proxy_list="${no_proxy:-${NO_PROXY:-}}"
      [[ -z "$no_proxy_list" ]] || echo "systemProp.$scheme.nonProxyHosts=${no_proxy_list//,/|}"
    done
    [[ -z "$creds" ]] || echo "systemProp.jdk.http.auth.tunneling.disabledSchemes="
    echo "# <<< cloud-setup proxy"
  } >> "$gradle_props"
fi

sdkmanager="$SDK/cmdline-tools/latest/bin/sdkmanager"
if [[ ! -x "$sdkmanager" ]]; then
  echo "cloud-setup: installing Android command-line tools into $SDK"
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  curl -fsSL --retry 3 -o "$tmp/tools.zip" "https://dl.google.com/android/repository/$CMDLINE_TOOLS_ZIP"
  echo "$CMDLINE_TOOLS_SHA1  $tmp/tools.zip" | sha1sum -c --quiet -
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mkdir -p "$SDK/cmdline-tools"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
fi

missing=()
for pkg in "${SDK_PACKAGES[@]}"; do
  [[ -f "$SDK/${pkg//;//}/package.xml" ]] || missing+=("$pkg")
done
if (( ${#missing[@]} )); then
  echo "cloud-setup: installing ${missing[*]}"
  { yes || true; } | "$sdkmanager" "${sdk_proxy_args[@]}" --sdk_root="$SDK" --licenses >/dev/null
  "$sdkmanager" "${sdk_proxy_args[@]}" --sdk_root="$SDK" "${missing[@]}" >/dev/null
fi

echo "cloud-setup: Android SDK ready at $SDK"
