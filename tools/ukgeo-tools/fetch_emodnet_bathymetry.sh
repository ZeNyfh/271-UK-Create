#!/usr/bin/env bash
# Download EMODnet bathymetry inputs for `ukgeo make-bathymetry-tiles` (WG4).
#   - DTM 2024 NetCDF tiles covering the UKGeo BNG extent (lon -13.6..3.2, lat 49.5..61.6)
#   - EMODnet high-resolution DTMs whose footprint intersects that extent
# Usage: fetch_emodnet_bathymetry.sh [DATA_ROOT]   (default: <repo>/data)
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DATA_ROOT="${1:-$ROOT/data}"
DTM_DIR="$DATA_ROOT/emodnet_dtm_2024"
HR_DIR="$DATA_ROOT/emodnet_hr_dtm"
DTM_TILES="${DTM_TILES:-D3 D4 E3 E4}"
mkdir -p "$DTM_DIR" "$HR_DIR"

for tile in $DTM_TILES; do
  nc="$DTM_DIR/${tile}_2024.nc"
  [[ -s "$nc" ]] && continue
  curl -fL --retry 3 -o "$nc.zip" "https://downloads.emodnet-bathymetry.eu/v12/${tile}_2024.nc.zip"
  unzip -o -j "$nc.zip" "*.nc" -d "$DTM_DIR"
done

if [[ "${SKIP_HR:-0}" != "1" ]]; then
  curl -fsSL -o "$HR_DIR/footprints_uk_extent.geojson" \
    "https://ows.emodnet-bathymetry.eu/wfs?service=WFS&version=2.0.0&request=GetFeature&typeNames=emodnet:hr_bathymetry_area&outputFormat=application/json&srsName=EPSG:4326&bbox=49.4,-13.7,61.7,3.3,urn:ogc:def:crs:EPSG::4326"
  python3 - "$HR_DIR/footprints_uk_extent.geojson" <<'PY' | sort -u | while read -r url; do
import json, sys
for f in json.load(open(sys.argv[1]))["features"]:
    url = f["properties"].get("download_url")
    if url:
        print(url)
PY
    out="$HR_DIR/$(basename "$url")"
    [[ -s "$out" ]] && continue
    curl -fL --retry 3 -o "$out" "$url" || echo "warning: failed $url" >&2
  done
fi
echo "EMODnet inputs in $DTM_DIR and $HR_DIR"
