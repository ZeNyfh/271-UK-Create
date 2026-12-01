# Data Files

Large binaries used by the hover map and ukgeo tooling are split across two
storage systems:

| Kind | Where |
|------|--------|
| Hover map zip, world tile zip parts, FME landcover parts | GitHub Release tag [`data-assets`](https://github.com/ZeNyfh/271-UK-Create/releases/tag/data-assets) |
| Smaller source GIS zips / geojson / WMS cache | Git LFS in `data/` |

Do **not** commit the Release-hosted archives into Git/LFS — that is what blew
the LFS quota (every revision of a multi‑GB zip counts forever).

## Fetch / publish helpers

```sh
# Download into data/
./scripts/fetch-data.sh hover     # hover map archive for local Pages preview
./scripts/fetch-data.sh world     # uk_world_data_gb.zip.part*
./scripts/fetch-data.sh fme       # landcover parts
./scripts/fetch-data.sh all

# Upload / replace assets on the rolling data-assets Release
./scripts/publish-data-assets.sh hover
./scripts/publish-data-assets.sh world
./scripts/publish-data-assets.sh fme
```

Publishing the hover zip also dispatches the GitHub Pages workflow so
https://zenyfh.github.io/271-UK-Create/ picks up the new imagery.

## Landcover (FME)

Split parts live on the `data-assets` Release. After `./scripts/fetch-data.sh fme`:

```sh
cat data/FME_3564346A_1778997494261_5633.zip.part* > data/FME_3564346A_1778997494261_5633.zip
```

The reconstructed `.zip` is gitignored.

## UK world tiles (`uk_world_data_gb`)

```sh
./scripts/fetch-data.sh world
cat data/uk_world_data_gb.zip.part* > data/uk_world_data_gb.zip
unzip -o data/uk_world_data_gb.zip -d tools/ukgeo-tools/
```

Do **not** commit individual `.u8rg` / `.r16rg` tiles.

## Hover previews (published map)

Website imagery is a single archive on the Release:

```sh
./scripts/fetch-data.sh hover
unzip -o data/uk_world_data_gb_hoverpreviews.zip -d tools/ukgeo-tools/uk_world_data_gb/
```

After regenerating previews locally:

```sh
(
  cd tools/ukgeo-tools/uk_world_data_gb
  zip -qr ../../../data/uk_world_data_gb_hoverpreviews.zip hoverpreviews
)
./scripts/publish-data-assets.sh hover
```

The Pages workflow downloads that Release asset during deploy (no Git LFS).

## Reclaiming LFS quota

Removing files from git history does **not** delete GitHub LFS objects. After
this migration, ask GitHub Support to purge orphaned LFS OIDs for this repo, or
recreate the repository from a clone that no longer references them. Until then
old FME/world/hover revisions can still count against the 10 GB free quota.
