#!/usr/bin/env bash
# ==============================================================================
# RAVNEX Clip — Permanent Release Keystore & GitHub Secrets Setup Helper (V4.5)
# ==============================================================================
# Run this script LOCALLY on your own trusted computer (NEVER commit the
# generated keystore or password files into Git!).
#
# What it does:
#   1. Generates a permanent 4096-bit RSA PKCS12 Android signing keystore
#      with 25-year validity (9125 days) under $HOME/.ravnex-signing/.
#   2. Prints its SHA-256 certificate fingerprint so you can archive it.
#   3. Prints the exact `gh secret set` commands (or pushes them if --apply
#      is passed) to configure:
#        - RAVNEX_KEYSTORE_BASE64
#        - RAVNEX_KEYSTORE_PASSWORD
#        - RAVNEX_KEY_ALIAS
#        - RAVNEX_KEY_PASSWORD
#      on GitHub Actions so every future build produces a permanent
#      RAVNEX-Clip-V4.5-RELEASE-FINAL-APK supporting zero-data-loss in-place
#      upgrades on POCO X8 Pro / Android 16!
# ==============================================================================
set -euo pipefail

REPO="${RAVNEX_REPO:-ravnex-lang/ravnex-clip}"
OUT_DIR="${RAVNEX_KEYSTORE_DIR:-$HOME/.ravnex-signing}"
KEYSTORE_PATH="$OUT_DIR/ravnex-clip-release.p12"
KEY_ALIAS="${RAVNEX_KEY_ALIAS:-ravnex_release}"
APPLY_GH=false

for arg in "$@"; do
  case "$arg" in
    --apply) APPLY_GH=true ;;
    -h|--help)
      sed -n '2,25p' "$0"
      exit 0
      ;;
  esac
done

command -v keytool >/dev/null 2>&1 || { echo "ERROR: keytool (JDK 17+) not found in PATH."; exit 1; }
command -v base64 >/dev/null 2>&1 || { echo "ERROR: base64 not found in PATH."; exit 1; }

umask 077
mkdir -p "$OUT_DIR"
chmod 700 "$OUT_DIR"

if [ -f "$KEYSTORE_PATH" ]; then
  echo "Existing keystore found at: $KEYSTORE_PATH"
  echo "Reusing existing keystore (refusing to overwrite to protect upgrade compatibility)."
  read -r -s -p "Enter existing keystore password: " KS_PASS
  echo ""
else
  echo "Creating permanent RAVNEX Clip release keystore at: $KEYSTORE_PATH"
  read -r -s -p "Choose a STRONG keystore password (min 14 chars): " KS_PASS
  echo ""
  read -r -s -p "Confirm keystore password: " KS_PASS_CONFIRM
  echo ""
  if [ "$KS_PASS" != "$KS_PASS_CONFIRM" ]; then
    echo "ERROR: Passwords do not match."
    exit 1
  fi
  if [ "${#KS_PASS}" -lt 14 ]; then
    echo "ERROR: Password must be at least 14 characters long."
    exit 1
  fi

  keytool -genkeypair -v \
    -keystore "$KEYSTORE_PATH" \
    -storetype PKCS12 \
    -alias "$KEY_ALIAS" \
    -keyalg RSA \
    -keysize 4096 \
    -validity 9125 \
    -storepass "$KS_PASS" \
    -keypass "$KS_PASS" \
    -dname "CN=RAVNEX Clip Release, OU=Mobile Studio, O=RAVNEX, C=TR"

  chmod 600 "$KEYSTORE_PATH"
fi

echo ""
echo "=== Permanent Signing Certificate Fingerprint (SAVE THIS SAFELY) ==="
keytool -list -v -keystore "$KEYSTORE_PATH" -alias "$KEY_ALIAS" -storepass "$KS_PASS" | grep -E "Alias name:|Valid from:|SHA256:" || true

B64_CONTENT="$(base64 -w 0 "$KEYSTORE_PATH" 2>/dev/null || base64 "$KEYSTORE_PATH" | tr -d '\n')"

if [ "$APPLY_GH" = true ]; then
  command -v gh >/dev/null 2>&1 || { echo "ERROR: gh CLI not found."; exit 1; }
  echo ""
  echo "Uploading 4 permanent signing secrets to GitHub repo: $REPO ..."
  printf '%s' "$B64_CONTENT" | gh secret set RAVNEX_KEYSTORE_BASE64 --repo "$REPO"
  printf '%s' "$KS_PASS"     | gh secret set RAVNEX_KEYSTORE_PASSWORD --repo "$REPO"
  printf '%s' "$KEY_ALIAS"   | gh secret set RAVNEX_KEY_ALIAS --repo "$REPO"
  printf '%s' "$KS_PASS"     | gh secret set RAVNEX_KEY_PASSWORD --repo "$REPO"
  echo "DONE! All 4 RAVNEX_KEYSTORE_* secrets configured on $REPO."
  echo "Next CI run on Build RAVNEX Clip APK will emit RAVNEX-Clip-V4.5-RELEASE-FINAL-APK."
else
  echo ""
  echo "=== Next Step: Configure GitHub Actions Secrets ==="
  echo "Run this script again with --apply, OR run:"
  echo "  base64 -w 0 \"$KEYSTORE_PATH\" | gh secret set RAVNEX_KEYSTORE_BASE64 --repo $REPO"
  echo "  gh secret set RAVNEX_KEYSTORE_PASSWORD --repo $REPO"
  echo "  gh secret set RAVNEX_KEY_ALIAS --repo $REPO --body \"$KEY_ALIAS\""
  echo "  gh secret set RAVNEX_KEY_PASSWORD --repo $REPO"
fi

echo ""
echo "IMPORTANT BACKUP REMINDER:"
echo "  1. Store an encrypted offline backup of $KEYSTORE_PATH AND its password in your password manager."
echo "  2. NEVER commit $KEYSTORE_PATH to git or upload it publicly."
echo "  3. Once installed on your POCO X8 Pro, all future signed releases upgrade in-place with ZERO data loss."
