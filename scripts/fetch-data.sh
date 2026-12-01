#!/usr/bin/env bash
# Download large datasets from the rolling GitHub Release into data/.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
# shellcheck source=data-assets.conf
source "$SCRIPT_DIR/data-assets.conf"

DATA_DIR="${DATA_DIR:-$REPO_ROOT/data}"
mkdir -p "$DATA_DIR"

if ! command -v gh >/dev/null 2>&1; then
  echo "gh (GitHub CLI) is required to download release assets." >&2
  exit 1
fi

usage() {
  cat <<USAGE
Usage: $(basename "$0") [all|hover|world|fme|ASSET...]

Downloads assets from release ${DATA_ASSETS_TAG} on ${DATA_ASSETS_REPO} into:
  ${DATA_DIR}

Examples:
  $(basename "$0") hover
  $(basename "$0") world
  $(basename "$0") all
  $(basename "$0") uk_world_data_gb_hoverpreviews.zip
USAGE
}

ensure_release() {
  if ! gh release view "$DATA_ASSETS_TAG" --repo "$DATA_ASSETS_REPO" >/dev/null 2>&1; then
    echo "Release '${DATA_ASSETS_TAG}' not found on ${DATA_ASSETS_REPO}." >&2
    echo "Publish assets first with scripts/publish-data-assets.sh" >&2
    exit 1
  fi
}

download_one() {
  local asset="$1"
  local dest="$DATA_DIR/$asset"
  echo "Fetching ${asset} -> ${dest}"
  gh release download "$DATA_ASSETS_TAG" \
    --repo "$DATA_ASSETS_REPO" \
    --pattern "$asset" \
    --dir "$DATA_DIR" \
    --clobber
}

join_parts_if_needed() {
  local out_name="$1"
  shift
  local parts=("$@")
  local part
  for part in "${parts[@]}"; do
    if [[ ! -f "$DATA_DIR/$part" ]]; then
      return 0
    fi
  done
  echo "Joining ${out_name} from parts..."
  local inputs=()
  for part in "${parts[@]}"; do
    inputs+=("$DATA_DIR/$part")
  done
  cat "${inputs[@]}" >"$DATA_DIR/$out_name"
}

select_assets=()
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
    select_assets=("$HOVERPREVIEWS_ASSET" "${WORLD_PART_ASSETS[@]}" "${FME_PART_ASSETS[@]}")
    ;;
  hover|hoverpreviews)
    select_assets=("$HOVERPREVIEWS_ASSET")
    ;;
  world)
    select_assets=("${WORLD_PART_ASSETS[@]}")
    ;;
  fme|landcover)
    select_assets=("${FME_PART_ASSETS[@]}")
    ;;
  *)
    select_assets=("$@")
    ;;
esac

ensure_release
for asset in "${select_assets[@]}"; do
  download_one "$asset"
done

if printf '%s\n' "${select_assets[@]}" | grep -qx 'uk_world_data_gb.zip.part000'; then
  join_parts_if_needed "uk_world_data_gb.zip" "${WORLD_PART_ASSETS[@]}"
fi
if printf '%s\n' "${select_assets[@]}" | grep -qx 'FME_3564346A_1778997494261_5633.zip.part000'; then
  join_parts_if_needed "FME_3564346A_1778997494261_5633.zip" "${FME_PART_ASSETS[@]}"
fi

echo "Done."
