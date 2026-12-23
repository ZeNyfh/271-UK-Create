# ukgeo-tools

Python 3.11+ preprocessing tools for 271 UK Create.

## Install

```bash
cd tools/ukgeo-tools
python3 -m venv .venv
.venv/bin/python -m pip install -e ".[test]"
.venv/bin/pytest
```

User-configurable rebuild and preview defaults now live in
[config.yml](/home/zenyfh/Documents/GitHub/mapcreator/tools/ukgeo-tools/config.yml).

## Inspect inputs

```bash
.venv/bin/ukgeo inspect-os ../../data/terr50_gagg_gb.zip
.venv/bin/ukgeo inspect-bgs ../../data/BGS_Geology_50k_GeoPackage_SAMPLE.zip
```


### Runtime tile compression

New datasets default to uncompressed runtime tiles: `height/*.r16` and `*.u8` layers. This uses more disk space than the old `*.r16.gz`/`*.u8.gz` files, but it avoids thousands of small gzip decompressions while Minecraft is generating chunks. The mod and tools remain backward-compatible with existing `.gz` datasets.

To force the legacy gzip output, set `runtime.UKGEO_TILE_COMPRESSION: gzip` in
`config.yml`.

For faster in-game generation, leave it at:

```bash
runtime:
  UKGEO_TILE_COMPRESSION: none
```

## Generate a small test area

Choose a British National Grid extent, then run with a smaller Minecraft grid:

```bash
.venv/bin/ukgeo make-height-tiles \
  --os-zip ../../data/terr50_gagg_gb.zip \
  --out ./uk_world_data \
  --bng-min-easting 430000 --bng-min-northing 110000 \
  --bng-max-easting 440000 --bng-max-northing 130000 \
  --world-width 1024 --world-depth 2048

.venv/bin/ukgeo make-ore-tiles \
  --bgs ../../data/BGS_Geology_50k_GeoPackage_SAMPLE.zip \
  --rules examples/ore_rules.yml \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data
```

The full GB rebuild script uses the repository defaults, where Minecraft `(0,0)` is aligned with the Nottingham area for the `0..650000` by `0..1300000` British National Grid extent.

For the national BGS 625k GeoPackage, use the 625k rules. These include the normal ore layers plus geology block layers such as granite, limestone, calcite, tuff, and optional Create stone types. For detailed whole-region ironstone belts, prefer the full BGS Geology 50k package with `examples/ore_rules.yml`: the 50k bedrock and linear layers contain named ironstone formations/members and iron-rich lithologies that the more general 625k overview may not retain.

The full GB rebuild also max-merges the checked-in `../../data/uk_iron_ore_reference_overlay.svg` red vector mask into the generated iron ore tiles. By default the overlay is registered from the SVG's blue UK outline to the generated dataset's valid land/height bounds. Clear `IRON_OVERLAY_IMAGE` in `config.yml` to disable that overlay.

```bash
.venv/bin/ukgeo make-ore-tiles \
  --bgs ../../data/BGS_Geology_50k_GeoPackage.zip \
  --rules examples/ore_rules.yml \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data \
  --jobs 4
```

For the 625k overview workflow:

```bash
.venv/bin/ukgeo make-ore-tiles \
  --bgs ../../data/BGS_Geology_625k_bedrock_gpkg.zip \
  --rules examples/ore_rules_625k.yml \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data \
  --jobs 4

.venv/bin/ukgeo make-coal-resource-tiles \
  --coal-resources ../../data/OGC_CoalResourcesForNewTechnologies.zip \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data
```

Generate a categorical surface geology skin from the same 625k data:

```bash
.venv/bin/ukgeo make-surface-geology-tiles \
  --bgs ../../data/BGS_Geology_625k_bedrock_gpkg.zip \
  --rules examples/surface_geology_625k.yml \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data
```

`examples/surface_geology_625k.yml` classifies each bedrock polygon by its dominant (first-listed) rock in `RCS_D`, its age and its group (`classifier.rules`, first match wins), so a mudstone-led unit is mudstone even if it also lists limestone. Every BGS polygon gets a class (`bedrock_stone` when nothing matches), and gaps of up to `coast_fill_blocks` between the polygons and the coastline take the nearest BGS class, so cliff edges keep their rock. Blocks: chalk = calcite, limestone = Create limestone, all sandstone, including Old/New Red Sandstone = sandstone, red mudstone (Mercia Mudstone) = terracotta, younger grey mudstone and shale = tuff, and only pre-Carboniferous mudstone, slate, pelite and schist = deepslate.

Fill Republic of Ireland zeros from EGDI without overwriting BGS GB/NI. `--fill-only` only paints zero cells; `pack_layer_regions` then merge-packs sparse raws into existing regions:

```bash
.venv/bin/ukgeo add-egdi-surface-geology-tiles \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data \
  --cache-dir ../../data/egdi_wfs_cache \
  --fill-only
```

Merge COP30 GeoTIFF elevation from `rasters_COP30.tar.gz` into an existing height dataset for Ireland, Northern Ireland, the Isle of Man, and nearby Irish/IoM islands:

```bash
.venv/bin/ukgeo add-cop30-height-tiles \
  --cop30 ../../data/rasters_COP30.tar.gz \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data \
  --resampling bilinear \
  --smoothing light \
  --height-deterrace \
  --target ireland-iom \
  --protect-mainland-gb
```

The COP30 overlay reads GeoTIFFs directly from the `.tar.gz`, reprojects them to the manifest CRS, writes UKGeo `height/*.r16` tiles in decimetres, and records a `height_overlays` entry in `manifest.json`. `--target` can be `ireland-iom`, `ireland-only`, `iom-only`, or `all-cop30`; `--protect-mainland-gb` remains enabled by default so overlapping COP30 pixels cannot replace England, Wales, Scotland, or Anglesey. `--minecraft-y-offset` is available for manual tuning but defaults to `0`. Use `--debug-written-geotiff ./debug_cop30_written.tif`, `--debug-target-mask-geotiff ./debug_cop30_target.tif`, or `--debug-land-mask-geotiff ./debug_cop30_land.tif` to inspect sampled/written cells and masks.

The old Northern Ireland OSNI 50m DTM overlay remains available for manual legacy use:

```bash
.venv/bin/ukgeo add-osni-height-tiles \
  --osni-dtm ../../data/osni_opendata_50m_dtm.zip \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data \
  --resampling bilinear
```

Mark the flat tidal strip along the coast as open sea. Run it once, after all other steps that read or write heights; it works on raw or packed tiles:

```bash
.venv/bin/ukgeo mark-tidal-strip-as-sea \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data
```

OS Terrain 50 gives the sea next to the shore a constant height such as -2.4 m, which the mod would otherwise turn into fen marsh. Flat below-zero patches that touch the sea, or larger ones close to it, are set to -6 m; sloping beaches and inland fens keep their heights.

Generate GB river mask tiles from OS Open Rivers:

```bash
.venv/bin/ukgeo make-river-tiles \
  --rivers ../../data/oprvrs_gpkg_gb_ie.zip \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data \
  --width-metres 220
```

Generate vegetation class tiles from the LCM 2024 GeoTIFF zip:

```bash
.venv/bin/ukgeo make-vegetation-tiles \
  --landcover ../../data/FME_3564346A_1778997494261_5633.zip \
  --manifest ./uk_world_data/manifest.json \
  --out ./uk_world_data \
  --jobs 4
```

This command writes two vegetation-derived layers by default:

- `vegetation/`: raw landcover classes for fine surface, flora, and hover detail.
- `biome_regions/`: a coarser dominant-landcover layer used by the Minecraft `BiomeSource` so biomes form broad coherent regions instead of raw raster speckles.

Tune the region layer with `--biome-region-factor`, `--biome-region-smoothing-passes`, and `--biome-region-min-area-cells`, or disable it with `--no-generate-biome-regions` for legacy manifests.

To remake the full checked-out GB dataset into `./uk_world_data_gb`, run:

```bash
./rebuild_uk_world_data_gb.sh
```

By default the rebuild script uses `../../data/rasters_COP30.tar.gz` for Ireland, Northern Ireland, and the Isle of Man, applies no vertical offset, and expands the west edge of the British National Grid extent so western Ireland is not silently clipped. Change `COP30_MINECRAFT_Y_OFFSET`, `INCLUDE_IRELAND`, and `USE_LEGACY_OSNI_HEIGHT` in `config.yml` when you want non-default behaviour.

The rebuild script writes to a temporary sibling directory first, validates the result, then moves the previous dataset to a timestamped backup before replacing it. Lower `ORE_JOBS` and `VEGETATION_JOBS` in `config.yml` on memory-constrained machines.

## Generate the default 25k x 50k world

Use the same commands without overriding `--world-width` or `--world-depth`.
The first height implementation uses a guarded in-memory output mosaic; for low-memory machines, generate smaller extents or replace the height path with a windowed VRT workflow.

## River station junction corrections

Station profiles are now constrained across directed reach junctions: downstream water cannot start above the incoming water. Only offending high profile values are lowered; lower downstream levels and genuine cascades remain. Station IDs, cross-track ownership, and per-reach smoothing are preserved. This fixes baked uphill slabs without restoring the runtime DEM clamp that caused river dips.

For a diagnostic around the reported spawn-area sites, run from the repository root with a new, empty output directory:

```bash
tools/ukgeo-tools/.venv/bin/python tools/ukgeo-tools/scripts/rebuild_station_region.py \
  --root tools/ukgeo-tools/uk_world_data_gb \
  --rivers data/oprvrs_gpkg_gb_ie.gpkg \
  --out /tmp/ukgeo-station-junction-review \
  --bounds -440 220 -40 460
python3 tools/ukgeo-tools/scripts/plot_river_qa.py \
  --reports /tmp/ukgeo-station-junction-review
```

The regional script loads national topology to preserve reach IDs, samples the selected tiles plus their upstream closure, and writes four station layers, `junction.csv`, and `report.json`. The report checks reach-ID compatibility and changed outer edges. This output is **diagnostic only**: changes reach the boundaries of this four-tile example, so overlaying it on old tiles would create seams. The actual regional bake changes water Y from 77→71 at −252, 385 and 72→71 at −85, 256; −57, 185 remains at 71.

For deployment preparation, rebuild the complete station layers into an isolated staging directory. The following commands use the checked-out GB manifest's existing `height` and `water/rivers` paths as input symlinks; only the copied manifest and new station layers are written. They do not rebuild terrain, geology, vegetation, river masks, river distance, or hover layers. This is a national **station-only** bake and can take substantial memory/time; it has not been run as part of the regional QA.

```bash
cd /home/zenyfh/Documents/GitHub/mapcreator
UKGEO_STATION_SOURCE="$PWD/tools/ukgeo-tools/uk_world_data_gb"
UKGEO_STATION_STAGE=$(mktemp -d /tmp/ukgeo-stations-XXXXXX)
mkdir "$UKGEO_STATION_STAGE/water"
cp "$UKGEO_STATION_SOURCE/manifest.json" "$UKGEO_STATION_STAGE/manifest.json"
ln -s "$UKGEO_STATION_SOURCE/height" "$UKGEO_STATION_STAGE/height"
ln -s "$UKGEO_STATION_SOURCE/water/rivers" "$UKGEO_STATION_STAGE/water/rivers"
tools/ukgeo-tools/.venv/bin/ukgeo bake-river-stations \
  --rivers data/oprvrs_gpkg_gb_ie.gpkg \
  --manifest "$UKGEO_STATION_STAGE/manifest.json" \
  --out "$UKGEO_STATION_STAGE"
```

Do not use `--resume-tiles` when correcting old station data: it skips completed tiles. The four outputs are `water/river_reach_id`, `water/river_station_id`, `water/river_water_y`, and `water/river_flow_azimuth`. The staging folder is a layer bundle, not a standalone runtime dataset. Review it against the matching source manifest before applying it to a separate test dataset/world. Changing existing worlds or installing these layers is a separate deployment step; the commands above do neither. Use [the mod's regression checks](../../mods/ukgeo/README.md#river-regression-checks-and-previews) and validate the result in newly generated test chunks.


### Ore-chunk Chunky CSV

Build a Chunky CSV of chunks that intersect metal ore layers (default coal/iron/copper/zinc/gold), then dilate by `--dilate` chunks:

```bash
.venv/bin/ukgeo ore-chunk-csv \
  --root ./uk_world_data_gb \
  --out ./uk_world_data_gb/pregen/ores_metals.csv \
  --ores coal,iron,copper,zinc,gold \
  --dilate 4
```

Copy the CSV to `config/chunky/ores_metals.csv` on the server and run `chunky pattern csv ores_metals` then `chunky start`. See [mods/ukgeo README](../../mods/ukgeo/README.md#ore-only-chunky-pregen-csv).

## Greenness (grass or bare rock)

`make-greenness-tiles` adds a `greenness` layer, 2 blocks per cell, one byte per cell: `0` is no data, otherwise the
greenest NDVI of the year is `value * 0.008 - 1`. The mod's `RockCover` combines it with the real slope to decide
whether a hillside shows its rock or keeps its grass. Without the layer the mod uses its older steepness rule.

```bash
.venv/bin/ukgeo make-greenness-tiles --root uk_world_data_gb
```

It reads the parts it needs straight from ESA's public bucket. Source: ESA WorldCover 2021 v200 NDVI composite, CC BY 4.0,
contains modified Copernicus Sentinel data (2021).

## Trees layer

CORINE (the vegetation layer) only maps areas of 25 ha or more, so most real trees are missing from it.
`make-tree-tiles` adds a `trees` layer on the vegetation grid (4 blocks per cell), one byte per cell:
`type << 6 | density` with density 0..63 and type 0 broadleaf, 1 conifer, 2 mixed, 3 parkland/hedgerow.
The ukgeo mod plants trees from it (see `DataTrees` in the mod README).

Sources, combined by keeping the strongest signal per cell:

- National Forest Inventory GB woodland (Forestry Commission, OGL v3), typed by interpreted forest type.
- OpenStreetMap (ODbL): woods/forests (`leaf_type` for conifer/mixed), scrub, parks, gardens, cemeteries,
  golf courses, orchards, residential areas, tree rows, hedges and single trees.
- CORINE woodland classes as a fallback where the above have little (mainly Ireland, which NFI does not cover).

Inputs live in `data/trees/` (`data/trees/fetch.sh` downloads them; the large files are not committed):

```bash
cd ../../data/trees && ./fetch.sh && cd -
.venv/bin/ukgeo make-tree-tiles --root uk_world_data_gb \
  --nfi ../../data/trees/nfi_gb_2024_shp.zip \
  --osm ../../data/trees/united-kingdom-latest.osm.pbf \
  --osm ../../data/trees/ireland-and-northern-ireland-latest.osm.pbf --jobs 12
```

About 7 minutes for the whole map on 12 cores. Densities per source are constants at the top of `src/ukgeo/trees.py`.

## Validate, preview, sample

```bash
.venv/bin/ukgeo validate-tiles ./uk_world_data
.venv/bin/ukgeo stats ./uk_world_data
.venv/bin/ukgeo preview ./uk_world_data --layer height --out preview.png
.venv/bin/ukgeo preview ./uk_world_data --layer surface --out surface_geology.png
.venv/bin/ukgeo preview ./uk_world_data --layer vegetation --out vegetation.png
.venv/bin/ukgeo preview ./uk_world_data --layer biome_regions --out biome_regions.png
.venv/bin/ukgeo preview ./uk_world_data --layer rivers --out rivers.png
.venv/bin/ukgeo preview ./uk_world_data --layer ore:zinc --out zinc.png
.venv/bin/ukgeo preview ./uk_world_data --layer ore:coal --style overlay --max-size 12000 --out coal_on_height.png
.venv/bin/ukgeo preview ./uk_world_data --layer ores --max-size 12000 --out ores_all.png
.venv/bin/ukgeo preview ./uk_world_data --layer ore:granite --out granite.png
.venv/bin/ukgeo preview ./uk_world_data --layer height --style gray --out height_gray.png
.venv/bin/ukgeo preview ./uk_world_data --layer height --max-size 12000 --out height_large.png
../hoverpreview-tools/generate_hover_previews.sh ./uk_world_data ./hoverpreviews
PREVIEWS=./hoverpreviews ../hoverpreview-tools/open_hover_map.sh ./uk_world_data
.venv/bin/ukgeo sample ./uk_world_data --x 0 --z 0
```

The preview PNGs show the whole generated map extent, downscaled so the longest side is `--max-size` pixels. Use a larger `--max-size` for a more detailed whole-map image. `--max-size 0` writes native tile resolution, but the default 25k x 50k world is a very large image and can require several GB of RAM.

`../hoverpreview-tools/generate_hover_previews.sh` writes a `hoverpreviews` folder containing stackable PNG layers (`layers/height.png`, `layers/surface.png`, `layers/vegetation.png`, optional `layers/biome_regions.png`, `layers/rivers.png`, and one PNG per ore under `layers/ores/`) plus downsampled `mips/` versions and sample PNGs for hover text. `../hoverpreview-tools/open_hover_map.sh` reads those pre-rendered images instead of processing raw tile layers in the GUI, starts at a fit-to-window zoom, and dynamically picks lower-resolution mips when zoomed out. Mouse wheel zooms around the cursor, middle/right drag pans, and hovering shows Minecraft `x/z`, height, tile/cell, vegetation/biome-region data where available, and British National Grid easting/northing. Left click copies the Minecraft `x z` pair to the clipboard.

To build the standalone hover app:

```bash
../hoverpreview-tools/build_hover_binaries.sh
```

The generated executable/binary expects a `hoverpreviews` folder in the same directory when launched. It bundles Python and the Python packages it needs, so the target machine does not need Python, NumPy, Pillow, or PyInstaller installed. On Linux the script builds `../hoverpreview-tools/dist-hover/ukgeo-hover-linux`; it also builds `../hoverpreview-tools/dist-hover/ukgeo-hover.exe` when run on Windows, or from Linux if Docker is available for the Windows PyInstaller image.

Copy the finished `uk_world_data` directory to the Minecraft client/server root, or point the mod config at another directory.
