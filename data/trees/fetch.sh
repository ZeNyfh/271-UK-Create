#!/bin/bash
cd "$(dirname "$0")"
curl -sSL --retry 5 -C - -o united-kingdom-latest.osm.pbf https://download.geofabrik.de/europe/united-kingdom-latest.osm.pbf && echo "uk osm done $(date +%T)" &
curl -sSL --retry 5 -C - -o ireland-and-northern-ireland-latest.osm.pbf https://download.geofabrik.de/europe/ireland-and-northern-ireland-latest.osm.pbf && echo "ie osm done $(date +%T)" &
curl -sSL --retry 5 -o nfi_gb_2024_shp.zip "https://hub.arcgis.com/api/v3/datasets/5a3efa283e81431b911b5c9872527ca5_0/downloads/data?format=shp&spatialRefId=27700&where=1%3D1" && echo "nfi done $(date +%T)" &
wait; echo "all done $(date +%T)"
