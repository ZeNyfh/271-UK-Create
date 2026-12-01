#!/usr/bin/env bash
# Upload large datasets to the rolling GitHub Release (replaces Git LFS for these files).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
# shellcheck source=data-assets.conf
source "$SCRIPT_DIR/data-assets.conf"

DATA_DIR="${DATA_DIR:-$REPO_ROOT/data}"
TRIGGER_PAGES="${TRIGGER_PAGES:-1}"

if ! command -v gh >/dev/null 2>&1; then
  echo "gh (GitHub CLI) is required to publish release assets." >&2
  exit 1
fi

usage() {
  cat <<USAGE
Usage: $(basename "$0") [all|hover|world|fme|PATH...]

Uploads files from ${DATA_DIR} (or explicit paths) to release ${DATA_ASSETS_TAG}
on ${DATA_ASSETS_REPO}, replacing same-named assets.

Environment:
  TRIGGER_PAGES=0   skip dispatching the Pages workflow after uploading hover zip
USAGE
}

ensure_release() {
  if gh release view "$DATA_ASSETS_TAG" --repo "$DATA_ASSETS_REPO" >/dev/null 2>&1; then
    return 0
  fi
  echo "Creating release ${DATA_ASSETS_TAG} on ${DATA_ASSETS_REPO}..."
  gh release create "$DATA_ASSETS_TAG" \
    --repo "$DATA_ASSETS_REPO" \
    --title "$DATA_ASSETS_TITLE" \
    --notes "$DATA_ASSETS_NOTES"
}

resolve_files=()
add_from_data() {
  local name="$1"
  local path="$DATA_DIR/$name"
  if [[ ! -f "$path" ]]; then
    echo "Missing file: $path" >&2
    exit 1
  fi
  local size
  size="$(wc -c <"$path" | tr -d ' ')"
  # Reject leftover Git LFS pointer files.
  if [[ "$size" -lt 500 ]] && grep -q 'git-lfs.github.com/spec/v1' "$path" 2>/dev/null; then
    echo "Refusing to upload LFS pointer (fetch real content first): $path" >&2
    exit 1
  fi
  resolve_files+=("$path")
}

if [[ $# -eq 0 ]]; then
  usage
  exit 1
fi

case "$1" in
  -h|--help)
    usage
    exit 0
    ;;
  all)
    add_from_data "$HOVERPREVIEWS_ASSET"
    for name in "${WORLD_PART_ASSETS[@]}" "${FME_PART_ASSETS[@]}"; do
      add_from_data "$name"
    done
    ;;
  hover|hoverpreviews)
    add_from_data "$HOVERPREVIEWS_ASSET"
    ;;
  world)
    for name in "${WORLD_PART_ASSETS[@]}"; do
      add_from_data "$name"
    done
    ;;
  fme|landcover)
    for name in "${FME_PART_ASSETS[@]}"; do
      add_from_data "$name"
    done
    ;;
  *)
    for path in "$@"; do
      if [[ ! -f "$path" ]]; then
        echo "Missing file: $path" >&2
        exit 1
      fi
      resolve_files+=("$path")
    done
    ;;
esac

ensure_release

uploaded_hover=0
for path in "${resolve_files[@]}"; do
  name="$(basename "$path")"
  echo "Uploading ${name} ($(du -h "$path" | awk '{print $1}'))..."
  gh release upload "$DATA_ASSETS_TAG" "$path" \
    --repo "$DATA_ASSETS_REPO" \
    --clobber
  if [[ "$name" == "$HOVERPREVIEWS_ASSET" ]]; then
    uploaded_hover=1
  fi
done

if [[ "$uploaded_hover" == "1" && "$TRIGGER_PAGES" == "1" ]]; then
  echo "Dispatching Pages workflow..."
  if gh workflow run pages.yml --repo "$DATA_ASSETS_REPO" >/dev/null 2>&1 \
    || gh workflow run "Deploy GitHub Pages site" --repo "$DATA_ASSETS_REPO" >/dev/null 2>&1; then
    echo "Pages workflow requested."
  else
    echo "Could not auto-dispatch Pages; run it manually from Actions if needed." >&2
  fi
fi

echo "Done. Assets are on https://github.com/${DATA_ASSETS_REPO}/releases/tag/${DATA_ASSETS_TAG}"
