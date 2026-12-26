#!/usr/bin/env bash
# Makes the parts of the Android SDK that a build needs available on a GitHub runner, and platform-tools (adb) on the PATH.
#
#   .github/ci/android-sdk.sh
#
# The runner image brings the SDK with these parts, so there is normally nothing to download. Once the image drops one of them,
# sdkmanager installs it here, which takes about 10 s more per job.
set -euo pipefail

: "${ANDROID_HOME:?}" "${GITHUB_PATH:?}" "${GITHUB_ENV:?}"
parts=('platform-tools' 'platforms;android-37.1' 'build-tools;36.0.0')

missing=()
for part in "${parts[@]}"; do
  [ -e "$ANDROID_HOME/${part//;//}/source.properties" ] || missing+=("$part")
done
if [ "${#missing[@]}" -gt 0 ]; then
  echo "installing ${missing[*]}"
  for attempt in 1 2 3; do
    # "yes" ends with SIGPIPE once sdkmanager has read its answers.
    if (set +o pipefail; yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install "${missing[@]}" > /dev/null); then break; fi
    [ "$attempt" -lt 3 ] || { echo "::error::sdkmanager could not install ${missing[*]}"; exit 1; }
    sleep $((attempt * 10))
  done
fi
echo "$ANDROID_HOME/platform-tools" >> "$GITHUB_PATH"
# The image sets it for the shell only; this makes it readable in the workflow's expressions, too.
echo "ANDROID_HOME=$ANDROID_HOME" >> "$GITHUB_ENV"
