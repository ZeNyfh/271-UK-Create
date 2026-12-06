# UKGeo P0.5 Baseline Benchmark & Measurement Boundary Report

**Date:** 2026-12-06  
**Code basis:** `main` at `d9cd855d64` (P0.1–P0.3 telemetry) + Commit 2 test harness (`BenchmarkWorkloads`, `ChunkParitySnapshot`, `BenchmarkFixtureTest`)  
**Audited runtime target:** Dedicated server (`zenvibelaptop`), MC 1.21.1, NeoForge 21.1.234, UKGeo 2.11.4, seed `-2497759359217841512`, preset `uk_geological_create` (`Y -128..639`, `sea_level_y=64`, `height_scale=0.27`, `lowland_extra_scale=0.045`, `lowland_ceiling_metres=120.0`, `highland_scale=0.3`, `highland_start_metres=120.0`, `highland_full_metres=750.0`, `highland_smoothing_radius=20`, `river_widen_radius=0`, `river_carve_depth=4`).

---

## 1. Benchmark Environment & Dataset Identity

| Field | Value |
|---|---|
| Host CPU | AMD Ryzen 7 3700X 8-Core / 16-Thread (dev workstation; live server Ryzen 7 5825U offline) |
| Host OS / RAM | Linux `7.0.0-44-generic` x86_64, 31 GiB RAM |
| JVM | OpenJDK Temurin `21.0.11+10-LTS` |
| UKGeo JVM flags | `-Dukgeo.asyncChunkPlanning=true -Dukgeo.useDedicatedPlanPool=true -Dukgeo.planThreads=6 -Dukgeo.enableRiverSearchIndex=true` |
| Synthetic bundle | `BenchmarkWorkloads.buildSyntheticFullStackDataset` (`512x512`, `tile_size=64`, `8x8` tiles, `4x4` packed `.r16rg`/`.u8rg` terrain/geology/ores/veg/biome_regions + loose `.u8`/`.r16`/`.u16`/`.u32` river/station tiles, BNG `E 240k..360k, N 140k..400k`) |
| Parity baseline | `mods/ukgeo/src/test/resources/synthetic_parity_baseline.txt` (16 frozen chunks, SHA-256 plan/biome/block/heightmap/fluid digests) |
| Local GB dataset | `tools/ukgeo-tools/uk_world_data_gb/manifest.json` SHA-256 `49ba66eb708055397a12d7462ea5adefa112b638ee9b2e01cf3b511441e631a4` — **used ONLY for non-river height/cave/woodland/coast pilot coordinate selection** (`height`, `ores`, `geology` sizes match server; loose river layers absent locally) |
| Live active dataset mirror | **Blocked** (`ssh zenyfh@zenvibelaptop` at `100.103.191.67:22` timed out; live loose river bundle could not be mirrored) |
| Live server / production world touched? | **No** |

---

## 2. Frozen P0.4 Workload Coordinates

### 2.1 Synthetic Full-Stack Suite (`SYNTHETIC_WORKLOAD`, 16 chunks)

| Label | Category | Chunk `(cx, cz)` | Coverage exercised |
|---|---|---|---|
| `river_core` | `water_river` | `(0, 2)` | Finite baked `river_distance`, station `water_y`, reach/station IDs |
| `river_radius_edge` | `water_river` | `(2, 2)` | 30-block runtime radius cutoff (`dist=48..60 -> 255`) |
| `river_sentinel_255` | `water_river` | `(0, -6)` | Sentinel `255` -> `RiverSearchIndex` fallback |
| `river_missing_width` | `water_river` | `(1, -6)` | Finite `river_distance` with `river_nearest_half_width = 0` |
| `river_missing_tile_fallback` | `water_river` | `(-2, -9)` | Missing `river_distance` tile -> fallback + equal-distance tie (`x=-24/-16`) |
| `lake_core` | `water_lake` | `(-8, 2)` | Large non-artifact `vegetation=10` lake component, lower-decile plane |
| `lake_edge` | `water_lake` | `(-6, 2)` | Rounded 4-block lake shore & `nearestLakeEdge` |
| `lake_artifact_corridor` | `water_lake` | `(0, 7)` | Small corridor freshwater patch rejected as river artifact |
| `coast_transition` | `water_coast` | `(10, -4)` | Coastal shelf slope + land-shore refinement |
| `offshore_ocean` | `water_coast` | `(12, -4)` | `nodata` height -> ocean floor slope + `coastal_ocean` biome |
| `mountain_peak` | `terrain_mountain` | `(-12, -12)` | `height >= 4200dm`, highland smoothing, `mountains` + `deep_dark` biomes |
| `woodland_edge` | `biome_woodland` | `(-4, 8)` | Mixed broadleaf/conifer/grassland (`WoodlandEdgeSoftener` 12-ring + 5-cell vote) |
| `woodland_pale_eryri` | `biome_woodland` | `(-10, -8)` | `VanillaBackportBiomeRegions` (`pale_garden`) woodland remap |
| `cave_heavy_sulfur` | `cave_sulfur` | `(2, -13)` | Tall rock (`hDm~1550`), `sulfur_caves`, `-127..96` 3D noise caves, aquifers, ores, cleanup |
| `tile_seam_west` | `seam` | `(3, 4)` | West of `x=64` tile boundary |
| `tile_seam_east` | `seam` | `(4, 4)` | East of `x=64` tile boundary |

### 2.2 Frozen GB Coordinates (`GB_WORKLOAD`, seed `-2497759359217841512`)

| Label | Category | Block `(x, z)` | Chunk `(cx, cz)` | Selection basis |
|---|---|---|---|---|
| `thames_river` | `water_river` | `(6442, 12373)` | `(402, 773)` | Audit fixed region |
| `prior_pregen` | `mixed` | `(-8000, 10700)` | `(-500, 668)` | Audit fixed region |
| `mountain_highland` | `terrain_mountain` | `(-13344, -34288)` | `(-834, -2143)` | Audit fixed region (`hDm=6780`, `veg=8`) |
| `lough_neagh_lake` | `water_lake` | `(-26254, -14832)` | `(-1641, -927)` | Audit fixed region (`veg=10`) |
| `spawn_mixed` | `mixed` | `(-26301, -14619)` | `(-1644, -914)` | Audit fixed region |
| `vale_of_glamorgan` | `cave_sulfur` | `(-11960, 12915)` | `(-748, 807)` | Audit fixed region |
| `north_sea_coast_edge` | `water_coast` | `(14528, 5000)` | `(908, 312)` | Height pilot coast transition (`h0=2dm -> h1=-32768`) |
| `north_sea_offshore` | `water_coast` | `(14544, 5000)` | `(909, 312)` | Height pilot offshore shelf (`-32768`) |
| `kent_woodland_edge` | `biome_woodland` | `(9816, 14032)` | `(613, 877)` | Vegetation pilot (`15/16` wood, `1/16` non-wood, score `30`) |
| `surrey_woodland_edge` | `biome_woodland` | `(4696, 8912)` | `(293, 557)` | Vegetation pilot (`15/16` wood, `1/16` non-wood, score `30`) |
| `cave_heavy_midlands_top` | `cave_heavy` | `(64, 0)` | `(4, 0)` | Cave pilot rank 1 (`24,185` candidates, `5,504` writes) |
| `cave_heavy_aquifer_top` | `cave_heavy` | `(32, 0)` | `(2, 0)` | Cave pilot rank 2 (`15,873` candidates, `5,495` writes, `2,115` aquifer demotions) |
| `cave_heavy_west_highlands` | `cave_heavy` | `(-18000, -35000)` | `(-1125, -2188)` | Cave pilot rank 4 (`13,425` candidates, `5,495` writes) |

---

## 3. Baseline Three-Repeat Measurements (Synthetic 16-Chunk Suite)

Command:
```bash
cd mods/ukgeo
JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon \
  --tests com.ukgeo.worldgen.BenchmarkFixtureTest.optionalBenchmarkRunner \
  -Dukgeo.asyncChunkPlanning=true -Dukgeo.useDedicatedPlanPool=true -Dukgeo.planThreads=6 \
  -Dukgeo.enableRiverSearchIndex=true -Dukgeo.runBenchmark=true -Dukgeo.detailedPerfMetrics=<true|false> --rerun-tasks
```

### 3.1 `detailedPerfMetrics=true` vs `detailedPerfMetrics=false` (Three Scored Repeats after Warmup)

| Mode & Scenario | Repeat 1 (c/s) | Repeat 2 (c/s) | Repeat 3 (c/s) | Median (c/s) | Median Total (ms) | Chunk p50 / p95 (ms) | Alloc / chunk (KiB) | GC count / ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `detailed=true` Cold rig (BIOMES+NOISE+CARVERS) | 36.87 | 38.23 | 40.37 | **38.23** | 418.48 | 18.03 / 57.85 | 24,287.3 | 6–8 / 6–10 |
| `detailed=false` Cold rig (BIOMES+NOISE+CARVERS) | 35.35 | 36.68 | 37.75 | **36.68** | 436.16 | 20.77 / 56.93 | 27,216.1 | 10–11 / 9–16 |
| `detailed=true` Warm cache (BIOMES+NOISE+CARVERS) | 39.63 | 41.35 | 40.71 | **40.71** | 393.02 | 16.61 / 51.20 | 25,615.0 | 6–7 / 5–9 |
| `detailed=false` Warm cache (BIOMES+NOISE+CARVERS) | 40.76 | 39.67 | 40.47 | **40.47** | 395.33 | 17.84 / 53.34 | 28,531.9 | 10 / 9–14 |
| `detailed=true` Concurrent 6w batch (NOISE+CARVERS) | 75.48 | 90.46 | 94.23 | **90.46** | 176.87 | 117.75 / 176.51 | 21,298.1 | 5–6 / 5–6 |
| `detailed=false` Concurrent 6w batch (NOISE+CARVERS) | 80.77 | 91.74 | 95.47 | **91.74** | 174.42 | 115.93 / 173.93 | 22,159.6 | 6–7 / 6–7 |

*Observation:* Detailed instrumentation overhead is within run-to-run variance (<2% in concurrent 6-worker batch, noise-bound in sequential runs).

### 3.2 Baseline Stage & Subphase Breakdown (`detailedPerfMetrics=true`, Warm Sequential Repeat 2)

| Stage / Subphase | Measured Value | Target Workstream |
|---|---:|---|
| `fillFromNoise` (16 chunks) | `avgFill=14.955ms`, `p50=6.397ms`, `p95=45.903ms`, `avgPlanQueue=0.080ms`, `avgPlan=13.192ms`, `avgApply=1.598ms` | P1, P5 |
| `riverIndex` (eager) | `req=16, built=16, nonEmpty=8, skipped=0, ms=7.207, maskProbes=200,704, samples=4,805` | P1.2 |
| `riverLookup` | `finiteHits=624, finiteMaskScans=624, finiteMaskProbes=238,880, fallbackCalls=217, sentinel255=217, fallbackIdxUsed=217` | P1.1, P1.2 |
| `lakeSearch` | `nearest=3,507, candidates=3,220,464, nearestContains=3,220,464, prunedBeforeContains=11,425, edgeSearches=333, edgeDryExits=0, edgeContains=597,069` | P1.3 |
| `shore` | `oceanProbes=490,560, oceanRefines=672, oceanEarlyOuts=0; landProbes=441,648, landRefines=360, landEarlyOuts=0` | P1.4 |
| `biomes` | `calls=49,152, totalMs=31.018, avgUs=0.63, smoothMs=7.490, softenCalls=5,800, softenProbes=342,640, softenMs=13.755` | P2 |
| `caves` (`applyNoiseCaves`) | `chunks=16, avgNoiseCave=4.113ms, gridNodes=9,984, noiseEvals=66,828, interpPos=662,316, candidates=151,888, selected=57,191, aquiferDemoteEdits=6,331, blocksWritten=57,209` | P3.5, P3.6, P3.7 |
| `caveCleanup` | `vein1Ms=26.685 (240 sec, 28 airSkip, 872,873 reads)`, `vein2Ms=28.310 (768 sec, 548 airSkip, 940,011 reads)`, `strayWaterMs=18.100 (3,145,728 pos, 2,942,681 reads, 17,224 rm)` | P3.4 |
| Concurrent 6w `avgPlanQueue` | `15.0–38.1ms` queue wait (`p95=37.2–73.5ms`), `avgPlan=18.0–31.9ms` (16 simultaneous submissions onto 6 `ukgeo-plan-*` workers) | P5 |

---

## 4. Measured vs Unmeasured Endpoints

- **Measured natively in headless JUnit harness:**
  - `UkGeoVegetationBiomeSource.getNoiseBiome` across all `3,072` quart-XYZ samples per chunk (`Y -128..639`).
  - `UkGeoChunkGenerator.fillFromNoise` (sync/async 6-worker `ThreadPoolExecutor`, `Plan` generation, `TileCache`, `PackedRegionTileReader` & loose reads, `ChunkTerrainPlanner.apply`).
  - `UkGeoChunkGenerator.applyCarvers(..., AIR)` (`applyNoiseCaves`, `stripFloatingCaveVeins` scans 1 & 2, `enforceWaterColumns`, `stripStrayCaveWaterAfterCarving`).
- **Not measured in headless JUnit harness (requires full dedicated server / client run):**
  - Vanilla delegate carvers (`caveDelegate` uses `WorldGenRegion` / `ServerLevel`).
  - `SURFACE` `WorldGenRegion` tick scheduling (`scheduleWaterTicks`, `scheduleChunkFluidBoundaryTicks`), `FEATURES` (`applyBiomeDecoration`), lighting, `ChunkStatus.FULL` promotion (`ChunkEvent.Load`), `PACKET_QUEUED` / `PACKET_SENT` (`ChunkWatchEvent`), server MSPT/TPS, and `clientAck` (observed `not_observed_server_side`).
  - Active production GB dataset loose river I/O & river-specific throughput (`Blocked` pending SSH access to `zenvibelaptop`).

---

## 5. Separate R1 Aircraft Measurement Plan

Because UKGeo generation throughput alone cannot diagnose Sable aircraft rubberbanding:

1. **Controlled Disposable World Setup:** Clone the exact active `uk_world_data` and modpack JARs (including Create `6.0.10`, Create: Aeronautics `1.3.2`, Sable `2.0.6`, NeoForge `21.1.234`, UKGeo) onto a disposable test server matching production `user_jvm_args.txt` (`-Xms8G -Xmx8G`, 6 planner workers, view distance `10`, simulation distance `8`).
2. **Controlled Flight Routes (seed `-2497759359217841512`, constant speed `50 blocks/s`, fixed altitude `Y=160`):**
   - **Route A (Cardinal):** `(-8000, 10700)` heading East for 5 minutes (15,000 blocks).
   - **Route B (Diagonal 45°):** `(-12000, 8000)` heading NE for 5 minutes.
3. **Five-Condition Isolation Matrix (3 repeats per condition where practical):**
   1. **Pre-generated route:** pregen corridor + view-distance buffer (`>= 12` chunks wide) to `FULL` before takeoff.
   2. **First-visit fresh route:** delete disposable world region files and fly the identical route over ungenerated terrain.
   3. **Synthetic chunk-demand trace (no aircraft):** replay identical ticket/request trajectory via server script/player teleporter without Sable physics entities.
   4. **Walking baseline:** walk/sprint (`~5.6 blocks/s`) over pre-generated and fresh chunks along a sub-segment.
   5. **Multi-aircraft concurrency:** 2, 3 (target), and 4 (stretch) simultaneous pilots on disjoint cardinal routes and overlapping shared corridors.
4. **Common Timeline Correlation:**
   - Server side: `/ukgeo perf reset`, sample `/ukgeo perf`, `/ukgeo perf lifecycle`, `/ukgeo perf detail` every 5–10s alongside Spark/JFR MSPT, `logs/gc.log`, and Sable server tick/UDP physics logs.
   - Client side: record client frame times, chunk render readiness timestamps, and visible aircraft snapback/correction timestamps (`F3` / client logger) synchronized via NTP/monotonic offset to server logs.
