#!/bin/sh
# Apple Silicon macOS packaging. NEVER RUN ON A MAC YET (check F1/R1 pending): treat as unverified.
# Test build (ad-hoc signed, not distributable):  sh scripts/package-macos.sh
# Release build (Developer ID + notarized):        sh scripts/package-macos.sh --release
# Signing material comes from the build machine's environment/keychain, never from this repository:
#   KEYRING_MAC_SIGN_IDENTITY   e.g. "Developer ID Application: <team>"
#   KEYRING_NOTARY_PROFILE      a notarytool keychain profile created once with `xcrun notarytool store-credentials`
# Output: dist/keyring-agent-<version>-macos-aarch64/ (app image) and dist/KeyRing-<version>.dmg
set -eu
[ "$(uname -s)" = "Darwin" ] && [ "$(uname -m)" = "arm64" ] || { echo "Apple Silicon macOS is the only declared target" >&2; exit 2; }
cd "$(dirname "$0")/.."
RELEASE=0; [ "${1:-}" = "--release" ] && RELEASE=1
if [ $RELEASE = 1 ]; then
  : "${KEYRING_MAC_SIGN_IDENTITY:?release build needs KEYRING_MAC_SIGN_IDENTITY}"
  : "${KEYRING_NOTARY_PROFILE:?release build needs KEYRING_NOTARY_PROFILE}"
fi
java scripts/Package.java
IMAGE=$(ls -dt dist/keyring-agent-*-macos-aarch64 | head -1)
APP="$IMAGE/keyring.app"
VERSION=$(basename "$IMAGE" | sed -e 's/^keyring-agent-//' -e 's/-macos-.*$//' -e 's/-.*$//' -e 's/^0\./1./')
if [ $RELEASE = 1 ]; then
  codesign --force --deep --options runtime --timestamp --sign "$KEYRING_MAC_SIGN_IDENTITY" "$APP"
else
  codesign --force --deep --sign - "$APP"   # ad-hoc: lets the app run locally; TCC grants will not persist across rebuilds
fi
codesign --verify --deep --strict --verbose=2 "$APP"
jpackage --type dmg --app-image "$APP" --name KeyRing --app-version "$VERSION" --dest dist
DMG=$(ls -t dist/KeyRing-*.dmg | head -1)
if [ $RELEASE = 1 ]; then
  codesign --force --timestamp --sign "$KEYRING_MAC_SIGN_IDENTITY" "$DMG"
  xcrun notarytool submit "$DMG" --keychain-profile "$KEYRING_NOTARY_PROFILE" --wait
  xcrun stapler staple "$DMG"
  spctl --assess --type open --context context:primary-signature -vv "$DMG"
else
  echo "AD-HOC TEST BUILD: not signed with Developer ID, not notarized, Gatekeeper will block a downloaded copy."
fi
shasum -a 256 "$DMG"
