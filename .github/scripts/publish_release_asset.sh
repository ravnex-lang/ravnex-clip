#!/usr/bin/env bash
# Race-safe GitHub Release asset publisher for RAVNEX Clip CI.
# Used so V4.5 APK & E2E verification artifacts remain permanently downloadable
# without deleting any previous GitHub Actions artifacts (preserving V1-V4.2 evidence).
set -euo pipefail

if [ "$#" -lt 2 ]; then
  echo "Usage: $0 <release-tag> <file1> [file2 ...]" >&2
  exit 1
fi

TAG="$1"
shift
REPO="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY must be set}"
TARGET_SHA="${GITHUB_SHA:?GITHUB_SHA must be set}"
IS_FINAL="${IS_FINAL_RELEASE:-false}"

if [ "$IS_FINAL" = "true" ]; then
  PRERELEASE_FLAG=""
  TITLE="RAVNEX Clip V4.5.0 (Signed Release)"
  NOTES="Permanent keystore signed release build and full E2E verification evidence for RAVNEX Clip V4.5.0."
else
  PRERELEASE_FLAG="--prerelease"
  TITLE="RAVNEX Clip V4.5.0 (TEST BUILD — Ephemeral Signature Only)"
  NOTES="Automated CI build & E2E verification evidence for RAVNEX Clip V4.5.0 on branch \`feature/ravnex-clip-v4.5\`. Signed with ephemeral CI test key only (NOT final distribution release until \`RAVNEX_KEYSTORE_*\` secrets are configured)."
fi

# 1. Ensure release exists (race-safe across parallel matrix/workflow jobs)
release_ready=0
for attempt in 1 2 3 4 5 6; do
  if gh release view "$TAG" -R "$REPO" >/dev/null 2>&1; then
    release_ready=1
    break
  fi
  echo "[publish_release_asset] Attempt $attempt: creating release '$TAG' on $REPO @ $TARGET_SHA ..."
  # shellcheck disable=SC2086
  if gh release create "$TAG" -R "$REPO" \
    --target "$TARGET_SHA" \
    $PRERELEASE_FLAG \
    --title "$TITLE" \
    --notes "$NOTES" >/dev/null 2>&1; then
    release_ready=1
    break
  fi
  sleep $((attempt * 2))
done

if [ "$release_ready" -ne 1 ]; then
  if ! gh release view "$TAG" -R "$REPO" >/dev/null 2>&1; then
    echo "ERROR: Could not create or view GitHub release '$TAG'" >&2
    exit 1
  fi
fi

# 2. Upload each existing file with --clobber and retry backoff
for f in "$@"; do
  if [ ! -f "$f" ]; then
    echo "WARNING: Skipping missing file: $f" >&2
    continue
  fi
  fname="$(basename "$f")"
  fsize="$(stat -c%s "$f")"
  fsha="$(sha256sum "$f" | awk '{print $1}')"
  uploaded=0
  for attempt in 1 2 3 4 5; do
    echo "[publish_release_asset] Uploading '$fname' (${fsize} bytes, sha256=${fsha}) to '$TAG' (attempt $attempt)..."
    if gh release upload "$TAG" "$f" -R "$REPO" --clobber; then
      uploaded=1
      break
    fi
    sleep $((attempt * 4))
  done
  if [ "$uploaded" -ne 1 ]; then
    echo "ERROR: Failed to upload '$fname' to release '$TAG' after 5 attempts" >&2
    exit 1
  fi
  echo "PUBLISHED_RELEASE_ASSET: https://github.com/${REPO}/releases/download/${TAG}/${fname} (sha256=${fsha}, bytes=${fsize})"
done
