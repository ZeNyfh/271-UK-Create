# 271 UK Create

This is a NeoForge 1.21.1 / Java 21 mod with mod id `ukgeo`.

## Build

```bash
cd mods/ukgeo
./gradlew build
```

To deploy only UKGeo to the configured client and stopped server, with backups:

```bash
cd /home/zenyfh/Documents/GitHub/mapcreator
ONLY_UKGEO=1 ./scripts/deploy-uk-create.sh all
```

This builds UKGeo with the configured JDK 21, backs up previous `ukgeo-[0-9]*.jar` files under each instance's `backups/ukgeo-jar-<timestamp>`, and installs the new JAR. Other mods (including `ukgeo-animals`), configs, scripts, and world data are preserved. This mode does not start or restart Minecraft. The usual `client` and `server` targets also accept `ONLY_UKGEO=1`; use `DO_BUILD=0` when the JAR has already been built.

## Runtime data

Generate `uk_world_data` with `tools/ukgeo-tools`, then place it in the game or server root:

```text
<game root>/uk_world_data/manifest.json
<game root>/uk_world_data/height/000_000.r16.gz
<game root>/uk_world_data/ores/coal/000_000.u8.gz
```

If the directory is missing or invalid, the generator logs a warning and creates fallback flat terrain.

You can override the data directory in `config/ukgeo-common.toml`:

```toml
data_root = "/absolute/path/to/uk_world_data"
```

Relative paths are resolved from the game or server root.

## Worldgen stability knobs

UKGeo's local terrain, water, ore, and flora placement runs by default. Delegated vanilla/modded biome feature decoration is opt-in because some modded feature graphs can recursively wait for neighbouring chunks during teleport or edge-of-view generation.

To re-enable delegated biome features for testing:

```text
-Dukgeo.enableBiomeFeatureDecoration=true
```

To force-disable them even if another launch profile enables them:

```text
-Dukgeo.disableBiomeFeatureDecoration=true
```

## World preset

The bundled preset is `ukgeo:uk_geological_create` and the custom generator type is `ukgeo:heightmap`.
If the Minecraft UI does not expose custom presets in your pack, create the world from JSON/datapack settings that reference:

```json
{
  "type": "ukgeo:heightmap",
  "biome_source": {
    "type": "minecraft:fixed",
    "biome": "minecraft:plains"
  },
  "sea_level_y": 64,
  "min_y": -256,
  "gen_depth": 2288,
  "fallback_height": 72,
  "use_config_data_root": true
}
```

## Rivers / Strahler order

Channel half-widths follow OpenRiverNetwork Strahler order 1–7 ([openrivers.net](https://openrivers.net/)). At axis scale 1.0 the baked survival table is 1→1, 2→1, 3→2, 4→3, 5→5, 6→7, 7→10 (roughly ×2 at axis scale 2.0). The `uk_geological_create` preset sets `river_widen_radius` to `0` so runtime uses data-driven widths; `MIN_RIVER_CHANNEL_HALF_WIDTH` defaults to `1` so order-1 brooks can stay a single-block half-width.

Steep low-order brooks are shallower (`order ≤ 3` with `slope ≥ 1`, or `order ≤ 2` with `slope ≥ 2` caps at 2); larger rivers keep order depth so steep carved banks do not freeze a depth-2 shelf. Channel max depth comes from slope/order only; the wet cross-section is a continuous semicircle soup-bowl (`RiverChannelForm.bowlDepth01` = √(1−s²)), not a flat floor with thin rim or edge-distance terrace rings. Lake bathymetry uses the same bowl over ~16 blocks from shore (no shelf terrace then drop). Dry banks carve with a steeper talus (~0.65) so the rim climbs into land sooner instead of a wide flat brim. Wet river columns keep their baked station water Y across local DEM depressions and bed-material changes. Dry banks retain their local DEM safety clamp. Bed smoothing preserves river water Y. Dry banks retain their world-coordinate distance/talus profile from the station resolver; finishing does not notch them once per nearby cascade/steep water cell or infer a new bank distance from the carved height. This avoids accumulated cuts, isolated raised blocks, and bank changes caused by chunk boundaries.

At DEM Y ≥ 128, the channel bed cannot cut more than three blocks below the original terrain, including after bed smoothing. The channel becomes shallower before changing its water level. If the permitted bed is at or above the baked water plane, that column keeps its original terrain and stays dry. A mismatched corridor through a mountainside therefore cannot create raised water sheets or a deep artificial canyon. This can narrow or interrupt an incompatible corridor; continuous flow there requires correcting the source river profile or alignment. Lowland valleys retain their existing incision behavior.

Highland smoothing preserves source DEM valleys inside active river corridors instead of filling them with the average height of surrounding hills. Protection covers the channel and its half-block edge jitter, then fades across the existing eight-block bank reach. Smoothing that lowers terrain still applies. This keeps compatible mountain streams from being buried above the incision limit, while their water remains on the baked station profile. It requires a mod update only and affects newly generated chunks; existing saved terrain is not repaired.

The [mountain bank fixture](src/test/resources/river-qa/mountain-banks.csv) records all 4,096 terrain columns at X −13376…−13313, Z −34320…−34257 near the reported jagged banks. It includes the current shaped DEM, reach/water tiles, half-block distance codes, half-widths, and four-block steepness samples. The test requests depth 2 and runs production river resolution and finishing across 16 complete chunks, asserting that dry bank profiles, water occupancy, and water Y survive finishing. A synthetic diagonal cascade also checks the mountain bank incision budget and compares overlapping banks under two chunk origins. These runtime changes affect new generation only and need no rebake.

### Lakes and structures

Each connected lake uses one terrain-derived water plane across chunk boundaries. Its level is the lower decile of DEM samples on the vegetation grid, which rejects isolated low pits and high shoreline samples. Chunk finishing no longer lifts separate lake fragments to local maxima. Bilinear freshwater coverage trims corners of the coarse vegetation cells without expanding water onto land; the source raster still limits shoreline detail. Lake depth follows the existing world-coordinate bathymetry.

Lake sampling also caches land and rejected river artifacts, bounded to 65,536 negative coarse cells using the same concurrent FIFO cache as terrain queries. Overlapping shore and river-mouth scans reuse those classifications. Shore coverage and cached water levels do not wait for another thread to resolve a new lake plane; only new component-plane calculations serialize. Concurrent cold misses may duplicate classification, while lake geometry and levels remain unchanged. `LakeSurfaceTest` covers overlapping scans, bounded eviction, concurrent queries, and progress during a blocked component calculation. This runtime fix needs only a mod update, with no data rebake.

Coastal land above sea level gets a modest distance-based shore talus (beach ≤12, talus fade-out by ~40 above sea, max drop 8), so estuary valleys are not forced into wide flooded shelves, plus a local 1–2 block despike near water. Ocean floor deepens from shore toward open water (slope curve 0.5, full deep-floor target — not a frozen sea−2 shelf). Noise caves carved under planned river/lake/sea water fill with water and are not stripped as stray aquifer pockets (up to 6 chunks from that water; a cave that runs on further, or into a chunk that is already finished or already has its half of a structure such as a trial chamber, drains and is sealed with stone, so that no pond ends in a wall of water at a chunk edge, and finished chunks are never written into); dry-land stray water is still removed. After structure `placeInChunk`, solid foundations (cobble/stone/planks/etc.) stretch downward up to 32 blocks to meet uneven DEM terrain (villages and other jigsaw starts). These are runtime-only fixes for new chunks; no national data rebuild.

Structure height queries include inland water and distinguish water surface from ocean-floor heightmaps. Structures use their normal water placement behavior: UKGeo does not reject a start because it overlaps a river or lake. The existing mountain-village and near-land monument restrictions remain in safe decoration mode. Terrain water repairs finish before decoration so village paths, underwater structures, dry interiors, and structure-placed water survive. This applies to new generation; it does not restore previously rejected structures or repair saved builds.

On chunk load in UKGeo worlds, an early listener removes only the empty `StructureStart.INVALID_START` placeholders left by the former water-overlap filter, before Surveyor indexes structures. Actual structure starts remain intact. This prevents the null-structure registry lookup that crashed Surveyor 1.2.4, including when reloading saved placeholders. No world reset or data rebake is needed. `LegacyStructureStartsTest` checks placeholder cleanup and retention of other starts.

Structure height queries run before a chunk height window exists. They use the cached dataset sampler, as do LOD queries without a window. `HeightTileWindowTest` covers this fallback with real temporary height tiles, window priority, missing data, and tile boundaries; no Minecraft registry bootstrap is needed.

### Fenland and marsh below sea level

OS Terrain 50 puts drained land such as the Fens and the Broads at 0 to about -3 m. The height layer reads every negative sample as NODATA, so these areas used to generate as open sea up to `ukgeo.oceanDeepFloorDepth` blocks deep. `Fenland` keeps them as shallow marsh: a column with raw DEM between 0 and -5 m that is not a lake or an active river claim, and has no open sea within `ukgeo.fenlandOpenSeaClearance` blocks (default 32), gets 1 block of water at sea level, 2 where the DEM is -1 m or lower, broken up by tussocks flush with the water. Open sea for this test means NODATA, missing height data or DEM below -5 m, decided once per 8×8-block cell so chunks agree on the edge. Fen pools grow no beach sand, and the biome source gives them their vegetation biome instead of ocean. Lakes, rivers and below-sea ground near the coast keep their existing shapes. The flat tidal strip that OS Terrain 50 draws along the coast is also a few metres below zero; `ukgeo mark-tidal-strip-as-sea` lowers it to -6 m in the height data so it counts as open sea and never becomes marsh.

JVM flags: `-Dukgeo.fenland=false` restores the old sea behaviour, `-Dukgeo.fenlandOpenSeaClearance=<blocks>` sets the coast clearance, `-Dukgeo.fenlandTussockShare=<0..1>` sets the share of dry tussocks (default 0.35). This is runtime-only; already generated fen chunks keep the old deep water until they are deleted and regenerated. `FenlandTest` covers the depth limit, tussocks, the coastal clearance and window/dataset agreement.

### Wetland biome edges

Biome classes come from the 32-block `biome_regions` layer, so a wetland border such as the Lincolnshire coastal marsh against arable showed as a regular 32-block staircase. `WetlandEdgeRefiner` changes only columns within reach of a wetland/dry-land region border: it warps the lookup point with smooth noise (up to about 38 blocks) and keeps wetland where the cone-weighted wetland share of land region samples within 24 blocks is at least half. Each wetland area keeps its outline, and its edge becomes a natural curve. Water samples are left out, so coasts and lakes stay where the height data puts them. Other class borders are unchanged. `-Dukgeo.wetlandEdgeSmooth=false` turns it off. This is runtime-only; generated chunks keep their old biomes until they are regenerated. `WetlandEdgeRefinerTest` covers the staircase, unchanged interiors and coast edges.

### River banks and tidal reaches

Every river slopes down from its bank with the same profile as a half-width-10 river such as the Trent (`RiverChannelForm.BANK_PROFILE_MAX_HALF_WIDTH`). Wider rivers keep that bank slope and carry full depth across the middle, so the Thames no longer has a margin 6–9 blocks wide that is only 1 block deep.

Where a river meets ocean, the river bed and the estuary floor follow one slope away from dry land (`RiverOceanTransition.SHORE_SLOPE_PER_BLOCK`). The estuary floor is never shallower than the coastal shelf and never deeper than the open sea floor. Through London the tidal Thames has no height data mid-channel and is generated as ocean. That slope applies to mouths on the open coast.

Tidal rivers of any size, and inland rivers mapped wider than the Trent (half-width above 10), get one bed from bank to bank (`WideRiverBed`), whichever kind of column each part is stored as. The sea floor only knows its distance to land, so a 49-wide Thames became a V 48 blocks deep, and it restarted 2 deep beside river columns that have height data, leaving a second channel inside the river. Up to about 23 wide, a tidal river has the bowl of an inland river of its width, at most 6 deep. From 28 wide the bed is 1 1 2 2 3 3 deep along each bank, then drops about 0.75 per block into a rounded floor a quarter as deep as the river is wide: 10 at 41 wide, 12 at 49, 17 at 70, never more than about 19 plus a block of bed bumps. In between, the two blend.

The width at a point is that of the widest circle of water covering it, measured to the block up to 80 across. It is compared with the largest mapped river nearby: up to 2.5 river half-widths (at least 24 blocks across) is all river, from 6 on (more for small rivers) is sea floor, and in between the two blend, averaged over about 50 blocks so an estuary deepens evenly. Within about 64 blocks of a mapped river the sea floor no longer takes river columns for land, and the coastal shelf rule above does not apply. Water with no river nearby, open coasts, fen marsh and lagoons away from the river keep their shapes; islets under 48 blocks are banks but do not make a river count as narrower. The Menai Strait also keeps the sea floor: the river data maps it as a small river, and it is as narrow as one in places, so `WideRiverBed.SEA_STRAITS` lists it by position. Bank smoothing and beach planning still read the plain sea floor, so dry banks and beaches do not move.

Tidal rivers are level from bank to bank. Baked river levels are a block or more above the sea and come down to it with distance from sea cells. In a wide tidal river those lie mid-channel, so its sides stayed higher than its middle. River water that shares one circle of open water with sea in the inner half of it now comes down toward sea level, and so do side streams and the river above, less with distance along the water (`WideRiverBed.Bed.tideDistance`). The ground of the banks is still shaped from the older level, so it does not move. No column drops by more than 3 blocks, or the water would stand far below those banks, and from 8 blocks up a side stream by more than one (`RiverOceanTransition.maxTidalDrop`). An older level more than 3 above the sea belongs to a steep side stream or a river running downhill, which keeps the rest of its slope. Rivers under 20 blocks wide and levels more than 8 above the sea (waterfalls) keep the older rule. Chunk finishing no longer raises columns beside a one-block step: the raised water spread to the chunk edge and stopped there, leaving a seam in the surface and the bed.

Rivers up to about 16 wide, tidal or not, have their own bed (`SmallRiverBed`). `RiverChannelForm.bedRoughnessDelta` adds bumps about a block high, which left a river 10 wide and 3 deep looking pitted, but one even depth all along looked flat. So the depth varies in large, smooth shapes:

- **Pools and shallows** take turns every 10–40 blocks. A river 10 wide goes from 2 deep in the middle to 4 or 5 and back. Their noise is compared with the river about 30 blocks up and down stream, so no long stretch has only one of them.
- **Bends** are deeper toward the outer bank and slope gently from the inner one. The code finds bends by comparing the middle of the water within 9 blocks with the middle within 24.
- On **straight stretches** the deepest line wanders from side to side.

Depths are whole blocks. Neighbouring columns differ by one at most, every bank starts 1 deep, and patches under 7 columns take the depth around them. From 16 to 23 wide this bed gives way to the bowl of `RiverChannelForm`. Where a stream steps down with its water level, or a mountain channel meets the limit of three blocks below the ground, the bed still follows those. Brooks up to 6 wide are only 1–2 deep, so little of this shows in them.

### River bed blocks

`RiverBedBlocks` gives each surface geology one main block, a second one along the shallow edges and a third in ribbons mid-channel: chalk rivers are gravel with clay edges and some dirt, clay rivers clay with gravel edges and some packed mud, and so on. `RiverBedBlocks.MIXES` holds the blocks by class name; change them there. Over a long river the main block covers about 60% of the bed, the edges a quarter and the ribbons an eighth. Edges and ribbons widen and narrow slowly along the river. Ribbons end in points, and edges are narrower in steep rivers.

Geology classes count by their share of the ground within about 50 blocks (`RiverBedBlocks.Square`), so scraps of another class do not show and one rock gives way to the next gradually. Edges and ribbons that the next rock does not have narrow to nothing before the border. The coarser of two main blocks runs on mid-channel and the finer one along the banks, so the border is never a line straight across. Columns without a geology class, mostly tidal water, use the nearest known one within 128 blocks.

Hard rock only lies in small rivers (Strahler orders 1–3), in place of the third block, and ends before a larger river. Upland means at least 200 m above sea level, or ground that rises 60 m within 24 blocks.

Rivers up to about 15 blocks wide on hard rock have deposits of loose stone: groups of about 3–10 blocks of cobblestone, mossy cobblestone or stone, with a second of these at one end (`RiverBedBlocks.Deposit`). They cover about an eighth of the bed, in some stretches much more than in others, and are more common along the banks and inside bends. They replace bed blocks, so they add no bumps. Where the main block is sand, only upland rivers have them. Upland brooks up to 7 wide have about half as many, and also clusters of 1–4 mossy cobblestone blocks, about 8% of the bed, some with one moss block beside them.

Inland rivers, tidal rivers and stretches of river that land cover marks as lake all follow this rule. It gives way to the sea's gravel in large, soft areas where a river opens into the sea. Real lakes, the Menai Strait and the open sea keep their beds. Sand and gravel with a cave right below are replaced by coarse dirt or clay, so the bed does not fall in.

Caves and ravines do not open into river beds or banks. The planned ground there is put back once every cave step has run (`ChunkTerrainPlanner.copyRiverGround` and `restoreRiverGround`): the bed and the five blocks below it, and the whole bank from its surface to six blocks below the water level. That covers 12 blocks from the water, then thins out over 9 more, give or take 3, so that a cave opening on land ends in a ragged, thinning roof and not in a straight wall (`WideRiverBed.Region.bankShare`). Caves still run underneath. Toward the open sea the kept ground thins out to nothing; real lakes, sea cliffs and land further from a river are left to the caves.

The rule depends only on world position and is built once per 256-block region, so chunk order, LOD and structure queries agree. This is runtime-only; existing chunks keep their old beds until they are regenerated. `WideRiverBedTest` covers the profile, mixed river and sea columns, opening into the sea, riverless inlets, islets, region borders and chunk order.

### Modded flora and the flora backfill

UKGeo plants Farmer's Delight and Wilder Nature flora itself (`ModdedFlora`); the mods' own biome features do not run (full biome decoration is opt-in). Arable and grassland get Farmer's Delight wild crops, woodland gets mushroom colonies, broadleaf woodland also gets hazelnut bushes, and dry coastal beach sand gets clumps of sandy shrub. A listed block that is not registered logs a warning once and is skipped. `ModdedFloraTest` checks the lists against the installed mod versions, so update it when a mod is upgraded.

Chunks generated before hazel and sandy shrub were added get them from the flora backfill (`FloraBackfill`). Every chunk carries a saved `ukgeo:flora_v1` marker once it has this flora, whether generated or backfilled, so each chunk is backfilled once and a plant a player removes never returns. Chunks loaded from disk without the marker are backfilled on the server thread within a small per-tick budget, placing a plant only on undisturbed ground and replacing at most a short plant. Chunks with more than 10 minutes of inhabited time are left alone. To sweep the whole world, copy `flora_backfill.py` next to `pregen/nfqueue.py` and run it instead of nfqueue while nobody is online; `/florabackfill status` shows progress. Disable with `-Dukgeo.disableFloraBackfill=true`.

### River regression checks and previews

From the repository root, with JDK 21 (the system default may be newer):

```bash
cd mods/ukgeo
JAVA_HOME="$HOME/.jdks/temurin-21.0.11" \
PATH="$HOME/.jdks/temurin-21.0.11/bin:$PATH" ./gradlew test build
cd ../..
tools/ukgeo-tools/.venv/bin/python -m pytest -q tools/ukgeo-tools/tests/test_river_stations.py
python3 tools/ukgeo-tools/scripts/plot_river_qa.py
```

The plotting command needs NumPy and Matplotlib. `RiverPlanningTest` and `LakeSurfaceTest` write CSV reports to `mods/ukgeo/build/reports/river-qa/`; the script plots them to `tools/ukgeo-tools/tests/output/river_qa_{spawn,mountain,lake}.png`.

The [spawn fixture](src/test/resources/river-qa/spawn.csv) samples the local dataset at X −80…−33, Z 160…223, including the reported location −57, 185. It records raw DEM converted with the station baker's Minecraft Y defaults, reach/station ownership, baked water Y, and river distance/width. The test requests depth 3 and runs the production Java finishing passes across 12 chunks. The former DEM clamp would lower 236 of its 2,396 wet columns; the corrected planner keeps all of them at the baked Y=71. Station owner IDs identify stamped cells; original station positions are not stored in these tiles.

The mountain preview is synthetic: a sloping DEM, requested depth 5, and a four-block baked cascade. It checks that finishing passes preserve water levels and the incision budget. The [lake fixture](src/test/resources/river-qa/lake-coarse.csv) contains 741 actual coarse freshwater cells around −396, 433, including shoreline samples at Y=71…73; the model gives the connected lake a shared Y=72. Its preview compares coarse mask/DEM inputs with corner trimming and the shared plane. Production also filters river artifacts from the freshwater mask.

The [mountain valley fixture](src/test/resources/river-qa/mountain-valley.csv) records 1,193 river-mask cells across 232 stations of reach 187314 near −13605, −34286. Source heights, the preset's radius-20 / step-10 neighbourhood means, and the installed station tiles reproduce the missing-stream report. At that location, smoothing lifts source terrain from Y=245 to Y=251 above baked water Y=245. Previously 167 stations had no wet recorded cells; valley protection retains wet cells at all 232 stations, including after finishing passes. Six individual cells still fail the original incision constraint. Unrecorded cells are filled with dry terrain for that finishing check; it is not a full Minecraft generation or fluid-connectivity test.

Preview comparisons show removed rules and planned geometry, not a rendered Minecraft world. These checks do not exercise final block placement, lake-mouth blending, modded structure integration, or later fluid ticks. Validate the new lake/structure changes in a new test world around −396, 433 and −177, 310. Floor material is selected after resolving channel height and cannot change the planned water level.

The runtime lake/structure fixes and the previously confirmed river DEM-clamp/geology fixes require only a rebuilt mod JAR. The raised slabs at −252, 385 and −85, 256 are different: their installed station data already contains Y=77 and Y=72 respectively, next to Y=71 water. The baker now constrains downstream reach profiles to incoming junction levels, producing Y=71 at both points without per-column DEM clamping. Those corrections require rebaking the four station layers; see [isolated rebuild instructions](../../tools/ukgeo-tools/README.md#river-station-junction-corrections). No height, geology, vegetation, distance, or hover layers need rebuilding. Regional previews are diagnostic only because corrections can continue beyond their tile boundaries.

The QA commands leave live worlds and runtime data untouched. The confirmed steep-geology fallback remains covered by the registry-independent geology tests.

## Data trees

When the dataset has a `trees` layer (built by ukgeo-tools `make-tree-tiles`), `DataTrees` plants trees
from it in every new chunk, and ukgeo's own land-cover biomes stop using their CORINE-based vanilla tree
features (no more jungle/acacia trees in English woods). Each block column has a fixed chance of
`density * treesPerCell / 16`, so the same column always gets the same tree. Tree mix per type:
broadleaf oak/birch/fancy oak, conifer spruce/pine, mixed all of those, parkland mostly fancy oak and oak.
Trees only go on natural soil with room above, never in water or on paths and builds.

- `-Dukgeo.dataTreesPerCell=0.8` — expected trees per 4x4-block cell at full canopy (~13 per chunk in woodland).
- `-Dukgeo.disableDataTrees=true` — back to the old CORINE-only biome trees.

Chunks generated before the layer existed were planted once (Dec 2026) by a temporary add-on,
[`mods/ukgeo-treebackfill`](../ukgeo-treebackfill/README.md). It is deprecated: the logic above in the mod
replaces it, and it is kept for reference only.

## Commands

```text
/ukgeo check
/ukgeo cache
/ukgeo perf
/ukgeo sample <x> <z>
/ukgeo water <x> <z>
/ukgeo where <x> <z>
/ukgeo pregen-recover [world]
```


## VanillaBackport biomes

Optional soft dep on [VanillaBackport](https://modrinth.com/mod/vanilla-backport) (+ BlackGear Platform). When present, `UkGeoVegetationBiomeSource` remaps woodland in oversized BNG regions:

- `minecraft:pale_garden` — Dartmoor, Exmoor, Eryri lower slopes, W Highlands Celtic rainforest, W Ireland oak belt
- `minecraft:dappled_forest` — Scottish Highlands/islands, Pennines, Lake District, NI uplands
- `minecraft:sulfur_caves` — underground in Wales (stronger in Vale of Glamorgan / S Wales sulfate core)

Safe vegetal path (biome feature decoration stays off by default): pale oaks / poplars via `pale_garden_vegetation` / `trees_dappled_forest` (not birch+oak/taiga stand-ins). Woodlands stay dense; non-woodland UKGeo biomes get no tree features. Sulfur features use throttled `ukgeo` placed_feature copies (spike ~8–16, cluster ~4–8, pool 12) to avoid VB’s multi-hundred counts killing chunkgen; all place without biome check once the chunk is gated by `sulfur_caves`. Sulfur wins over lush in Wales (defaults: Vale noise >0.20, soft Wales >0.40). Chunky pregen must generate the same full content as play — do not skip or disable sulfur (or other) features for speed. `-Dukgeo.sulfurCaveAutoDisableMs` and `-Dukgeo.fullBiomeDecorationAutoDisableMs` default to / should be `0` so a slow chunk cannot permanently disable decoration for the session. Emergency only: `-Dukgeo.disableSulfurCaveDecoration=true`.

Runtime forest expand (no tile rebuild) promotes vegetation classes 3–9 toward woodland in those priority boxes plus densest IE/NI belts. Nautiluses are disabled via instance `config/vanillabackport-common.toml` (`has_nautilus = false`), not a biome modifier.

Woodland biome edges are soft-faded at runtime (`-Dukgeo.woodlandEdgeSoftBlocks=48`, disable with `0` or `-Dukgeo.woodlandEdgeSoftEnabled=false`) so BlueMap/forest boundaries are less blocky. Already-generated chunks need regen for trees/biomes to match; re-render BlueMap after.



## Ore-only Chunky pregen (CSV)

Pregenerate only chunks that contain metal ore layers (coal/iron/copper/zinc/gold) via Chunky’s CSV pattern:

```bash
cd tools/ukgeo-tools
.venv/bin/ukgeo ore-chunk-csv \
  --root ./uk_world_data_gb \
  --out ./uk_world_data_gb/pregen/ores_metals.csv \
  --ores coal,iron,copper,zinc,gold \
  --dilate 4
```

Copy `ores_metals.csv` into the server’s `config/chunky/` directory, then in-game (after pausing/cancelling any rectangle/square task):

```text
chunky pause
chunky cancel
chunky pattern csv ores_metals
chunky start
```

Do **not** set a square/circle radius on the CSV task (radius clipping can mark the task finished early). Prefer deploy pregen JVM args (`config/server/pregen/user_jvm_args.txt`) for cache/IO opts only — pregen must still place full worldgen content (same as play), including sulfur caves.

`--dilate 4` expands ~64 blocks (Chebyshev) so shores/access aren’t razor-thin. Optional `--mca-snap` expands to full 32×32 MCA regions (fatter).

## Chunky pregen performance (content-preserving)

Pregen generation must match normal play. Optimize with caches and IO only — never skip or permanently disable worldgen features. Deploy profile (`config/server/pregen/user_jvm_args.txt`) keeps:

- FIFO empty-origin `BoundedCache` (soft-cap-without-eviction removed; recent empties stay useful under churn)
- Larger ore caches (`maxOreVeinPlanCache` / `maxOreSliceBagCache` / `maxOreEmptyOriginCache` / `maxOreRegionIndexEntries`)
- Packed region reads use partial FileChannel I/O by default (`ukgeo.regionFileCacheEntries=0`); full-file cache is an opt-in escape hatch only (height `.r16rg` files are ~20MB+ and thrash humongous GC under CSV pregen). Pregen instead raises decoded tile caches (`heightTileCacheEntries`) and uses a shared read-only region channel cache (`regionChannelCacheEntries`) so mass plan threads avoid open/stat serialization without caching whole 20MB blobs
- Score=0 + baseAttempts=0 empty-origin skip for all score-layer ores (content-preserving: attempts always 0, so bag rebuild is skipped)
- `-Dukgeo.sulfurCaveAutoDisableMs=0` and `-Dukgeo.fullBiomeDecorationAutoDisableMs=0` so slow chunks cannot permanently disable features
- Chunky watchdog resume fix (`continueTask` after cache clear / failed mid-pause recover)

## Chunky pregen watchdog

Optional recovery helper for long Chunky pregen runs that stall when UKGeo ore caches grow large. Requires the `chunky` mod and an explicit enable flag (default off):

```text
-Dukgeo.chunkyWatchdog=true
```

Tunables (defaults shown):

```text
-Dukgeo.chunkyWatchdog.lowRate=2.0
-Dukgeo.chunkyWatchdog.badSamples=5
-Dukgeo.chunkyWatchdog.cooldownSeconds=90
-Dukgeo.chunkyWatchdog.pauseMillis=3000
```

When progress rate stays below `lowRate` for `badSamples` consecutive samples, the watchdog pauses the Chunky task for that world, clears vein-plan / slice-bag / region-index caches (**keeps** empty-origin negatives — clearing them caused rebuild storms with `emptyOriginsCached≈0`), waits `pauseMillis`, then **continues** the task (never cancel). Empty-origin cache is FIFO-bounded and normally sits near its max during healthy pregen, so size alone is not a recover trigger. Manual ops: `/ukgeo pregen-recover [world]` (permission 2; default world is the current dimension id). If recover fails mid-pause, UKGeo still attempts `continueTask` so Chunky is not left paused.

## Distant Horizons (LOD)

When [Distant Horizons](https://modrinth.com/mod/distanthorizons) (`distanthorizons`) is installed, UKGeo registers a custom DH world generator for levels using `ukgeo:heightmap`. LODs are built from UK height/surface tiles via `surfaceY` / `sampleLodColumn` — **not** via Minecraft `fillFromNoise` / DH `INTERNAL_SERVER` full chunk generation. Ores, caves, trees, and structures are skipped on the LOD path.

Enable (default when DH is present / flag unset):

```text
-Dukgeo.enableDhLodGenerator=true
```

Disable (dedicated server `config/server/user_jvm_args.txt` sets this so DH uses normal chunk loading):

```text
-Dukgeo.enableDhLodGenerator=false
```

Look for `UKGeo DH LOD generator registered` (or a skipped reason) in the log once per session.

## Debug / perf JVM flags

Useful dedicated-server `-D` flags (see `config/server/user_jvm_args.txt`):

```text
-Dukgeo.debugPerfSummary=true
-Dukgeo.perfLogIntervalChunks=100
-Dukgeo.debugWaterPlan=true
-Dukgeo.debugWaterX=-43
-Dukgeo.debugWaterZ=26
-Dukgeo.debugWaterY=75
-Dukgeo.debugWaterRadius=48
-Dukgeo.slowFillFromNoiseWarnMs=250
-Dukgeo.slowApplyBiomeDecorationWarnMs=250
```

Do **not** enable `-Dukgeo.debugTimingSpam` (too noisy). Optional: `-Dukgeo.debugGenTimings`, `-Dukgeo.debugCaves`, `-Dukgeo.debugOrePlacement`.

`/ukgeo check` and `/ukgeo where` print `axis_scale` from the TileManifest when present.

## Map scale (website vs server)

Runtime `uk_world_data` targets `axis_scale` **2.0** (~13 m/block, world ~68462×100000). Older 1.0 datasets (~26 m/block, ~33462×50000) need `serverXZ ≈ websiteXZ / 2` if mixed with a 2× hover map. Vertical `height_scale` in the world preset is terrain exaggeration only, not horizontal map scale.

## Create zinc

The mod does not compile against Create. Zinc ore block ids are resolved by registry id at runtime. If `create:zinc_ore` or `create:deepslate_zinc_ore` is absent, zinc placement is skipped and a warning is logged. In a final modpack, make Create required in your pack manifest or loader metadata if zinc generation is required.

## BlueMap UK border markers

The live web map's UK outline is generated from the height layer by `tools/ukgeo-tools/scripts/export_bluemap_uk_border.py`. Setup, sync and `/bluemap reload` steps: [`config/server/README.md`](../../config/server/README.md#bluemap-live-web-map).

## Grass or bare rock

When the dataset has a `greenness` layer (built by ukgeo-tools `make-greenness-tiles`), `RockCover` decides what covers each
land column: bare geology, turf (moss, green on its sides too) or ordinary grass. It uses how green the place is in
satellite data and how steep it really is, never the rock type. Sea cliffs turn to rock at a gentler slope than inland
ones. Without the layer the older rule applies: in-game steepness, with some rock types mostly kept under grass.
