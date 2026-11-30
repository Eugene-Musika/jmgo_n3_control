#!/usr/bin/env bash
# Builds a signed APK and publishes it as a GitHub release tagged v<versionName>.
# Usage: ./publish.sh [--draft] [--prerelease] [--notes-file FILE] [other `gh release create` flags]
set -euo pipefail

DIR="$(cd -- "$(dirname -- "$0")" && pwd)"
cd "$DIR"

die() { echo "Error: $*" >&2; exit 1; }

command -v gh >/dev/null || die "gh CLI is not installed."
GH_USER="${GH_USER:-Eugene-Musika}"
GH_TOKEN="$(gh auth token --hostname github.com --user "$GH_USER" 2>/dev/null)" \
  || die "No gh token for $GH_USER (run: gh auth login --hostname github.com)."
export GH_TOKEN

VERSION_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n1)"
VERSION_CODE="$(sed -n 's/.*android:versionCode="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n1)"
[ -n "$VERSION_NAME" ] && [ -n "$VERSION_CODE" ] || die "Cannot read versionName/versionCode from AndroidManifest.xml."
TAG="v$VERSION_NAME"

# A missing keystore would make build.sh generate a new key, breaking `adb install -r` upgrades.
[ -f release.jks ] || die "release.jks not found; refusing to publish an APK signed with a new key."

[ -z "$(git status --porcelain)" ] || die "Working tree is not clean; commit or stash changes first."

git fetch --tags --quiet origin
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  die "Tag $TAG already exists. Bump versionName/versionCode in AndroidManifest.xml."
fi
if gh release view "$TAG" >/dev/null 2>&1; then
  die "GitHub release $TAG already exists."
fi

echo "Publishing $TAG (versionCode $VERSION_CODE) from $(git rev-parse --short HEAD)..."

./build.sh

APK="build/JMGO-N3-Control.apk"
RELEASE_APK="build/JMGO-N3-Control-$TAG.apk"
cp "$APK" "$RELEASE_APK"

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
APKSIGNER="$SDK/build-tools/36.0.0/apksigner"
"$APKSIGNER" verify "$RELEASE_APK" || die "APK signature verification failed."

git push origin HEAD
git tag -a "$TAG" -m "Release $TAG"
git push origin "$TAG"

NOTES_ARGS=(--generate-notes)
for arg in "$@"; do
  case "$arg" in --notes|--notes-file|-n|-F) NOTES_ARGS=() ;; esac
done

gh release create "$TAG" "$RELEASE_APK" \
  --title "JMGO N3 Control $TAG" \
  --verify-tag \
  ${NOTES_ARGS[@]+"${NOTES_ARGS[@]}"} \
  "$@"

echo "Release $TAG published."
