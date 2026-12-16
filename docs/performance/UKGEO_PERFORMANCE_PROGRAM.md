# UKGeo Performance, Chunk Throughput & Aircraft Reliability Programme

> **Purpose:** This is the living implementation plan for improving UKGeo generation throughput and investigating aircraft rubberbanding. Cursor (or another coding agent) should use it as the work queue, implement the safe work in small increments, run the stated verification, commit completed increments to `main`, and update this document in the same commit. The document must distinguish what the AI has inspected or tested from what a human has actually run and approved.
>
> **Operating principle:** Preserve generated terrain and gameplay behaviour unless a task is explicitly designated as a separately approved world-generation change. Performance claims must come from repeatable measurements, not code intuition.

---

## 0. Living status board

**Last audit basis:** UKGeo performance audit supplied on 2026-12-06.  
**Audit source revision:** `6623d9191996bee7b89d8d4f28798d90fb731d4f` (`main` at the time of the audit).  
**Runtime examined by audit:** dedicated server, Minecraft 1.21.1, NeoForge 21.1.234, UKGeo 2.11.4.  
**Current programme state:** P0–P5 and WG1 as before, plus owner-authorised **WG2 vanilla 1.21.1 Caves & Cliffs** (`47fb8ef6b2`…`f34020e4f5` + `d2389191821d`) replacing the hand-written cheese/spaghetti approximation with registry-backed Overworld density + aquifers composed onto UKGeo heightmaps (default `noiseCaveMode=vanilla`, `-64..319` within world `-128..639`); synthetic warm/concurrent retain ≥90% of same-session `LEGACY` throughput after FastKernel + aquifer/interp opts, while GB tall-terrain warm remains below the 90% goal (~67% same-session on peak-heavy 13-chunk workload; 103.4% on 12-chunk coastal/estuary/highland mix) because vanilla cavities carve ~2× more blocks on mountain peaks — `LEGACY` remains selectable; plus owner-authorised **WG3.1 (`ec6b4e782b`)** unifying represented ocean (`NODATA`, `NEGATIVE_BATHY`, `dm == 0`) inside `CombinedWaterField` / `HeightTileWindow` to eliminate tidal river-mouth bank lips & sea-level steps and **WG3.2 (`70fd3ce039`)** aligning coastal cave/aquifer boundaries with deterministic world-coordinate surface lookup, inclusive `seaLevelY` aquifer parity, `d1 > 0` water-table preservation, and submerged seabed roof vs water-mouth guards, **WG3.3 (`2e5997bac3`)** keeping river channel bowls where reaches overlap represented ocean (river-only channel-edge EDT, no sills, no deeper open ocean), and **WG3.4 (`bf2ee8c018`)** natural variable-width shoreline beaches shared by chunk generation and LOD, plus **WG3.5 (`a619b44974`)** exact amortized land-distance for ocean-floor slope so NODATA micro-heights no longer form underwater towers/terraces (fair interleaved warm vs `ee46131961`: estuary `+10.5%`/`+20.2%`, synth `-3.8%`/`-0.1%`, GB `+14.2%`/`+2.1%`), **WG3.6 (`ce0fbcfd7f`)** dry-land seed classification (emerge-above-sea + neighbourhood/islet) plus ocean-channel floor/smoothing/mask consistency so sub-metre DEM speckles and reach-less river raster no longer fake coastline or sand-only channel beds, and **WG3.7 (`b652d9f362`)** treating river ∪ represented ocean as one floor body (no ocean-channel trench fingers into NODATA), plus **WG3.8 (`f5ab11a43a`)** unifying non-emergent DEM (dm≤0 / DryLandSeedPolicy failures) under the same effective dry-land predicate so river overlaps classify as `KIND_OCEAN` with ocean-floor `computeSurfaceY`, and **WG4 (`bc96678d8c`, `505ac03e56`)** replacing the nearest-land distance seabed with a real EMODnet bathymetry layer (`bathymetry/*.r16`, manifest v2) and blending river mouths into it, plus **WG4.1** restoring deep inland/lowland river beds over non-marine bathymetry (source-class gating, river priority over non-emergent DEM, channel-based estuary bowls); live-server GB river repacking (`P4.1`–`P4.2`), live flight readiness/backpressure (`P5.2`/`P5.4`), and `R1` remain `Blocked` offline; `P6`/`P7` remain `Deferred`.

### 0.1 Overall progress

| Workstream | Implementation | AI verification | Human verification | Commit / notes |
|---|---|---|---|---|
| P0 — Baseline instrumentation and reproducible benchmark | Implemented | Passing | Not tested | `d9cd855d64` (`perf(ukgeo): add generation queue and stage metrics`) + `c3327ca137` (`test(ukgeo): add reproducible chunk benchmark fixtures`); live-server GB loose-river run `Blocked` (SSH offline) |
| P1 — Exact water-planning fast paths | Implemented | Passing | Not tested | `20a8976de9` (P1.1), `5f62c39416` (P1.2), `26ea417e0d` (P1.3), `270b85062e` (P1.4), P1.5 deferred (`avgWater=0.68ms`); live GB loose-river parity `Blocked` offline |
| P2 — Biome X/Z reuse | Implemented | Passing | Not tested | `ac91a0f187` (`perf(ukgeo): reuse biome surface classification by column`); `biomes.totalMs` `-94.7%`, warm serial `90.21 -> 104.43 c/s` (`detailed=false`) |
| P3 — Cave and cleanup passes | Implemented | Passing | Not tested | `d9cd855d64` (P3.3), `dd0d9abd39` (P3.4), `134c51e485` (P3.5), `b6f7a72587` (P3.6–P3.7): `selectMs` `-70%`, 6w concurrent `403.58 c/s` (`463.48` peak, `1,112 KB/chunk` = `-94.6%` vs P0); GB cave pilot exact |
| P4 — Lossless data packaging and reader improvements | In progress (P4.4 Implemented; P4.1–P4.2 Blocked offline; P4.3 Deferred) | Passing (P4.4) | Not tested | `e63711a116` (`perf(ukgeo): deduplicate TileCache load race and cache packed region TOC`): cold packed sweep `39 -> 12 ms` (-69%), warm `10/7/6 -> 3 ms` (-50% to -70%); live repack `Blocked` offline |
| P5 — Queue, concurrency and travel-prefetch policy | In progress (P5.3 measured; P5.5 & P5.6 Implemented; P5.2/P5.4 live-server telemetry Blocked offline) | Passing (P5.3/P5.5/P5.6) | Not tested | `03c14cac2a` (`perf(ukgeo): add fair multi-player prefetch and FIFO plan eviction`): 2/4/6/8 worker sweep keeps default pool; fair UUID-sorted round-robin prefetch; FIFO plan eviction; live server telemetry `Blocked` offline |
| P6 — Conditional derived GIS fields | Deferred | Not run | Not tested | Only proceed when profiling justifies a specific field |
| P7 — Block-write experiments | Deferred | Not run | Not tested | Separate experiment; existing fast writer already handles initial terrain and ores |
| R1 — Aircraft rubberbanding diagnosis | Not started (Blocked offline) | Not run (`Blocked` offline) | Not tested | Must compare pre-generated and first-visit routes on live server/aircraft harness |
| WG1 — Authorised river bowl profiles & river/lake water union | Implemented | Passing | Not tested | `1a22c9acbc` + `99198ee9c6`: rounded bowl + S-curve banks (`BANK_CARVE_TALUS=0.5`), fixed pre-buffered `halfWidth`, chunk-amortised `(River ∪ Lake)` 2-pass EDT; 10/16 non-river/lake-rim parity chunks bit-identical, 6 river/lake-rim hashes refreshed; warm 6w serial `146.75 -> 201.03 c/s` (+37.0%), 6w concurrent `286.30 -> 440.07 c/s` (+53.7%) |
| WG2 — Authorised vanilla 1.21.1 Caves & Cliffs on UKGeo terrain | Implemented | Passing | Not tested | Commits `47fb8ef6b2`, `b0134392b0`, `c335f3dee7`, `f34020e4f5`, `d2389191821d`: selectable `vanilla|legacy|both|off`; FastKernel 0.0-ULP Overworld sampler; aquifers with waterbed/cliff guards; synthetic warm/concurrent ≥90% of `LEGACY` (pair2 `219.80/210.83` = 104%, `475.10/491.73` = 97%); GB warm ~67% / concurrent ~54–72% of `LEGACY` (documented shortfall; `LEGACY` retained); Human verification Not tested |
| WG3.1 — River/Ocean NODATA & negative-bathymetry mouth unification | Implemented | Passing | Not tested | `ec6b4e782b` (`fix(ukgeo): classify represented ocean in CombinedWaterField and unify river mouths (WG3.1)`): `HeightSampleState` (`NODATA`/`NEGATIVE_BATHY` vs `OUT_OF_BOUNDS`/`MISSING_REGION`/`EMPTY_TILE`/`CORRUPT`); `CombinedWaterField.KIND_OCEAN`; split Pass 4a/4b EDTs; ocean-mouth `seaLevelY` blend; 0/66,049 inland diff at `(-1895,-2623)`, all raised tidal river beds & false lips eliminated at `(2023,-5497)` and `(6252,12318)`; river-planning warm throughput `+5.4%` (`-0.5%` concurrent) |
| WG3.2 — Coastal cave & aquifer sea-level/seabed boundary alignment | Implemented | Passing | Not tested | `70fd3ce039` (`fix(ukgeo): unify coastal cave and aquifer boundaries with deterministic surface lookup (WG3.2)`): pure world-coordinate `aquiferPreliminarySurfaceY` + primitive caches (`0` chunk/tile seam mismatches); `globalWaterLevel = seaLevelY + 1` inclusive; vanilla `d1 > 0` water-table fix; `columnDryGuardY = max(seaLevelY, surfTop - 6)` + submerged ocean water-mouth pass-through keeping 6-block dry/lava seabed roof; 96.65–100.00% vanilla 1.21.1 aquifer agreement across 10 coastal fixtures; synthetic warm `+32.5%` / concurrent `+38.5%` |
| WG3.3 — River channel depth through ocean/NODATA overlaps | Implemented | Passing | Not tested | `2e5997bac3` (`fix(ukgeo): preserve river channel depth through ocean/NODATA overlaps (WG3.3)`): ocean-channel cells (represented ocean under a wet river reach) keep the river bowl; Pass 4c river-only channel-edge EDT; ramp into open ocean (no sills); over-ocean channel cells `<=2` deep within 12 blocks of land `86.9% -> 2.9%` at `(2023,-5497)` and `67.6% -> 6.4%` at `(6252,12318)`; inland control unchanged; worst measured throughput delta `-4.9%` (synthetic warm-concurrent) |
| WG3.4 — Natural variable-width beaches | Implemented | Passing | Not tested | `bf2ee8c018` (`feat(ukgeo): natural variable-width beaches (WG3.4)`): `ShoreBeach` shared chunk/LOD algorithm; body-specific widths (coast/estuary 3–8, large lake 3–7, pond 2–5, riverbank 2–6) from world-coordinate noise; cliffs/rocky/steep excluded; 14 fixtures (100% LOD agreement) + 5 real GB sites (`0` waterline grass columns); estuary cold `-2.9%` (n=100), all other workloads within `±3%` |
| WG3.5 — Exact ocean-floor land distance (no lattice misses) | Implemented | Passing | Not tested | `a619b44974` (`fix(ukgeo): exact ocean-floor land distance without lattice misses (WG3.5)`): lazy Felzenszwalb land EDT on `HeightTileWindow`; hybrid `nearestHeightSample` (EDT when window covers, Chebyshev shells for null-window tests, baseline stepped+box refine for water); formation cliffs≥12 at `(14547,3754)` `~1653→0`; fair interleaved warm vs `ee46131961` (`noiseCaveMode=off`, `/tmp/wg35_bench/r2`): estuary `+10.5%`/`+20.2%`, synth `-3.8%`/`-0.1%`, GB `+14.2%`/`+2.1%` (prior GB `-13.9%` was unfair cross-session noise) |
| WG3.6 — Dry-land seeds & ocean-channel floor/mask consistency | Implemented | Passing | Not tested | `ce0fbcfd7f` + `e9687405cf`: land EDT / `nearestHeightSample` seeds only dry land that emerges above sea (with 4-neighbour or ≥2-block islet rule); `RiverShape.oceanChannel` uses open-ocean seabed appearance and skips chunk river-bed smoothing; `isOceanChannelCell` / `mayCarryOceanChannel` accept reach-ID wet cells or exact positive river raster without painting huge widen radii |
| WG3.7 — River ∪ ocean as one floor body (no ocean-channel trenches) | Implemented | Passing | Not tested | `b652d9f362` (`fix(ukgeo): treat river∪ocean as one floor body (WG3.7)`): `KIND_OCEAN` columns always use open-ocean `waterFloorY` (no `oceanChannelShape` bed carve); Pass 4c still supports inland river bowls; removes chopped underwater river fingers into NODATA at estuary mouths e.g. `(14547,3754)` |
| WG3.8 — Unify non-emergent DEM river overlaps as ocean | Implemented | Passing | Not tested | `f5ab11a43a` (`fix(ukgeo): unify non-emergent DEM river overlaps as ocean (WG3.8)`): shared `isEffectiveDryLand` (= EDT/`isDryLandSeedSample`); Pass 1 classifies non-emergent before river → `KIND_OCEAN` (+ channel flag only); `computeSurfaceY` uses `waterFloorY` for non-emergent; zero DEM / dm=3 river overlaps no longer `KIND_RIVER` |
| WG4 — Real bathymetry and unified waterbody floor | Implemented | Passing | Not tested | `bc96678d8c` (preprocessing: `make-bathymetry-tiles`, EMODnet DTM 2024 + 100 HR DTMs, spatial LAT→ODN, `bathymetry/*.r16` + `bathymetry_source/*.u8` aligned to height tiles, manifest v2) + `505ac03e56` (runtime: `BathymetryLayer`; `waterFloorY` reads bathymetry first, legacy nearest-land/EDT search and 96-block margin bypassed when the layer is present; river mouths fade bed into seabed and water to sea level). Deployed with data layers; 5 Chunky sites regenerated. See §9k. |
| WG4.1 — Preserve lowland river beds with bathymetry | Implemented | Passing | Not tested | `a8914f0fdf` `fix(ukgeo): preserve lowland river beds with bathymetry`: `BathymetryLayer` reads `bathymetry_source`; only HR / DTM surveyed / DTM interpolated (and fallback below datum) are seabed; non-emergent DEM under an active river off marine seabed is `KIND_RIVER` with a DEM `originalSurfaceY`; ocean-channel bowls follow channel geometry instead of fading out 16 blocks from dry land; preprocessing stops copying low ground into seabed. Runtime-only (existing data); deployed + 5-site pregen 2026-12-09. See §9l. |
| WG4.2 — Unify ocean floors, component beaches, dithered river bowls | Implemented | Passing | Not tested | `537c5b1971`: `KIND_OCEAN` never carves `oceanMouthShape`; lake beaches from 4-connected component size (not 17×17 boxSum); pond/riverbank minWidth 0; dithered `smoothBowlDepth(x,z)`; river-bed smooth max 1 pass. See §9m. |
| P8 — Post-WG throughput reboot | Implemented (bar met) | Passing | Not tested | Baseline `a498be025b` `/tmp/wg_p8_bench/r1`. First win r8: synth +20.0% / estuary −2.5% / gb +17.9%. **P8.6** carverEnforce section skips + flood early-out + FastKernel `wy>=-40` botGrad=1 path: fair warm `/tmp/wg_p8_bench/r10` vs r1 synth `109.33→154.40` (**+41.2%**) / estuary `182.62→197.59` (**+8.2%**) / gb `90.37→90.24` (−0.1%); estuary `carverEnforceMs` ~128→~85. See §9o. |

### 0.2 Status vocabulary — do not collapse the verification columns

Use these exact values in the tables above and in each work item:

- **Implementation:** `Not started`, `In progress`, `Implemented`, `Blocked`, or `Deferred`.
- **AI verification:** `Not run`, `Passing`, `Failing`, or `Blocked`.
- **Human verification:** `Not tested`, `Passed`, `Failed`, or `Not applicable`.

Interpretation:

1. `Implemented` means code has been changed; it does **not** mean the change is correct or fast.
2. `AI verification: Passing` requires the agent to list the exact commands/tests/fixtures it ran and their results. A source-code review alone is not a passing test.
3. `Human verification: Passed` may only be set after the user or another human explicitly confirms the stated manual test. The coding agent must **never** infer, assume, or self-assign human approval.
4. Keep a work item `Implemented` / AI `Passing` / human `Not tested` until a person performs the manual check.
5. If a test cannot be run, report `Blocked` or `Not run`, explain why, and do not describe the item as verified.
6. `Not applicable` is only for a genuinely non-user-visible item, with a short explanation. It is not a way to skip a failed test.

### 0.3 Work-item record format

For every work item, maintain:

- Implementation, AI-verification and human-verification states.
- Files changed.
- Commit SHA(s), with one logical change per commit wherever practical.
- Exact automated commands and tests executed.
- Benchmark before/after numbers, workload, warm/cold state, machine, JVM and configuration.
- Parity evidence for output-preserving changes.
- Remaining risks, limitations and follow-up actions.
- A concise human test instruction, even when the item is expected to be AI-verifiable.

Do not write “verified” without saying **who/what** verified it, **how**, and against **which revision/data/configuration**.

---

## 1. Instructions to the coding agent

The following rules apply to every implementation session. They are part of the requirements, not optional suggestions.

### 1.1 You are authorised to commit to `main`

The repository owner has explicitly permitted iterative commits directly to `main` for this programme.

- Work on the repository's current `main` branch and make small, reviewable commits.
- Before starting, inspect `git status`, current branch, latest commit and remotes. Confirm the working tree is clean before changing files.
- If there are pre-existing uncommitted changes, do not overwrite, reset, discard, stash or otherwise manipulate them. Stop and report the exact conflict so the owner can decide what to do.
- Synchronise with the remote only through a safe fast-forward operation when the working tree is clean. Do not force-push, amend published commits, rewrite history, or use destructive reset/clean commands.
- Do not make a single enormous “performance improvements” commit. Prefer one commit per logically complete work item or closely related small group.
- Include tests and the updated programme status in the relevant implementation commit.
- Use descriptive commit messages, for example `perf(ukgeo): defer river index until fallback`.
- After each commit, record its full or unambiguous short SHA in this document and verify that the working tree is clean.
- If a work item reveals an unrelated bug, record it separately rather than silently expanding the scope.

### 1.2 Work autonomously, but keep the work bounded

- Start with P0 and P1. Do not jump to scheduler rewrites, new GIS layers, cave algorithm redesigns or bulk section writes before the required evidence exists.
- Implement output-preserving work without asking for approval for every small code change, provided it stays inside the requirements here and passes the stated checks.
- Keep each change independently reviewable and, where useful, behind a small configuration or diagnostic switch. Do not add permanent user-facing configuration options merely to make a temporary experiment easy.
- When a stage passes its AI checks, commit it, update this file and move to the next unblocked stage. Do not stop after every commit to ask permission.
- Do stop before any change that intentionally alters terrain geometry, biome assignments, cave shape, river widths/water levels, dataset geography, saved-world semantics, or gameplay behaviour. Propose the exact change and its visual consequences first; mark it `Deferred` pending explicit owner approval.
- If the evidence contradicts this audit, update the finding and plan rather than forcing the implementation to match the old report.

### 1.3 Required safety rules

- Never run a stress test, regeneration, Chunky job, benchmark or experimental JAR against the live production world/server. Use a disposable world and a read-only copy/reference of the exact active dataset.
- Never alter the live server configuration, live world, live dataset, or deployment as part of this coding programme.
- Never delete generated world data or pre-generated chunks.
- Never change terrain output to improve a benchmark while claiming an output-preserving optimisation.
- Never switch the manifest to the packed river copies currently identified in the audit. The sampled packed copies are not byte/value-equivalent to the active loose layers.
- Never enable the dormant cave-seal helper, alter cave thresholds, change lattice alignment, switch double arithmetic to float, or change scan ordering as a supposedly safe optimisation.
- Do not blindly increase worker count, prefetch reach, ticket caps, cache sizes or parallelism. Measure first.
- Do not add a dependency/mod as a substitute for measuring the existing bottleneck. Test candidate mods individually in a disposable copy of the exact modpack.
- Do not add high-volume per-block logging to scored runs. Use counters, sampled events, JFR and external traces.
- Do not claim aircraft rubberbanding is fixed solely because chunk-generation throughput increased.

### 1.4 Before each work item

1. Read this document from the beginning, including the latest status and change log.
2. Inspect current `main`, `git status`, relevant source, tests and build configuration.
3. Reconfirm that the files and method names in the audit still exist and have not materially changed.
4. Identify the smallest change that satisfies the work item.
5. Write down the expected output invariants and the tests that will prove them.
6. Record a baseline measurement before changing code if the work item is performance-related.
7. Implement, test, inspect the diff, update this document, then commit.

### 1.5 After each work item

1. Run all focused tests plus relevant existing regression tests.
2. Run the project build/check tasks that are practical in the current environment. Discover the actual Gradle task names rather than assuming them.
3. Inspect the final diff for unrelated edits, formatting churn, accidental data changes and changes to generated files.
4. For performance work, compare the same workload with the same seed, data bundle, server settings and machine. Include multiple repeats and distributions, not one best run.
5. Record output parity (or explicitly state why it is not yet available).
6. Update the status board and the work-item record in this document.
7. Commit code, tests and this document together.
8. Continue to the next eligible work item.

### 1.6 How to handle incomplete verification

If a test requires a running Minecraft client, a dedicated server, a real aircraft, a human visual inspection, or data not available in the local environment:

- Complete all available source-level and automated checks.
- Mark AI verification accurately; do not mark an unavailable test as passing.
- Leave human verification as `Not tested`.
- Add a clear manual test with exact setup, route/coordinates, expected observation and failure conditions.
- Continue with other independent output-preserving work where safe.

---

## 2. Audit baseline and system context

This section records the supplied 2026-12-06 audit. These values are **audit-reported evidence**, some of which comes from historical sessions. Reconfirm them when setting up the first reproducible baseline.

### 2.1 Runtime examined

| Item | Audit-reported value |
|---|---|
| Minecraft | 1.21.1 |
| NeoForge | 21.1.234 |
| UKGeo | 2.11.4 deployed JAR; audit said it matched the local built JAR by SHA-256 |
| Create | 6.0.10 |
| Create: Aeronautics | 1.3.2 |
| Sable | 2.0.6 |
| Dedicated host CPU | Ryzen 7 5825U, 8 physical cores / 16 threads |
| Storage | SATA SSD |
| Java heap | 8 GiB G1 heap |
| Planner workers | 6 dedicated workers |
| Nested planner parallelism | Off |
| Server view distance | 10 |
| Server simulation distance | 8 |
| UKGeo world settings | `ukgeo:heightmap`, `ukgeo:uk_high` |
| Build height | Y −128 through 639 |
| Sea level | 64 |
| Highland smoothing radius | 20 |
| River widen radius | 0 |
| River carve depth | 4 |
| World seed | `-2497759359217841512` |
| Dataset root | `uk_world_data` on the dedicated server; `data_root` blank in common config |

Do not assume the currently running server still has these exact values. Re-read the actual configuration and JAR hashes before a deployment recommendation.

### 2.2 Historical throughput and timing evidence

| Run / evidence | Audit-reported result | What it does and does not mean |
|---|---|---|
| Dedicated server Chunky run | 4,225 chunks in 124 seconds = **34.1 Chunky chunks/s** | Useful historical throughput reference; not equal to request-to-FULL or request-to-client-ready throughput |
| Slow-fill warnings in that run | 72 events; median queue wait **709 ms**, plan **46 ms**, apply **4.6 ms** | This is a slow-only sample, not the median of all chunks |
| Older eight-worker measurement | 29.1 Chunky/s sampled median; cumulative fill 94.6 ms, queue 46.2 ms, plan 40.5 ms, water 34.9 ms, ore 3.7 ms, apply 6.8 ms, noise caves 9.6 ms | Separate historical session; not a matched worker-count benchmark |
| Recent-ring p99 in older session | Fill 697 ms; queue 611 ms | p99 of that recent sample ring, not an all-time or FULL-status p99 |
| GC log | 505 pauses; about 2.9 ms median, 81 ms p95, 114 ms max | Not aligned to an aircraft flight trace |

**Important:** water planning was the largest specifically measured work bucket in the historical planner timing. The water timer did not include the eager river-index build or `finishWaterPlanning()`. Cave cleanup also includes passes outside the reported noise-cave timer. Do not compare these buckets as if they represent every cost in a complete chunk lifecycle.

### 2.3 Flight demand estimates

The audit estimates that a first-visit flight at 50 blocks/s and view distance 10 can demand approximately:

| Disjoint cold flights | FULL demand cardinal / 45° | NOISE frontier cardinal / 45° | Suggested FULL target with ~20% headroom cardinal / 45° |
|---|---:|---:|---:|
| 1 | 78 / 108 per second | 91 / 126 per second | 94 / 130 per second |
| 2 | 156 / 217 per second | 181 / 252 per second | 188 / 260 per second |
| 3 | 234 / 325 per second | 272 / 378 per second | 282 / 390 per second |
| 4 | 313 / 433 per second | 363 / 504 per second | 375 / 520 per second |

These are ticket/status-geometry estimates, not measured rates. Overlap, existing chunks, diagonals, client tracking, status dependencies, scheduling and prefetch all affect actual work. The old 34.1 Chunky/s figure is not a directly comparable metric. Treat these figures as workload hypotheses to instrument, not guaranteed demand.

### 2.4 Key architecture notes to preserve

- UKGeo builds a `ChunkTerrainPlanner` plan asynchronously, then applies planned terrain/water/ore work through Minecraft's generation lifecycle.
- The live configuration does not run the delegate's noise fill. Vanilla delegate carvers remain enabled; UKGeo deep carvers and delegated noise caves are off.
- The generation lifecycle includes BIOMES, NOISE planning/application, SURFACE, CARVERS, FEATURES, lighting, FULL promotion, saving and client delivery. Completion of `fillFromNoise` is not the same as a FULL chunk, and FULL is not the same as client-ready.
- Initial terrain (including river blocks) and ore placement already use the existing fast section writer when `FAST_SECTION_WRITES` is on.
- The planner uses an unbounded six-thread work queue in the audited configuration.
- `TravelChunkPrefetch` issues tickets capable of requesting FULL-level generation; it does not directly send chunks to clients or bypass the generation pipeline.
- `PackedRegionTileReader` uses partial positional `FileChannel` reads, not memory mapping. Do not reintroduce whole-region payload caching; the existing rationale cites humongous allocation/GC pauses.
- `TileCache` uses concurrent maps and in-flight future de-duplication with approximate unordered eviction, not LRU.
- `sampleMargin()` was verified as `max(max(16, 96), 20) + 0 + 4 = 100`, not a sum of the radii. The corresponding height window is 216×216 shorts (93,312 bytes).

---

## 3. Programme-wide correctness and performance requirements

These requirements apply to every stage.

### 3.1 Determinism and output parity

For work labelled **output-preserving**, the new implementation must produce the same observable generation result as the old implementation for pinned inputs. At minimum, compare as applicable:

- Block states and block positions.
- River water surfaces, river bed elevations, bank materials and river shapes.
- Lake coverage, lake planes, edge distances and water/shore blocks.
- Biome palette entries at all quart Y values.
- Cave mask, carved block positions, cave fluids and fluid boundary ticks.
- Ore placement and vein/filler cleanup results.
- Heightmaps, section non-air/fluid counts and other stage-visible chunk metadata.
- Chunk-edge behaviour and seams across tile/chunk/region boundaries.

Use the same seed, exact dataset bytes, configuration, mod versions and relevant generation stage. Use fresh disposable worlds where prior saved chunks could mask generation differences.

A hash comparison is useful for large fixtures, but preserve a diagnostic diff that reports the first differing positions and categories. Do not rely only on a single final chunk hash if an intermediate stage changes what a later stage can observe.

### 3.2 Performance measurement

For each performance claim, report:

- Hardware, OS, Java version/JVM flags, mod versions and dataset identity/hash.
- Seed, workload, chunk coordinates/route, duration and number of repeats.
- Process-cold vs process-warm decoded cache, and whether OS page cache was warm. Do not flush the live host's page cache.
- Number of chunks requested, number reaching each relevant status (especially NOISE and FULL), and number becoming client-ready where measurable.
- Mean, median, p95 and p99; throughput as completed chunks/second over a fixed interval.
- Planner queue wait separately from plan service and apply time.
- Water subphases, cave subphases, biome timing, SURFACE/CARVERS/FEATURES timing where practical.
- Worker utilisation and blocked time, queue depth and oldest queued age.
- Allocated bytes per chunk, GC pause distributions, heap occupancy and retained cache sizes.
- Disk read latency/bytes, decoded tile loads/waits/hits, and cache eviction counts.
- Server MSPT/TPS and aircraft corrections on a common timeline for flight tests.

Use at least three repeats for scored comparisons. For sustained flight and pre-generation tests, warm up before scoring and run a stable 10–15-minute window; long pre-generation tests may need 30–60 minutes. Report variance and outliers. Avoid relying on a single best run.

### 3.3 Performance success is not just lower per-chunk time

The main objective is sustainable **completed FULL chunks/s** under the required simultaneous workload, without an increasing queue backlog or severe tail latency. A faster planner that overloads a later stage is not an end-to-end win. A higher Chunky progress number that counts a different status is not proof that aircraft receive chunks earlier.

### 3.4 Compatibility

- Keep old dataset bundles readable unless a separately approved migration explicitly changes that contract.
- Optional derived fields must have metadata describing encoding, source fingerprint, algorithm/version, resolution, caps and fallback behaviour.
- Missing/invalid optional fields must take the established compatible runtime path, not silently return misleading zero values.
- Keep NeoForge-specific section and palette semantics. A vanilla class's apparent API behaviour is not proof of behaviour under the deployed NeoForge patch.
- Preserve asynchronous execution, generation accessors, retrogen behaviour and multi-world isolation.

---

## 4. P0 — Baseline instrumentation and reproducible benchmark

**Priority:** Mandatory foundation.  
**Dependencies:** None.  
**Audit estimate:** 8–14 engineering hours, excluding benchmark wall time.  
**Files likely involved:**

- `UkGeoChunkGenerator.java`
- `ChunkTerrainPlanner.java`
- `UkGeoVegetationBiomeSource.java`
- `TileCache.java`
- `TravelChunkPrefetch.java`
- `UkGeoCommands.java`
- A disposable benchmark harness/script under an appropriate `mods/ukgeo` test or scripts directory.

### P0 objective

Create trustworthy measurements that distinguish generation stages, queue saturation, FULL promotion and delivery. Preserve terrain output exactly. The existing `/ukgeo perf` summaries are useful but do not expose enough lifecycle detail to explain the flight problem.

### P0.1 Planner queue measurements

Add low-overhead counters/histograms for:

- Planner task submissions.
- Queue depth at submission and at sampling intervals.
- Oldest queued task age.
- Submit-to-worker-start wait time.
- Plan execution/service time.
- Apply handoff delay and apply time.
- Completed, failed, cancelled and retried tasks.
- Number of active planner workers and time spent blocked on tile/cache/lake waits where measurable.

Requirements:

- Use the real executor implementation and its supported queue metrics. Do not assume/cast to `ThreadPoolExecutor` without proving the executor type.
- Do not introduce a contended global atomic increment for every inner-loop operation if sampled/coarser counters will answer the question.
- Preserve the existing ring-buffer semantics and explain its sample window. Increase capacity only if measurement demonstrates that the current 256-sample ring loses relevant data.
- Make clear whether a counter represents requests, started tasks, completed tasks or status promotions.

### P0.2 Generation lifecycle and status timing

Instrument request-to-status transitions where accessible:

- Request/creation time.
- BIOMES completion.
- NOISE task queued, started and completed.
- SURFACE completion.
- CARVERS completion.
- FEATURES completion.
- FULL promotion.
- Chunk ready/handed to the packet pipeline.
- Client acknowledgement or client availability, if a reliable client-side harness can provide it.

Do not claim server-side FULL means client-ready. If an event cannot be observed safely from UKGeo, document the gap and use an external test harness/log rather than fabricating a metric.

### P0.3 Split relevant hot-path timing

Add separate, bounded timers/counters for:

- River-index build.
- Surface-grid construction and bathymetry.
- `computeSurfaceWaterShape` branches: effective lake, river, lake bank, coast/ocean and other fallback.
- `finishWaterPlanning()`.
- BIOME resolver work and woodland softener.
- Cave top detection, density-grid build, interpolation/candidate selection, cave writes, aquifer classification, vein cleanup scan 1, vein cleanup scan 2 and stray-water cleanup.
- Tile cache hit, loader invocation, in-flight waiter, physical read and decode time where practical.

Instrumentation must be optional or inexpensive enough that a comparison can establish its overhead. Include a way to run a scored benchmark with detailed subphase measurement disabled if the instrumentation materially distorts results.

### P0.4 Reproducible benchmark setup

Create or document a repeatable test harness using the audited seed:

`-2497759359217841512`

Use a disposable world and the exact active server data bundle or a cryptographically verified copy. The local repository data directory was not a faithful runtime mirror of the active live river payload; do not use it as a substitute without proving byte equality.

Initial fixed workload regions from the audit:

| Workload | Approximate coordinate / region | What it exercises |
|---|---|---|
| Thames river | `(6442, 12373)` | River planning and station data |
| Prior pregen area | `(-8000, 10700)` | Existing comparison area; reconfirm feature coverage |
| Mountain | `(-13344, -34288)` | Steep terrain and mountain river/bank behaviour |
| Lough Neagh | `(-26254, -14832)` | Lake coverage, edge and lake-plane work |
| Spawn / mixed | `(-26301, -14619)` | Mixed terrain/feature path |
| Vale of Glamorgan | `(-11960, 12915)` | Sulfur-specific and cave/vegetation cases |
| Coast/offshore | Select and freeze explicit positions | Ocean/land transitions and shore shaping |
| Woodland | Select and freeze explicit positions after a pilot | Woodland edge softening and biome reuse |
| Cave-heavy | Select and freeze explicit positions after a pilot | High cave candidate/cleanup workload |

For cave and woodland, conduct a pilot to rank candidate chunks by actual candidate/edit count or vegetation work, then freeze coordinate lists before scored runs. Do not pick new “interesting” chunks for every run.

### P0.5 Baseline deliverable

Produce a committed benchmark report containing:

- Exact source/JAR commit and SHA-256.
- Dataset manifest and relevant payload identity/hashes.
- Server configuration and JVM flags.
- Workload definitions and commands.
- At least three repeat results for the baseline workloads.
- Stage and queue distributions.
- A clear statement of which endpoints are measured and which are not.
- A separate aircraft measurement plan, even if no client-side automation is available yet.

**P0 acceptance criteria**

- [x] Metrics distinguish queue wait from plan service and apply time.
- [x] Metrics do not describe Chunky chunk counts as FULL throughput.
- [x] At least one fixed river, lake, mountain, woodland and cave workload can be repeated.
- [x] The exact data bundle used by the benchmark is recorded (synthetic full-stack bundle + local GB `uk_world_data_gb` for non-river pilot; active server loose-river bundle `Blocked` offline).
- [x] No benchmark was run against the live production world/server.
- [x] Baseline report includes distributions and three repeat measurements (`docs/performance/P0_BASELINE_REPORT.md`).
- [x] No generated output changes in the instrumented build (verified across `-Dukgeo.detailedPerfMetrics=true` and `false` against `mods/ukgeo/src/test/resources/synthetic_parity_baseline.txt`).

**P0 status record**

- Implementation: `Implemented` (P0.1–P0.5 instrumentation, repeatable synthetic/GB benchmark fixtures, frozen pilot coordinates, and baseline report complete; active-server loose-river mirror pending SSH reachability)
- AI verification: `Passing` (116 unit/integration/parity tests passing with `-Dukgeo.detailedPerfMetrics=true` and `false` and with production async/river-index JVM flags; 3-repeat P0.5 benchmark passes complete; active-server GB river benchmark `Blocked` offline)
- Human verification: `Not tested`
- Commit(s):
  - `d9cd855d64` (`perf(ukgeo): add generation queue and stage metrics`)
  - `c3327ca137` (`test(ukgeo): add reproducible chunk benchmark fixtures`)
- Files changed (Commit 1 + Commit 2):
  - Commit 1 (`d9cd855d64`): `ChunkLifecycleMetrics.java`, `TileIoMetrics.java`, `TileCache.java`, `PackedRegionTileReader.java`, `R16HeightTileLayer.java`, `R16IntTileLayer.java`, `U8OreTileLayer.java`, `U16TileLayer.java`, `U32TileLayer.java`, `LakeSurface.java`, `UkGeoVegetationBiomeSource.java`, `ChunkTerrainPlanner.java`, `UkGeoChunkGenerator.java`, `TravelChunkPrefetch.java`, `UkGeoMod.java`, `UkGeoCommands.java`, `PerfInstrumentationTest.java`.
  - `c3327ca137` (`test(ukgeo): add reproducible chunk benchmark fixtures`):
    - `mods/ukgeo/build.gradle` (forward `-Dukgeo.*` properties to Gradle `Test` JVMs)
    - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/BenchmarkWorkloads.java`
    - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/ChunkParitySnapshot.java`
    - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/BenchmarkFixtureTest.java`
    - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/PerfInstrumentationTest.java` (`TileIoMetrics.ENABLED` gating on LakeSurface lock-wait assertions)
    - `mods/ukgeo/src/test/resources/synthetic_parity_baseline.txt`
    - `docs/performance/P0_BASELINE_REPORT.md`
- Commands/tests/results:
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --rerun-tasks` -> `BUILD SUCCESSFUL` (116 tests passed)
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon -Dukgeo.detailedPerfMetrics=false --rerun-tasks` -> `BUILD SUCCESSFUL` (116 tests passed, parity digests identical to `synthetic_parity_baseline.txt`)
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --tests com.ukgeo.worldgen.BenchmarkFixtureTest -Dukgeo.asyncChunkPlanning=true -Dukgeo.useDedicatedPlanPool=true -Dukgeo.planThreads=6 -Dukgeo.enableRiverSearchIndex=true -Dukgeo.runBenchmark=true -Dukgeo.detailedPerfMetrics=<true|false> --rerun-tasks` -> `BUILD SUCCESSFUL`; warm synthetic median `40.71 c/s` (`true`) vs `40.47 c/s` (`false`), 6w concurrent fill median `90.46 c/s` (`true`) vs `91.74 c/s` (`false`)
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --tests com.ukgeo.worldgen.BenchmarkFixtureTest -Dukgeo.runGbPilot=true` -> ranked GB cave chunks on local height layer + audited seed (`(4,0)` `24,185` candidates, `(2,0)` `15,873` candidates / `2,115` aquifer demotions, `(-1125,-2188)` `13,425` candidates)
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew check --no-daemon` -> `BUILD SUCCESSFUL`
- Notes on scope & observability boundaries:
  - `/ukgeo perf` reports compact queue/executor metrics; `/ukgeo perf lifecycle` reports per-stage timings and `reqToFull`/`reqToPacketSent`/`prefetchToFull` (`clientAck=not_observed_server_side`); `/ukgeo perf detail` reports river/lake/shore/cave/vein-scan/biome/tile-IO/tile-cache breakdowns; `/ukgeo perf reset` resets counters.
  - Headless JUnit benchmark measures `BIOMES`, `NOISE` (`fillFromNoise`), and UKGeo `CARVERS` (`applyNoiseCaves`, vein scans, stray water) across all `Y -128..639`; vanilla delegate carvers, `WorldGenRegion` tick scheduling, `FEATURES`, lighting, `FULL` promotion, packet delivery, and Sable/client ACK require a live disposable dedicated server run.
  - Active server loose river dataset mirror from `zenvibelaptop` (`100.103.191.67`) is currently unreachable (SSH connection timed out); GB river benchmark runs are `Blocked` until a verified active-server copy is accessible.
- Benchmark report: `docs/performance/P0_BASELINE_REPORT.md`
- Human test: Run the documented fixed workloads on a disposable server with a verified copy of the active `uk_world_data`, confirm `/ukgeo perf`, `/ukgeo perf lifecycle`, `/ukgeo perf detail`, and `/ukgeo perf reset` match completed statuses, and review `docs/performance/P0_BASELINE_REPORT.md`.

---

## 5. P1 — Exact water-planning fast paths

**Priority:** Highest initial implementation priority after P0.  
**Dependencies:** P0 baseline (at least enough counters to prove the work is removed).  
**Audit estimate:** 10–18 engineering hours.  
**Likely files:**

- `UkGeoChunkGenerator.java`
- `ChunkTerrainPlanner.java`
- `RiverBankFit.java`
- `LakeSurface.java`
- Existing river/lake tests, including `RiverPlanningTest`, `RiverStationTileTest` and `LakeSurfaceTest` where present.

### P1 objective

Remove repeated spatial work that has no effect on the resulting plan. Preserve all current river/lake/coast geometry, fallback semantics, tie-breaking and output values.

### P1.1 Remove unused nearest-mask coordinate recovery on finite baked-distance hits

Audit finding:

- The finite `nearestRiver()` path can find a valid baked distance within the runtime corridor, read nearest width, then call `nearestRiverMaskCell()` to recover nearest mask X/Z.
- The returned `nearestX` / `nearestZ` values on `RiverDistance` were traced in the audit and reported to have no consumers in planning, classification or debug paths.

Implementation requirements:

1. Reconfirm the complete current call graph and all reads of the returned coordinate fields. Search the entire repository, not just the original call site.
2. Remove the nearest-mask coordinate scan only from the valid finite-distance fast path if the coordinates truly have no observable consumer.
3. Preserve `found()`, distance, width, sentinel handling, range handling and the existing fallback algorithm.
4. Preserve the fallback's distance score and tie order exactly.
5. Do not conflate “finite distance” with “complete data”: a finite distance with missing nearest-width data currently has a separately reported correctness concern. Do not silently reinterpret zero width in this task.
6. Add instrumentation for finite hits and the number of nearest-mask scans before/after.

Required tests:

- Finite distance in the centre of a valid river corridor.
- Finite distance near the edge of the 30-block runtime radius.
- Off-mask positions.
- Sentinel distance 255.
- Missing distance tile.
- Missing width tile.
- Out-of-coverage/no-data positions.
- Equal-distance/tie cases for fallback.
- Chunk/tile/region boundaries.

**Expected result:** exact same river distance/width/plan outputs for all pinned cases, with no coordinate-recovery scan on the finite path.

### P1.2 Build the large river index lazily

Audit finding:

- The active river index samples a 112×112 halo (12,544 mask positions) plus width/temporary records.
- It is built before the surface timer and can be built for chunks that never use its fallback path.
- The index is only used on the fallback path in the audited code.

Implementation requirements:

1. Trace all index consumers and confirm no hidden eager dependency.
2. Defer index construction until the first call genuinely enters the fallback path that needs it.
3. Build it at most once for the relevant planning context; preserve thread safety and lifetime boundaries.
4. Preserve scan bounds, ordering, width selection and tie-breaking exactly.
5. Avoid a synchronization design that causes multiple threads to build the same index or blocks unrelated planning unnecessarily.
6. Add counters for index requested, built, skipped, build time, mask probes and fallback caller/reason.
7. Preserve compatibility with incomplete/older bundles and missing tiles.

Required tests:

- A chunk with no river fallback must not build the index.
- A chunk that needs fallback must build it and return the same answer as the eager implementation.
- Concurrent requests must not corrupt or duplicate index construction beyond the explicitly accepted design.
- Missing-layer and out-of-range fallbacks must remain correct.

**Expected result:** zero index builds for chunks that do not need fallback; identical fallback outputs where it is needed.

### P1.3 Low-risk lake-search pruning

Audit findings:

- `nearestEffectiveLake()` scans disks up to radius 32, and can be invoked for neighbouring columns whose searches overlap.
- It can call `contains()` before rejecting a candidate that cannot beat the current best distance.
- `nearestLakeEdge()` scans up to 1,793 positions even when the centre is not in a lake; for a dry centre it can ultimately return edge distance zero.
- Cold lake component plane work can flood-fill/sort and serialize on a synchronized method.

Implementation requirements, in this order:

1. Prove the exact current candidate ordering and equal-distance tie policy.
2. Where a candidate's distance cannot improve the best result, reject it before calling expensive `contains()` only if equal-distance candidates cannot win by the original tie rule.
3. Return the existing exact dry-centre result immediately in `nearestLakeEdge()` if the current semantics guarantee zero for a dry centre. Confirm that the centre classification uses the exact same effective-lake rules.
4. Record per-caller scan counts, `contains()` calls, early exits and cold component-plane build/wait time.
5. Only after the simple exact changes, consider a chunk-local coverage window. The audit suggested an 80×80 halo as a candidate; calculate the exact needed dimensions from all consumers rather than hardcoding a guessed radius.
6. Do not eagerly compute raw terrain fallback Y when a valid plane already supplies the required value.

Do not change lake ownership, source detection, rounded 4-block shore cells, component flood-fill, lower-decile plane calculation or equal-distance order in this task.

### P1.4 Exact ocean/land shore short-circuits

Audit findings:

- Ocean coarse probes can be 441 per column at radius 96/step 8, with up to 289 refinement probes on a hit.
- Land coarse probes can be 49 per column at radius 16/step 4, with up to 81 refinement probes on a hit.
- On the deployed shore formula, when `rawY - sea >= 40`, the land-shore operation is identity.

Implementation requirements:

1. Confirm the exact active formula and any configuration dependencies.
2. Add the exact no-op height short-circuit only where the original operation is mathematically identity.
3. Add a cheap exact “no opposite class in the relevant halo” check only if it can prove no search result exists; do not use a probabilistic/undersized sample.
4. Keep raw, despiked and already-shaped height paths distinct; do not feed shaped values into an operation that historically uses raw terrain.
5. Preserve phase, coarse probe positions and refinement order for actual shoreline hits.
6. Count probes and early-outs separately for ocean and land paths.

### P1.5 Water cache/window follow-up — conditional

The audited shared `WaterShapeCache` stores boxed keys/values for samples, distances, shapes and slopes. Top-level shapes/slopes are often queried once per core coordinate; surface-grid construction and cold lake-plane source callbacks do not share all of this cache. Nested column parallelism currently gives each column a separate cache, losing cross-column reuse.

Do not build a large cache by default. After P1.1–P1.4, use P0 counters and JFR to identify repeated keys or overlapping reads. If justified:

- Prefer a small chunk-local primitive window for the river mask/width/order and a separate bounded raw-height/coverage memo.
- Bound the memory by a known halo and primitive arrays.
- Preserve the same tile and fallback semantics.
- Avoid per-column isolated caches if they destroy useful cross-column reuse.
- Measure memory, CPU and hit rate before retaining the change.

### P1 acceptance criteria

- [x] The finite river-distance fast path no longer does an unused nearest-mask coordinate scan.
- [x] The river index is not constructed for chunks that never enter a fallback that requires it.
- [x] Fallback still works for sentinel, missing and out-of-range data.
- [x] Lake and shore early-outs are proven exact and preserve tie/order behaviour.
- [x] Existing river/lake regression tests pass.
- [x] New boundary/missing-layer tests pass.
- [ ] Pinned old/new plan comparisons are identical for river, lake, ocean and mixed cases (passing 100% on frozen 16-chunk synthetic full-stack baseline and all unit suites; active-server GB loose-river suite `Blocked` offline).
- [x] Water subphase counters show the intended probes/searches have been removed (`finiteMaskScans/Probes -> 0`, `riverIndex -87.5%`, `lakeSearch.nearestContains -99.90%`, `shore.landProbes -89.5%`, `shore.oceanProbes -> 0` on offshore ocean).
- [x] Three-repeat benchmarks show the effect without regressing other workloads (all P1.1–P1.4 3-repeat synthetic runs recorded below; `avgWater` cut from `~12 ms` to `0.68 ms`, P1.5 evaluated and deferred because water planning is no longer a hotspot).

**P1 status record**

- Implementation: `Implemented` (P1.1–P1.4 complete; P1.5 `WaterShapeCache` follow-up evaluated and `Deferred` because `avgWater` dropped to `0.68 ms` warm serial / `0.91 ms` concurrent while biomes = `44 ms` and cave cleanup = `75 ms`)
- AI verification: `Passing` across all unit/concurrency/boundary/brute-force/threshold/parity suites and 3-repeat synthetic benchmarks (`-Dukgeo.detailedPerfMetrics=true` & `false`, `./gradlew check --no-daemon`); live-server GB loose-river benchmark `Blocked` offline
- Human verification: `Not tested`
- Commit(s):
  - `20a8976de9` (`perf(ukgeo): skip unused nearest river coordinate scan`) — P1.1
  - `5f62c39416` (`perf(ukgeo): build river fallback index lazily`) — P1.2
  - `26ea417e0d` (`perf(ukgeo): prune exact lake searches`) — P1.3
  - `270b85062e` (`perf(ukgeo): short-circuit no-op shore and ocean slope searches`) — P1.4
- Files changed (P1.1–P1.4):
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/UkGeoChunkGenerator.java` (P1.1, P1.2 `LazyRiverSearchIndex`, P1.3 `ChunkLakeWindow`, ascending disk offsets, dry-center `nearestLakeEdge`, lazy `rawSurfaceY`, per-caller stats, P1.4 `SHORE_TALUS_MAX_HEIGHT` early identity & `HeightTileWindow` ocean/land short-circuits)
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/HeightTileWindow.java` (P1.4 lazy `containsAnyLand()`, `mayHaveWaterInDisk(x, z, radius, border)` box scan, `coversBox(...)`)
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/ChunkTerrainPlanner.java` (P1.2, P1.3 `ChunkLakeWindow` sized to exact `max(RIVER_LAKE_BLEND_RADIUS, LAKE_BANK_BLEND_RADIUS, LAKE_EDGE_SEARCH_RADIUS)` halo)
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/LakeSurface.java` (P1.3 package-private `ShoreCell` and `blockCell` accessor)
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/ChunkLifecycleMetrics.java` (P1.3 `mouthCalls`, `bankCalls`, `coarseSkipped`)
  - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/WaterPlanningFastPathTest.java` (P1.1–P1.4 synthetic parity, lazy river index, brute-force lake/edge, inland/offshore ocean/cliff threshold parity & probe tests)
  - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/PerfInstrumentationTest.java` (P1.2)
- Commands/tests/results (P1.1):
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --tests com.ukgeo.worldgen.WaterPlanningFastPathTest --tests com.ukgeo.worldgen.BenchmarkFixtureTest --tests com.ukgeo.worldgen.RiverPlanningTest --tests com.ukgeo.worldgen.RiverStationTileTest --rerun-tasks` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --tests com.ukgeo.worldgen.BenchmarkFixtureTest -Dukgeo.asyncChunkPlanning=true -Dukgeo.useDedicatedPlanPool=true -Dukgeo.planThreads=6 -Dukgeo.enableRiverSearchIndex=true -Dukgeo.runBenchmark=true -Dukgeo.detailedPerfMetrics=<true|false> --rerun-tasks` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew check --no-daemon` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon -Dukgeo.detailedPerfMetrics=false --rerun-tasks` -> `BUILD SUCCESSFUL`
- Output parity report:
  - Full-stack SHA-256 parity digests across all 16 `SYNTHETIC_WORKLOAD` chunks (blocks, heightmaps, `ColumnPlan`s, ores, 3,072 quart biomes, boundary fluids) remain 100% identical to `mods/ukgeo/src/test/resources/synthetic_parity_baseline.txt`.
  - Direct unit tests in `WaterPlanningFastPathTest` verify finite center hits, 30-block radius cutoff, off-mask hits, sentinel `255` fallback, missing distance tile, missing `riverNearestHalfWidthLayer` (null manifest entry vs missing `.u8` tile preserving zero width), out-of-coverage queries, equal-distance score and `(dz, dx)` scan-order ties across direct and indexed paths, and chunk/tile/packed-`.u8rg`-region seams.
- Before/after results (P1.1 synthetic 16-chunk suite, Ryzen 7 3700X, Temurin 21.0.11, async 6w + `enableRiverSearchIndex=true`):
  - Counters removed (`detailedPerf=true`): `finiteMaskScans` `624 -> 0`, `finiteMaskProbes` `238,880 -> 0` (100% eliminated).
  - `detailedPerf=true`:
    - Cold throughput: `36.87, 38.23, 40.37` (median `38.23` c/s) -> `41.34, 42.31, 41.75` (median `41.75` c/s, +9.2%)
    - Warm throughput: `39.63, 41.35, 40.71` (median `40.71` c/s) -> `41.87, 42.89, 42.35` (median `42.35` c/s, +4.0%), `avgWater` `12.66 -> 11.44 ms` (cold) / `11.60 ms` (warm)
    - Concurrent 6w batch: `75.48, 90.46, 94.23` (median `90.46` c/s) -> `82.61, 95.87, 96.29` (median `95.87` c/s, +6.0%)
  - `detailedPerf=false`:
    - Cold throughput: `35.35, 36.68, 37.75` (median `36.68` c/s) -> `42.78, 41.86, 42.83` (median `42.78` c/s, +16.6%)
    - Warm throughput: `40.76, 39.67, 40.47` (median `40.47` c/s) -> `44.10, 44.04, 44.20` (median `44.10` c/s, +9.0%)
    - Concurrent 6w batch: `80.77, 91.74, 95.47` (median `91.74` c/s) -> `79.99, 96.33, 100.49` (median `96.33` c/s, +5.0%)
- P1.2 synthetic 3-repeat results (Ryzen 7 3700X, Temurin 21.0.11, async 6w + `enableRiverSearchIndex=true`):
  - Counters removed (`detailedPerf=true`): `riverIndex` `req 16 -> 2`, `built 16 -> 2`, `skipped 0 -> 14` (-87.5%), `maskProbes` `200,704 -> 25,088` (-87.5%), `samples` `4,805 -> 673`, warm alloc/chunk `25,223 -> 24,781 KB` (-442 KB/chunk).
  - `detailedPerf=true`: Cold median `41.75 -> 42.55` c/s (best `42.99`), Warm median `42.35 -> 43.81` c/s (best `44.44`), Concurrent 6w median `95.87 -> 97.39` c/s (best `102.82`).
  - `detailedPerf=false`: Cold median `42.78 -> 43.58` c/s (best `43.86`), Warm median `44.10 -> 45.01` c/s (best `45.61`), Concurrent 6w median `96.33 -> 98.26` c/s (best `99.48`).
  - Parity: 100% identical to `synthetic_parity_baseline.txt`; P1.2 lazy non-fallback skip, eager vs lazy equivalence, 8-thread concurrency single-build (`assertSame`), and missing-layer / out-of-coverage tests pass.
- P1.3 synthetic 3-repeat results (Ryzen 7 3700X, Temurin 21.0.11, async 6w + `enableRiverSearchIndex=true`):
  - Counters removed (`detailedPerf=true`): `lakeSearch.nearestContains` `3,220,464 -> 3,339` (-99.90%), `edgeContains` `597,069 -> 429,164` (-28.1%; 0 on dry centers), `avgWater` `11.58 -> 0.67 ms` warm serial (`17.40 -> 1.01 ms` concurrent), `avgPlan` `12.08 -> 1.17 ms` warm serial, warm alloc/chunk `24,781 -> 7,482 KB` (-69.8%), concurrent alloc/chunk `20,466 -> 3,166 KB` (-84.5%), GC `5-7` -> `0-1` pauses.
  - `detailedPerf=true`: Cold median `42.55 -> 75.30` c/s (best `77.18`), Warm median `43.81 -> 84.99` c/s (best `86.18`), Concurrent 6w median `97.39 -> 140.05` c/s (best `142.81`).
  - `detailedPerf=false`: Cold median `43.58 -> 81.35` c/s (best `81.87`), Warm median `45.01 -> 76.72` c/s (best `84.00`), Concurrent 6w median `98.26 -> 140.18` c/s (best `140.50`).
  - Parity: 100% identical to `synthetic_parity_baseline.txt`; P1.3 brute-force multi-lake + rounded-shore + NODATA-hole tests match 256/256 columns identically.
- P1.4 synthetic 3-repeat results (Ryzen 7 3700X, Temurin 21.0.11, async 6w + `enableRiverSearchIndex=true`):
  - Counters removed (`detailedPerf=true`): `shore.landProbes` `441,648 -> 46,512` (-89.5%), `landEarlyOuts` `0 -> 8,064` (14 of 16 chunks skipped shore scans completely), `landMs` `~1.7 -> 0.60 ms`; in `WaterPlanningFastPathTest` offshore ocean (`x=[256..271]`, zero land in `±100` window) cuts `oceanSlopeProbes` to `0` (`oceanSlopeEarlyOuts=256`).
  - `detailedPerf=true`: Cold median `69.25` c/s (best `72.77`), Warm median `73.82` c/s (best `76.83`), Concurrent 6w median `135.45` c/s (best `138.12`).
  - `detailedPerf=false`: Cold median `82.41` c/s (best `83.05`), Warm median `90.21` c/s (best `90.36`, +17.6% over P1.3 `76.72` c/s; `avgWater=0.682 ms`, `avgSurface=0.137 ms`), Concurrent 6w median `139.43` c/s (best `142.45`).
  - Parity & verification: `./gradlew check --no-daemon` and `./gradlew test --no-daemon -Dukgeo.detailedPerfMetrics=false --rerun-tasks` both `BUILD SUCCESSFUL`; 100% identical to `synthetic_parity_baseline.txt`; inland, offshore ocean, coastal transition, and `sea+38` vs `sea+40` tests match `heightWindow==null` exactly.
- P1.5 evaluation note: After P1.4, `avgWater` is `0.682 ms` warm serial (`0.909 ms` concurrent) out of `~3.13 ms` fill, whereas biome classification takes `44.05 ms` and cave cleanup scans take `~75 ms` per 16 chunks. Per Section 5 (P1.5), adding a complex `WaterShapeCache` replacement is `Deferred` until fresh profiling re-identifies a water hotspot.
- Human test: Regenerate the pinned river, lake and coastal fixtures in a disposable world; inspect water surfaces, bank transitions and chunk/tile seams.

---

## 6. P2 — Reuse X/Z-only biome classification

**Priority:** High; implement after or alongside P1 if the work is cleanly separable.  
**Dependencies:** P0 instrumentation; no requirement to replace Minecraft's biome population pipeline.  
**Audit estimate:** 6–12 engineering hours.  
**Likely files:**

- `UkGeoVegetationBiomeSource.java`
- `WoodlandEdgeSoftener.java`
- Optionally `geo/UkGeoReference.java` if a coordinate helper is genuinely hot and the change remains bounded.

### P2 objective

Avoid recomputing the same horizontal terrain/vegetation/river/woodland classification for every quart-Y sample while preserving the existing Y-dependent underground biome precedence and engine lifecycle.

### P2.1 Facts established by the audit

- A typical new chunk has 48 vertical sections in the audited world, each containing a 4×4×4 biome palette.
- `createBiomes()` / `fillBiomesFromNoise()` consequently performs 3,072 resolver calls for a chunk.
- Only 16 distinct quart X/Z columns are involved; each is sampled at 192 quart-Y positions.
- Most of the classification — height, BNG coordinate mapping, river membership, mountain class, vegetation voting, forest expansion, woodland edge and geographic remaps — depends only on X/Z.
- Underground precedence still depends on Y. The underground noise itself is 2D, but only 44 of the 192 Y samples per quart column can pass the current underground eligibility gate at the audited cutoff.
- `smoothedBiomeClass()` can sample five cells and allocate a 256-entry vote array.
- `WoodlandEdgeSoftener` can visit 624 positions across 12 rings at 4-block intervals.

The theoretical all-woodland bound was 1.92 million neighbour-sample calls without reuse versus 9,984 with one X/Z classification per quart column. This is a worst-case model, not a measured typical-world saving.

### P2.2 Cache design requirements

1. Trace the full `getNoiseBiome()` path and extract the smallest pure X/Z-only result that can safely be reused.
2. Keep Y-dependent underground checks and precedence outside the surface-classification cache. Preserve exactly when the underground branch is evaluated and its tie/threshold behaviour.
3. Prefer a bounded per-chunk resolver-scope or worker-local cache with at least the 16 distinct quart X/Z entries needed by the vanilla loop. The section loop interleaves vertical samples, so a one-entry “last column” cache is insufficient.
4. Key or scope the cache so it cannot leak between biome-source instances, datasets, worlds or different settings.
5. Preserve async execution and thread safety. Do not assume all calls occur on one thread unless proved for all supported paths.
6. Preserve retrogen accessors and arbitrary external biome-source callers. Do not replace or override `createBiomes()` in the first implementation.
7. Ensure cache misses are correct if query order is random, repeated, concurrent or non-monotonic.
8. Bound retained memory and avoid global caches requiring complex invalidation.

### P2.3 Optimise the five-sample class vote only if parity is exact

The current vote tie behaviour reported by the audit is important:

- The centre's class is preferred on a tie.
- Otherwise the lowest class ID that strictly beats the centre is selected.

If replacing the per-call 256-entry vote array with a small primitive structure or another allocation-free method:

- Preserve counts and exact tie order.
- Handle every valid class ID, including reserved/unknown IDs.
- Add tests for all tie patterns and boundaries.
- Do not change the smoothing neighbourhood or weights as part of this optimisation.

### P2.4 Tests

Compare the new and old resolver for every quart-Y sample in pinned fixtures covering:

- Woodland and woodland edge.
- Ocean and coast.
- Mountains/highlands.
- River corridors and river-adjacent terrain.
- Sulfur regions.
- Underground-eligible Y and non-eligible Y.
- Build-height boundaries and retrogen paths where supported.

Also test:

- Randomised X/Y/Z query order.
- Repeated queries.
- Concurrent calls.
- Multiple biome-source instances/datasets.
- A cache capacity smaller than the entire world but large enough for the chunk resolver's working set.

### P2 acceptance criteria

- [x] Surface X/Z classification is calculated no more than once per cache key/scope (`xzMiss=256`, `xzHit=48,896` across 16×3,072 calls; verified in `VegetationBiomeCacheTest`).
- [x] Underground precedence and all Y-dependent checks remain unchanged (`deepDark` -> `sulfurCaves` -> `lushCaves` -> `dripstoneCaves` evaluated per Y with exact boundaries; `NODATA` ocean short-circuits all Y).
- [x] No `createBiomes()` lifecycle override is introduced in the first patch.
- [x] Every pinned quart-Y biome value is identical to the prior implementation (all 49,152 synthetic quart-Y positions + `synthetic_parity_baseline.txt` + all 59,049 class-vote combinations match 100%).
- [x] Random-order and concurrent tests pass (`p24RandomOrderRepeatedEvictionAndConcurrentQueriesMatchUncachedAndIsolateInstances`).
- [x] Allocation and biome-stage timing are measured before/after (3-repeat synthetic runs with `-Dukgeo.detailedPerfMetrics=true` & `false`).
- [x] The cache remains bounded and isolated across worlds/data sources (fixed 4,096-slot `64×64` quart `AtomicReferenceArray` per `UkGeoVegetationBiomeSource` instance; cross-instance & slot-eviction tests pass).

**P2 status record**

- Implementation: `Implemented`
- AI verification: `Passing` (all unit, parity, exhaustive vote-tie, random-order/eviction, 8-thread concurrent, cross-instance isolation, `./gradlew check`, `-Dukgeo.detailedPerfMetrics=false`, and 3-repeat synthetic benchmarks pass; active-server GB biome run `Blocked` offline)
- Human verification: `Not tested`
- Commit(s):
  - `ac91a0f187` (`perf(ukgeo): reuse biome surface classification by column`)
- Files changed:
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/UkGeoVegetationBiomeSource.java` (per-instance bounded 4,096-slot `64×64` quart `AtomicReferenceArray<ColumnXzCacheEntry>`, lazy `surfaceBiome` resolve on first non-underground hit, X/Z-cached `caveNoise` eligibility flags, zero-alloc exact `voteSmoothedClass`, `xzHit`/`xzMiss` telemetry, package-private `getNoiseBiomeUncached` parity oracle)
  - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/VegetationBiomeCacheTest.java` (exhaustive 5-sample vote tie parity, 49,152-quart oracle parity across 16 synthetic chunks, shuffled Y/X/Z + modulo-64 slot eviction + 8-thread concurrency + isolated multi-instance dataset test)
- Commands/tests/results:
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --tests com.ukgeo.worldgen.VegetationBiomeCacheTest --tests com.ukgeo.worldgen.WoodlandEdgeSoftenerTest --tests com.ukgeo.worldgen.VanillaBackportBiomeRegionsTest --tests com.ukgeo.worldgen.PerfInstrumentationTest --tests com.ukgeo.worldgen.BenchmarkFixtureTest -Dukgeo.asyncChunkPlanning=true -Dukgeo.useDedicatedPlanPool=true -Dukgeo.planThreads=6 -Dukgeo.enableRiverSearchIndex=true -Dukgeo.runBenchmark=true -Dukgeo.testShowStdout=true -Dukgeo.detailedPerfMetrics=<true|false> --rerun-tasks` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew check --no-daemon` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon -Dukgeo.detailedPerfMetrics=false --rerun-tasks` -> `BUILD SUCCESSFUL`
- Biome parity report:
  - Full-stack 3,072-quart biome digests across all 16 `SYNTHETIC_WORKLOAD` chunks match `mods/ukgeo/src/test/resources/synthetic_parity_baseline.txt` 100%.
  - `VegetationBiomeCacheTest` matches `getNoiseBiomeUncached` across all 49,152 synthetic quart coordinates (woodland edge, Eryri pale garden / dappled forest, river corridors, mountain >=4200 dm + `deepDark`, `NODATA` ocean, sulfur/lush/dripstone underground cutoffs) and matches `legacyVoteSmoothedClass` across every valid 5-sample tie/boundary combination (`47,241` + boundary checks).
- Before/after results (P2 synthetic 16-chunk suite vs P1.4 `270b85062e`, Ryzen 7 3700X, Temurin 21.0.11, async 6w):
  - Biome counters (`detailedPerf=true`, warm serial repeat 3): `biomes.totalMs` `44.052 -> 2.351 ms` (-94.7%, `avgUs` `0.90 -> 0.05 us`), `softenCalls` `5,800 -> 32` (-99.45%), `softenProbes` `342,640 -> 1,824` (-99.47%), `softenMs` `20.936 -> 0.176 ms` (-99.16%), `smoothMs` `10.463 -> 0.037 ms` (-99.65%), `bngMs` `1.462 -> 0.016 ms` (-98.9%), `xzHit=48,896`, `xzMiss=256` (99.48% hit rate).
  - Allocation/chunk: `cold-rig` `7,810.4 -> 3,648.2 KB` (-53.3%), `warm-cache` (`detailed=false`) `7,469.8 -> 3,306.1 KB` (-55.7%), `warm-cache` (`detailed=true`) `9,721.6 -> 3,306.8 KB` (-66.0%).
  - `detailedPerf=true`: Cold median `69.25 -> 88.73` c/s (+28.1%, best `90.70`), Warm serial median `73.82 -> 102.64` c/s (+39.0%, best `102.98`), Concurrent 6w median `135.45 -> 135.90` c/s (best `140.13`; concurrent batch skips BIOMES loop).
  - `detailedPerf=false`: Cold median `82.41 -> 92.11` c/s (+11.8%, best `94.55`), Warm serial median `90.21 -> 104.43` c/s (+15.8%, best `107.25`), Concurrent 6w median `139.43 -> 138.03` c/s (best `140.79`).
- Human test: Generate the pinned woodland, coast, mountain, river and sulfur fixtures and inspect biome transitions, including caves/underground layers.

---

## 7. P3 — Cave generation and cleanup efficiency

**Priority:** High, after P0; output-preserving reductions first.  
**Dependencies:** P0 subphase metrics; P2/P1 can proceed independently.  
**Audit estimate:** 14–26 engineering hours.  
**Likely files:**

- `UkGeoChunkGenerator.java`
- `ChunkTerrainPlanner.java`
- Cave-focused tests/fixtures.

### P3 objective

Reduce unnecessary block reads, repeated noise work, allocations and cleanup scans without changing the cave mask, candidate ordering, writes, water behaviour or heightmaps.

### P3.1 Active cave settings to re-read

Audit-reported active defaults:

| Setting | Audit-reported value |
|---|---:|
| Cave density grid X/Z and Y cell size | 6, 6 |
| Minimum Y after bottom margin clamp | −127 |
| Maximum Y | 96 inclusive |
| Vertical span | 224 levels |
| Main histogram target | 5,500 |
| Smoothing edit budget | 384 |
| Smoothing passes | 1 |
| Recorded cave edit-buffer entries | 5,884 |
| Roof thickness | 8 |
| Roof rejection density | below 0.38 |
| Histogram bins | 256 |
| Density maximum | 1.0 |
| Cheese threshold | 0.48 |
| Spaghetti threshold | 0.085 |
| Noodle threshold | 0.043 |
| Cheese/spaghetti early-outs | 0.22 / 0.12 |
| Near-surface opening threshold | 0.72 |
| Aquifer ceiling | 24 |
| Lava threshold | −120 |
| Aquifer demotion maximum | 12 passes |
| Optional cave seal | configured on, but audited helper has no caller |
| Fluid boundary tick cap | 2,048 |

Re-read actual configuration and deployed bytecode before relying on these values. Do not hardcode these values as replacements for configurable settings.

### P3.2 Work-volume baseline

Audit estimates:

- Density grid: 4×39×4 = 624 grid nodes per invocation, currently built even when all columns later skip.
- Depending on early-outs, a node takes about 3, 5, 8 or 9 `valueNoise3` calls. The theoretical maximum cited was 5,616 value-noise evaluations / 44,928 corner hashes, before separate fluid noise.
- Interpolation visits up to 57,344 positions. Each interpolation reads eight grid values, performs three smoothsteps and seven lerps.
- A second scan revisits the eligible positions to select candidates.
- Histogram threshold selection scans at most 255 bins; this is likely cheap relative to the volume scans.
- The cave edit buffer caps recorded writes, but the histogram threshold is probabilistic and is not an exact 5,500 selected-cell cap. Selected-but-unrecorded cells can still affect the mask/neighbour behaviour. Preserve this distinction.
- `stripFloatingCaveVeins()` has one scan inside the cave timer and another scan from −128 through 639 outside it.
- The post-carving stray-water cleanup can visit 196,608 positions when a plan exists. This pass is outside the reported noise-cave timing.
- The separate pre-carver boundary-fluid pass is in SURFACE and is also outside the cave timer.

A flat Y=80 model in the audit produced 131,072 initial reads in top detection and the two vein scans alone, before candidate/neighbor checks and water cleanup. This is an operation-count model, not a measured average.

### P3.3 Add per-pass instrumentation before tuning

Record timing and counts separately for:

- Solid-top detection.
- Density-grid construction and noise-call count (or sampled/equivalent counter if exact per-call counting is too expensive).
- Interpolation positions and eligible columns.
- Candidate count and histogram work.
- Smoothing candidate visits and edits.
- Aquifer classification and demotion passes.
- Cave block writes.
- Vein scan one and scan two: section count examined, positions visited, block reads, predicate matches and blocks removed.
- Pre-carver fluid boundary scan.
- Post-carver stray-water cleanup: positions visited, block reads and writes.

Do not report a total “cave time” that hides cleanup outside the timer. Keep detailed counters cheap and optionally sampled.

### P3.4 Conservative section-palette rejection

Highest-return cleanup candidate from the audit.

1. Inspect the deployed NeoForge `LevelChunkSection.maybeHas` semantics and the relevant palette implementation.
2. For each cleanup pass, identify a predicate that is safe to use for a conservative section-level rejection.
3. If the section palette proves that no block state can match the cleanup predicate, skip the whole section. If it cannot prove absence, execute the existing scan unchanged.
4. Apply first to both vein-cleanup scans, then stray-water cleanup and pre-carver fluid-boundary scans where equivalent palette checks exist.
5. Cache expensive ore/tag/state strip decisions per block state or block identity within a bounded generation context, if profiling shows the predicate is material.
6. Preserve the original scan order (including Y/Z/X order), neighbour iteration order, and pass order. The current two vein scans can have cascading effects; one unordered pass is not equivalent.
7. Be careful with modded mineral blocks, tags, surface/subsurface filler and any special cases. Do not assume prospective ore placements enumerate every state the strip predicate accepts.

Tests must include ordinary stone sections, all-air sections, sections containing one candidate ore/filler, vanilla/modded mineral states, wet sections, and chunk/section boundaries.

### P3.5 Density-grid and interpolation reductions

Apply only mathematically exact transformations first:

- Precompute axis indices, interpolation coordinates and smoothstep weights when their input is unchanged.
- Reuse per-column partial values where the same terms are used repeatedly.
- Retain `double` precision and the existing arithmetic/lerp order.
- Consider a candidate bitset/list to avoid the second full scan of empty/non-candidate bins, but preserve original traversal order and the distinction between selected and recorded candidates.
- Skip the grid only when no column can interpolate at all.
- For partially eligible chunks, sample only grid nodes reachable by the eligible interpolation cells, with careful shared-node handling.
- Skip a cell only with a conservative bound proving that it cannot produce a candidate. Do not add speculative noise bounds.
- Do not treat a solid section as an early-out: caves carve solid rock. Only empty/non-replaceable sections can prune a stage when the decisions are provably unaffected.

Never change the 6-block chunk-local lattice to a global lattice in this task. The audit found that the local grid begins at X/Z 0,6,12,18 and the adjacent chunk starts at 16; aligning globally would change the sampled noise points and cave seams.

### P3.6 Aquifer regional term and exact cutoffs

The audited regional aquifer term repeats three value-noise octaves for every fluid classification even though it depends only on X/Z.

- Hoist/cache the regional X/Z term once per relevant column/scope.
- Derive exact early paths from current configured aquifer bounds, not hard-coded defaults.
- Preserve local noise, clamping, demotion order and all fluid classification boundaries.
- The audit noted that with active default clamping to −112…24, provisional fluid is water at/below −112 and cannot be water above 24; the custom cave lava branch after the −120 check is therefore unreachable with those defaults. Do not use that as a universal assumption for other configurations.
- Preserve delegate lava/fluids and other configuration modes.

### P3.7 Scratch memory and temporary objects

The audit estimated approximately 142 KiB of core arrays per cave invocation before object headers, with smoothing adding around 57.5 KiB.

- Profile with JFR before assuming short-lived arrays/wrappers allocate on the heap; HotSpot may scalar-replace some.
- Reuse per-worker scratch only with explicit reset/clearing on normal and exceptional paths.
- Put a strict retained-size/capacity limit on reusable buffers so one unusually large task does not permanently inflate every worker's heap.
- Replace per-call six-direction arrays with shared immutable offsets or equivalent inline checks if semantics remain unchanged.
- Avoid global shared mutable scratch.

### P3.8 Explicitly forbidden as “safe” cave optimisations

Do not include these in an output-preserving commit:

- Switching density storage or arithmetic from double to float.
- Forward differences or changed arithmetic order that changes rounding.
- Changing grid cell size or global lattice alignment.
- Changing noise thresholds, early-outs or roof treatment.
- Replacing the current fluid demotion order with flood fill.
- Enabling the dormant cave seal helper.
- Changing smoothing pass count/order or aquifer demotion order.
- Replacing the top-detection predicate with a different heightmap or surface estimate without proving exact equivalence.

Such changes require a separate proposal, regenerated fixtures, visual review and explicit owner approval.

### P3 acceptance criteria

- [x] Cave subphase metrics expose work currently outside the old cave timer (`vein1`, `vein2`, `vanillaCarver`, `carverEnforce`, `strayWater`, `fluidBoundary` + section skip counters).
- [x] Section palette checks are conservative and cannot skip a potentially matching section (verified NeoForge `LevelChunkSection.maybeHas(Predicate<BlockState>)` across `SingleValuePalette`, `LinearPalette`, `HashMapPalette`, `GlobalPalette`).
- [x] Both vein-cleanup pass order and neighbour order are preserved (including multi-section upward cascades across section boundaries).
- [x] Candidate selection and recorded-edit semantics are unchanged (verified for P3.4 & P3.5; `selected=57,191`, `recorded=57,191`, `blocksWritten=57,209`).
- [x] Aquifer and cave-fluid results match for all active and tested alternate configuration boundaries (verified for fluid boundary, stray water, and active + 4 alternate `(lavaLevel, aquiferMaxY, enableLava)` configs in `CaveGridAndAquiferTest`).
- [x] Cave mask, final block states, fluids, ticks and heightmaps match pinned output (verified for P3.4 across `SYNTHETIC_WORKLOAD` and `CaveCleanupPaletteTest`).
- [x] No cave thresholds, precision, cell size or lattice alignment changed.
- [x] Allocation/GC and pass-specific timings are measured before/after (3-repeat synthetic runs for P3.4 with `-Dukgeo.detailedPerfMetrics=true` & `false`).

**P3 status record**

- Implementation: `Implemented` (P3.3–P3.7 complete)
- AI verification: `Passing` (`CaveGridAndAquiferTest`, `CaveCleanupPaletteTest`, `PerfInstrumentationTest`, `BenchmarkFixtureTest` parity & 3-repeat benchmarks with `-Dukgeo.detailedPerfMetrics=true` & `false`, read-only GB cave pilot `optionalGbPilotScan`, `./gradlew check --no-daemon`)
- Human verification: `Not tested`
- Commit(s):
  - `d9cd855d64` (P3.3 cave/cleanup stage & subphase metrics)
  - `dd0d9abd39` (`perf(ukgeo): skip irrelevant cave cleanup sections`) — P3.4
  - `134c51e485` (`perf(ukgeo): reduce cave interpolation and selection scans`) — P3.5
  - `b6f7a72587` (`perf(ukgeo): cache cave aquifer regional term and neighbor offsets`) — P3.6 + P3.7
- Files changed (P3.4):
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/UkGeoChunkGenerator.java` (conservative `maybeHas` section skipping for `stripFloatingCaveVeins` and `collectFluidBoundaryTicks`, 1-slot `lastFalseBlock` + `IdentityHashMap<Block, Boolean>` strip cache, shared `CAVE_CARDINAL_OFFSETS`, section-direct `getBlockState` reads, package-private unpruned test oracles)
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/ChunkTerrainPlanner.java` (conservative `maybeHas(Blocks.WATER)` section skipping + section-direct reads in `stripStrayCaveWaterAfterCarving`, `stripStrayCaveWaterUnprunedForTest` oracle)
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/ChunkLifecycleMetrics.java` (`palSkip`, `straySec/skip`, `fbSec/skip` telemetry counters)
  - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/CaveCleanupPaletteTest.java` (ordinary stone, all-air, buried ores/fillers, exposed chunk/section border veins, multi-section 16-block vertical cascades, dry/river/ocean stray water, fluid boundary ordering & tick-cap parity tests)
- Commands/tests/results (P3.4):
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --tests com.ukgeo.worldgen.CaveCleanupPaletteTest --tests com.ukgeo.worldgen.PerfInstrumentationTest --tests com.ukgeo.worldgen.BenchmarkFixtureTest -Dukgeo.asyncChunkPlanning=true -Dukgeo.useDedicatedPlanPool=true -Dukgeo.planThreads=6 -Dukgeo.enableRiverSearchIndex=true -Dukgeo.runBenchmark=true -Dukgeo.testShowStdout=true -Dukgeo.detailedPerfMetrics=<true|false> --rerun-tasks` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew check --no-daemon --rerun-tasks` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon -Dukgeo.detailedPerfMetrics=false --rerun-tasks` -> `BUILD SUCCESSFUL`
- Cave parity report (P3.4):
  - Full-stack SHA-256 digests across all 16 `SYNTHETIC_WORKLOAD` chunks (blocks, heightmaps, fluids, ores, biomes) remain 100% identical to `mods/ukgeo/src/test/resources/synthetic_parity_baseline.txt`.
  - `CaveCleanupPaletteTest` asserts bit-for-bit chunk equality against `stripFloatingCaveVeinsUnprunedForTest` and `stripStrayCaveWaterUnprunedForTest` and exact `(localZ, localX, y)` ordering & cap truncation equality against `collectFluidBoundaryTicksUnprunedForTest`.
- Before/after results (P3.4 synthetic 16-chunk suite vs P2 `ac91a0f187`, Ryzen 7 3700X, Temurin 21.0.11, async 6w):
  - Cave cleanup counters (`detailedPerf=true`, warm serial repeat 2 vs P2): `vein1Sec=240/airSkip=28/palSkip=152` (75.0% skipped), `vein1Reads` `917,504 -> 257,193` (-72.0%), `vein1Ms` `~12 -> 2.33 ms`; `vein2Sec=768/airSkip=548/palSkip=158` (91.9% skipped), `vein2Reads` `3,145,728 -> 292,843` (-90.7%), `vein2Ms` `~30+ -> 2.53 ms`; `straySec=768/skip=721` (93.9% skipped), `strayReads` `3,145,728 -> 157,929` (-95.0%), `strayWaterMs` `~10 -> 1.51 ms`.
  - `detailedPerf=true`: Cold median `88.73 -> 91.26` c/s (best `94.66`), Warm serial median `102.64 -> 115.46` c/s (+12.5%, best `120.67`), Concurrent 6w median `135.90 -> 240.42` c/s (+76.9%, best `241.90`).
  - `detailedPerf=false`: Cold median `92.11 -> 91.14` c/s (best `110.74`), Warm serial median `104.43 -> 160.16` c/s (+53.4%, best `164.10`), Concurrent 6w median `138.03 -> 286.24` c/s (+107.4%, best `288.48`, alloc `3,162 KB/chunk`, 0–1 GC).
- P3.5 changes (`UkGeoChunkGenerator.java`, `CaveGridAndAquiferTest.java`):
  - Pruned `noiseCaveSolidTops` with conservative `LevelChunkSection.maybeHas(isSolidTopBlockState)` and section-direct reads (`noiseCaveSolidTopsUnprunedForTest` oracle), skipped grid/interp/select/smooth/flood/demote/write when `eligibleColumnCount == 0` (preserving `stripFloatingCaveVeins`), hoisted `(tx, tz)` per column and `(x00, x10, x01, x11)` X-lerps per `(column, gy0)` slab + `NOISE_CAVE_TY_LUT` with exact IEEE-754 `X -> Y -> Z` lerp order, and replaced Pass 2's full 662k rescan + `densityBins` allocation with compact `candidateIndices`/`candidateBins` and section-direct `isNoiseCarverReplaceable` reads.
  - Before/after P3.5 synthetic 16-chunk suite vs P3.4 `dd0d9abd39`: `solidTopsMs` `1.26 -> 0.35 ms` (-71.8%), `gridNodes` `9,984 -> 8,736` (`noiseEvals` `66,828 -> 58,863` on 2 ocean chunks), `interpMs` `10.96 -> 4.63–4.94 ms` (-56%); `detailedPerf=true` Cold median `91.26 -> 124.74` c/s, Warm serial `115.46 -> 164.99` c/s, 6w concurrent `240.42 -> 361.67` c/s; `detailedPerf=false` Cold median `91.14 -> 149.52` c/s (+64.1%), Warm serial `160.16 -> 191.78` c/s (+19.7%, best `202.18`), 6w concurrent `286.24 -> 371.11` c/s (+29.7%, best `387.69`). Bit-for-bit `Double.doubleToRawLongBits` interpolation parity, solid-top parity, and 100% SHA-256 baseline parity pass.
- P3.6–P3.7 changes (`UkGeoChunkGenerator.java`, `CaveGridAndAquiferTest.java`):
  - Hoisted `fbm2` aquifer regional term once per `(localX, localZ)` column across Pass 2 + smoothing (`regionalAquifer[256]`), added exact configured bounds (`y <= floorLimit` -> `CAVE_TYPE_WATER`, `y > ceilingLimit || floorLimit > ceilingLimit` skips `fbm2` + `local` noise), replaced all remaining per-call `new int[][]` 6-neighbor arrays with `CAVE_CARDINAL_OFFSETS`, eliminated integer divide/mod in cave index decoding, used direct `LevelChunkSection` reads in neighbor checks, and added bounded per-worker `ThreadLocal<NoiseCaveScratch>` with retained-size caps (`65,536` cells / `8,192` edits / `4,096` grid).
  - Before/after P3.6–P3.7 synthetic 16-chunk suite vs P3.5 `134c51e485`: `selectMs` `10.12 -> 2.86–3.04 ms` (-70%), `aquiferDemoteMs` `4.48 -> 1.77–2.01 ms` (-57%), alloc/chunk `cold-rig` `3,712 -> 1,818 KB` (-51.0%), `warm-cache` `3,370 -> 1,272–1,461 KB` (-57% to -62%, 0 GC), 6w concurrent `3,235 -> 1,112 KB/chunk` (-65.6%, `0` GC on peak); `detailedPerf=false` 6w concurrent median `371.11 -> 403.58 c/s` (best `463.48 c/s` — `5.05×` P0 baseline `91.74 c/s`), warm serial repeat 3 `188.86 c/s`.
  - GB Cave Pilot (`optionalGbPilotScan`, read-only `tools/ukgeo-tools/uk_world_data_gb`): 36 candidate chunks ran in `2.014s`, matching P0 `candidates`/`edits`/`wrote`/`aquiferDemote` counts to the exact single block (`chunk (4,0)`: `24,185` cand / `5,504` writes; `chunk (2,0)`: `15,873` cand / `5,495` writes / `2,115` demotions). All 5 default/alternate aquifer configs in `CaveGridAndAquiferTest` match `plannedNoiseCaveFluidUnprunedForTest`, and 100% SHA-256 digests match `synthetic_parity_baseline.txt`.
- Human test: Inspect fixed cave-heavy, mountain, wet and ore-rich chunks in a disposable world; compare cave openings, aquifers, exposed ores and chunk seams.

---

## 8. P4 — Dataset transport, river-data integrity and tile readers

**Priority:** Separate data-engineering workstream. Lossless transport can proceed after a verified copy of the active data is available. Geometry repair requires separate approval.  
**Dependencies:** Exact active dataset copy and manifest/payload inventory.  
**Audit estimate:** 10–20 engineering hours for the initial lossless packaging/reader stage; does not include a full geography correction or large new derived fields.  
**Likely files:**

- `tools/ukgeo-tools/src/ukgeo/tiles.py`
- `tools/ukgeo-tools/src/ukgeo/manifest.py`
- `tools/ukgeo-tools/src/ukgeo/rivers.py`
- `tools/ukgeo-tools/src/ukgeo/river_stations.py`
- `TileManifest.java`
- `PackedRegionTileReader.java`
- `TileCache.java`
- Typed layer readers.

### P4 objective

Reduce storage and cold I/O where evidence supports it, while preserving the exact active data values and the old bundle compatibility path. Separately document and propose correction of known river-layer inconsistencies.

### P4.1 Reconfirm the data mismatch before touching files

Audit findings:

- Live server manifest and local repo bundle manifest had the same SHA-256 prefix/full reported identity, but payloads were not identical.
- Live active footprint was about 30.88 GiB logical / 30.89 GiB allocated; local repository bundle about 21.99 GiB logical / 22.23 GiB allocated, with previews/pregen artefacts not identical to live root.
- The full raster is 68,462×100,000 blocks, padded to 68,608×100,352; tiles are 512×512 (134×196). EPSG:27700 coverage approximately E −220,000…670,000 m and N 0…1,300,000 m, roughly 13 m per Minecraft block horizontally.
- Height, geology and other layers have packed representations, but key live river layers are selected loose by the per-layer manifest storage settings.
- `TileManifest.LayerStorage` defaults to `tiles` unless the individual layer declares otherwise. The top-level `tile_storage` entry does not override the per-river defaults in the audited implementation.

Before implementation:

1. Reconfirm the current server manifest and data root from a read-only copy or read-only access.
2. Generate a per-layer/per-tile inventory including path, size, hash, dtype, default/no-data values and presence.
3. Verify whether the local working dataset is equivalent. A matching manifest hash is not enough.
4. Do not copy, move, rewrite or clean the live server bundle.

### P4.2 Lossless packing of active river layers

Audit reported that sampled zlib level-6 trials on 16 active loose tiles per water layer compressed roughly:

- Distance: 8.9% of raw bytes.
- Reach IDs: 0.6%.
- Water Y: 1.8%.

The audit extrapolated rough sizes of 177 MiB, 46 MiB and 72 MiB for distance, reach IDs and water Y versus about 13.45 GiB combined loose. These are sample-based storage estimates, **not measured runtime speedups or guaranteed final sizes**.

Requirements:

1. Pack the **exact live loose bytes/decoded values**, not the differing existing packed copies.
2. Verify every decoded tile against its source values, including edge tiles, sparse/default tiles, no-data sentinels, endian rules and compression metadata.
3. Verify tile/region indexing and partial-edge dimensions.
4. Ensure the runtime reader selects the new representation only when the per-layer manifest entry explicitly declares it.
5. Preserve old loose/legacy bundles and fallback behaviour.
6. Test concurrent loads, missing tiles, corrupt headers/payloads, compressed/uncompressed entries and cross-region lookup.
7. Benchmark actual read/parse/decode latency and cache hit behaviour; storage shrink by itself is not proof of throughput improvement.
8. Do not activate the new data in the live server as part of this coding change.

### P4.3 River-width and distance consistency — separate geography issue

Audit findings from samples:

- 1,997 of 7,858 reach tile coordinates had no loose nearest-width tile.
- In an 80-tile stratified sample, 63,848 sampled valid station positions in the missing-width stratum had positive widths in the existing packed copy but zero as returned through the active loose path.
- In a separate 64-live-distance-tile random sample, loose tiles reached finite code 64 while matching packed payloads reached only 48; about 9.1% of sampled cells differed.
- In six route windows and a sample of 80 live loose reach tiles, no valid sampled station positions had sentinel distance or exceeded radius 30. This is a sample, not a global fallback-rate measurement.

Requirements:

1. Create a distinct data-integrity report with full coverage counts and clear separation of full inventory vs stratified/random sample results.
2. Identify the authoritative source/bake step for nearest-width and distance values.
3. Determine whether missing loose tiles are intentional default-zero regions or accidental omissions; do not assume.
4. Explain how the current missing-width behaviour affects actual runtime outputs and where it is reachable.
5. Propose a versioned corrected bundle with origin/source/config fingerprints and migration/compatibility rules.
6. Compare old/new river surfaces, widths, beds, banks and seams in known regions.
7. **Do not fix the width coverage, substitute packed distance/width layers, or switch the manifest in a performance commit.** This would change generated geography and needs explicit owner approval.

### P4.4 Reader and cache optimisations — only with profile evidence

Audit findings:

- Packed reader uses partial positional `FileChannel` reads, not mmap.
- A packed miss can format a path, test existence, open a channel, read/validate header and TOC entry, read payload and allocate decompression/output buffers.
- Tile misses may briefly hold both byte and typed primitive data.
- Missing entries materialise default arrays.
- `TileCache` deduplicates same-key in-flight loads but has approximate unordered eviction. Waiters can block on a future; miss counts currently may include waiters and do not distinguish physical disk reads.
- A race may allow a new loader flight after another flight has populated the cache and removed its in-flight future; a recheck after winning the slot could avoid a redundant load.
- Height cache at 192 I16 tiles can retain approximately 96 MiB; reach cache at 192 U32 tiles can retain approximately 192 MiB, before other overhead.

Potential improvements, in evidence order:

1. Separate cache hit, loader started, physical read, decode, in-flight wait and eviction metrics.
2. Recheck decoded cache after acquiring the right to start a new in-flight load, if the current race is confirmed by concurrency tests.
3. Share read-only default arrays by dtype/default value if callers never mutate them; prove immutability at all call sites.
4. Consider caching parsed packed-region metadata (reported raw size about 796 bytes per 8×8 region) if packed cold misses show material repeated header/TOC work. Key by bundle identity and path; preserve validation.
5. Consider a per-reader/per-window recent-tile handle to avoid repeated coordinate object/optional construction only if JFR shows it matters.
6. Keep cache capacities bounded and account for concurrent worker retention.
7. Do not pin a cache's worth of decoded tiles in thread-local state.
8. Do not restore whole-region payload caching; do not introduce mmap as an assumption-based change.
9. Do not retain open channels unless open/stat time remains material after simpler improvements and descriptor/eviction/close semantics are tested.

### P4 acceptance criteria

- [ ] Active bundle identity and every source/target data file are recorded (`Blocked` offline: `zenvibelaptop` SSH timed out; live loose river layers unavailable locally).
- [ ] Lossless repack decodes to values identical to the active loose source across all tiles (`Blocked` offline: cannot mirror active server loose river layers; local `.u8rg` river copies are NOT substituted).
- [x] Runtime old-bundle compatibility remains intact.
- [x] Per-layer storage selection is explicit and tested.
- [x] No non-equivalent existing packed river values are substituted.
- [x] Reader/cache changes pass concurrent, corruption, missing-data and boundary tests (`TileCacheAndReaderTest`, `PackedRegionTileReaderTest`).
- [x] Memory footprint and cold/warm I/O are measured (P4.4 packed-region benchmark + `BenchmarkFixtureTest`).
- [x] River-width/distance geography correction remains a separate proposal until approved (`P4.3` kept `Deferred`).

**P4 status record**

- Implementation: `In progress` (P4.4 reader/cache optimisations `Implemented`; P4.1–P4.2 dataset inventory & lossless river repacking `Blocked` because live server `zenvibelaptop` is offline and local packed `.u8rg` files must not substitute for missing active loose river files; P4.3 river-width/distance fix `Deferred` pending owner approval)
- AI verification: `Passing` (for P4.4: `TileCacheAndReaderTest`, `PackedRegionTileReaderTest`, `PerfInstrumentationTest`, `BenchmarkFixtureTest`, `./gradlew check --no-daemon`, `./gradlew test -Dukgeo.detailedPerfMetrics=false`); P4.1–P4.2 `Blocked` offline
- Human verification: `Not tested`
- Commit(s):
  - `e63711a116` (`perf(ukgeo): deduplicate TileCache load race and cache packed region TOC`) — P4.4
- Files changed (P4.4):
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/TileCache.java` (post-`inFlightLoads.putIfAbsent` `cache.get` double-check eliminating redundant concurrent disk/decode loads, `doubleCheckHits` metric in `Snapshot` & `stats()`)
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/PackedRegionTileReader.java` (bounded 512-entry LRU `TOC_CACHE` keyed by normalized path + `(fileSize, lastModifiedNanos)`, single combined header+TOC read up to 64 entries on TOC miss, zero-`FileChannel.open` return for empty/default TOC entries, shared immutable `SHARED_DEFAULT_TILES` byte arrays across all verified read-only callers)
  - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/TileCacheAndReaderTest.java` (256-tile 4×8×8 packed region raw/compressed/default benchmark + parity, 8-thread concurrent reads, dynamic overwrite invalidation, corrupt header / truncated TOC contract tests, `TileCache` latch race test)
- Commands/tests/results (P4.4):
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --tests com.ukgeo.worldgen.TileCacheAndReaderTest --tests com.ukgeo.worldgen.PackedRegionTileReaderTest --tests com.ukgeo.worldgen.PerfInstrumentationTest --tests com.ukgeo.worldgen.BenchmarkFixtureTest -Dukgeo.asyncChunkPlanning=true -Dukgeo.useDedicatedPlanPool=true -Dukgeo.planThreads=6 -Dukgeo.enableRiverSearchIndex=true -Dukgeo.runBenchmark=true -Dukgeo.testShowStdout=true -Dukgeo.detailedPerfMetrics=true --rerun-tasks` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew check --no-daemon --rerun-tasks` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon -Dukgeo.detailedPerfMetrics=false --rerun-tasks` -> `BUILD SUCCESSFUL`
- Data hashes/parity report (P4.4):
  - 100% SHA-256 identity across all 16 `SYNTHETIC_WORKLOAD` chunks (`synthetic_parity_baseline.txt`), plus exact raw/deflated/default/truncated/modified-file parity in `TileCacheAndReaderTest` and `PackedRegionTileReaderTest`.
- Before/after storage/I/O results (P4.4):
  - 256-tile 4×8×8 packed region sweep (raw + zlib + sparse default): cold pass `0` dropped `39 -> 12 ms` (-69%), repeated cold sweeps (simulating decoded `TileCache` eviction/re-read with TOC cached) dropped `10 / 7 / 6 ms -> 3 / 3 / 3 ms` (-50% to -70%).
  - `BenchmarkFixtureTest` (`detailedPerf=true`): `cold-rig` repeat 1 `116.08 c/s` (`alloc=1,619 KB/chunk`, `0 GC`), `warm-concurrent-fill` repeat 3 `463.33 c/s` (`alloc=1,083 KB/chunk`, `0 GC`).
- Human test: Load a copy of the repacked bundle (once generated from the live loose server dataset) in a disposable server and generate the pinned river routes; inspect all affected river geometries before considering deployment.

---

## 9. P5 — Queue, concurrency, plan retention and travel prefetch

**Priority:** Diagnose and tune after P0 and the first service-time reductions.  
**Dependencies:** P0 queue/status instrumentation; P1 recommended first.  
**Audit estimate:** 12–24 engineering hours for instrumentation-informed queue/flight policy.  
**Likely files:**

- `TravelChunkPrefetch.java`
- `UkGeoChunkGenerator.java`
- `UkGeoMod.java`
- `UkGeoCommands.java`
- Planner/executor creation and plan maps.

### P5 objective

Improve tail latency and fair access to generation capacity under one or more aircraft without moving work onto unsafe threads, starving later players, losing plan-dependent water behaviour or merely hiding an overloaded queue.

### P5.1 Current audited prefetch behaviour

- Prefetch activates at about 40 blocks/s.
- It samples player positions every 10 server ticks, estimates X/Z velocity from position deltas and assumes 20 TPS.
- At 50 blocks/s and 20 TPS it projects around 2.5 seconds / 8 chunks ahead and ±1 chunk sideways, up to 24 unique tickets for a cardinal flight.
- It uses player position, not Sable aircraft velocity. Its projected distance changes with actual TPS because the calculation assumes 20 TPS.
- A region radius zero uses ticket level 33, which is FULL-capable and can request generation for unsaved chunks.
- It does not directly call the planner pool, force full simulation ticking or send chunks to a client.
- At 50 blocks/s the corridor is already inside the current player ticket footprint; the plausible benefit is earlier/different scheduling, not an expanded visibility range.
- Live cap is 96 tickets, timeout 40 ticks. The global union is order-dependent; near candidates are added early per player, later players can be truncated. There is no per-player fairness or backpressure tied to planner capacity.
- Optional high-speed global view-distance reduction is off in the audited config.

### P5.2 Instrument useful prefetch, not just ticket count

Record:

- Per-player requested corridor chunks.
- Unique chunks not already covered by another player or an existing ticket.
- Whether each ticket led to an unsaved chunk request.
- Request time, ticket-add time, generation stage times and FULL time.
- Whether the chunk became ready before the aircraft reached it, and lookahead distance/time at readiness.
- Ticket expiry/refresh/cancel time and reason.
- Duplicate or already-covered tickets.
- Per-player service and wait distributions under simultaneous flights.
- Player iteration/order and candidates omitted due to the global cap.
- Difference between observed player movement and Sable aircraft velocity if available.

A ticket is **useful** only if it improves ready lead for a chunk that otherwise would not have been ready at the same time. Merely counting issued tickets is not success.

### P5.3 Planner worker-count experiments

Audit configuration uses six workers on an 8-physical-core / 16-thread CPU. Historical eight-worker measurements are from a different session and are not comparable.

Test 2, 4, 6 and 8 workers with:

- Same fixed workload and same data.
- Same server/JVM/heap settings.
- At least three repeats.
- Queue age/depth, CPU utilisation, blocked worker time, plan time, FULL/s, p95/p99 and MSPT.
- Single-player and concurrent flight workloads.

Do not choose the worker count by minimising average plan time alone. The aim is sustained FULL throughput and bounded tail latency. More workers may add contention on tile reads, lake planes, heap/GC and downstream stages.

### P5.4 Queue admission/backpressure — gated design

The current six-thread planner uses an unbounded submission queue in the audited setup. Queue wait dominated the slow-fill sample.

Only design a bounded/adaptive admission policy after measuring the queue and understanding Minecraft's generation futures/status priorities.

Requirements:

- Do not reject required generation tasks or leave a chunk future permanently incomplete.
- Do not use a caller-runs policy unless the exact caller thread and its tick/priority semantics are proven safe. Generation must not unexpectedly execute on a server main thread.
- Preserve cancellation, exception propagation, retry and shutdown semantics.
- Preserve priority/ordering needed by Minecraft's generation pyramid.
- Expose queue depth and oldest age under load.
- Define what happens when the queue reaches the admission threshold: defer at the correct scheduler layer, apply a supported priority policy, or use another safe mechanism.
- Test disconnects, direction reversals, failed tasks, server stop/restart and multiple worlds.

### P5.5 Fairness across players

Test at least three simultaneous aircraft with disjoint cardinal routes, plus overlapping routes. Four aircraft is a stretch target.

If the current global ticket cap creates late-player starvation:

- Design a fair per-player budget or round-robin/weighted policy.
- Preserve shared tickets for overlapping routes; do not duplicate generation.
- Make the policy independent of player iteration order.
- Keep priority responsive to imminent chunk arrival, not only a player's join/order.
- Expose metrics proving each player receives a fair share and a useful lead.

Do not increase the 96-ticket cap or prefetch distance merely to hide truncation. Measure ticket work and downstream generation capacity first.

### P5.6 Plan map retention and handoff

Audit notes:

- `chunkPlans` and `decorationWaterPlans` retain already-produced results and trim above 4,096 entries by removing points more than 96 chunks from the just-added chunk.
- This is not a strict cap and distant hot paths can evict each other's plans.
- The audit did not find evidence that these evictions happened in the saved run.
- Missing plans can trigger fallback surface work or lose plan-dependent water behaviour.

Requirements:

- Instrument map size, plan age, distance, eviction reason, handoff delay and plan misses.
- Reproduce any plan miss/eviction before changing ownership or limits.
- Preserve required plans across stage handoffs.
- If a replacement lifetime policy is necessary, key it to actual chunk/status ownership and safe completion rather than a guessed spatial radius.
- Test two distant flight paths and multiple players.

### P5 acceptance criteria

- [x] Actual planner queue age/depth and worker-blocked time are visible (`pendingQ`, `oldestQ`, `avgSampledQ`, `maxQ`, `avgPlanQueue`, `p95PlanQueue`, `blockedWaitMs`).
- [x] Worker-count comparison uses identical repeatable workloads (3-repeat P5.3 synthetic 2/4/6/8-worker sweep completed).
- [ ] Prefetch lead and usefulness are measured, not inferred from ticket count (`ticketsAlreadyLoaded` and `ticketsPendingGen` counters added to `TravelChunkPrefetch`; live aircraft lead measurement `Blocked` offline).
- [x] No player is starved by global iteration order under the accepted multiplayer workload (`selectFairCorridors` UUID-sorted tick-rotated round-robin verified for 1, 3, and 4 aircraft + shuffled lists + overlaps in `TravelChunkPrefetchAndPlanMapTest`).
- [ ] Queue/backpressure policy never runs generation on an unsafe thread or loses a future (bounded admission/backpressure redesign `Blocked` pending live server MSPT/FULL saturation telemetry; existing unbounded queue left intact with no caller-runs on server thread).
- [x] Plan retention never silently drops data required by later stages (P5.6 FIFO `ConcurrentLinkedDeque` insertion-order eviction with bounded dead-head reaping tested across distant concurrent corridors in `TravelChunkPrefetchAndPlanMapTest`).
- [ ] Sustained FULL throughput, p95/p99 and MSPT improve or the change is reverted (`Blocked` offline: requires dedicated server FULL/MSPT telemetry).

**P5 status record**

- Implementation: `In progress` (P5.3 worker sweep evaluated; P5.5 fair multi-player prefetch & P5.6 FIFO plan eviction `Implemented`; live-server P5.2/P5.4 flight readiness & backpressure `Blocked` offline because `zenvibelaptop` is unreachable)
- AI verification: `Passing` (for P5.3/P5.5/P5.6: `TravelChunkPrefetchAndPlanMapTest`, `PerfInstrumentationTest`, `BenchmarkFixtureTest` parity & 3-repeat benchmarks with `-Dukgeo.detailedPerfMetrics=false` & `true`, P5.3 worker sweep `2/4/6/8`, `./gradlew check --no-daemon --rerun-tasks`); live-server FULL/aircraft validation `Blocked` offline
- Human verification: `Not tested`
- Commit(s):
  - `03c14cac2a` (`perf(ukgeo): add fair multi-player prefetch and FIFO plan eviction`) — P5.3/P5.5/P5.6
- Files changed:
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/TravelChunkPrefetch.java` (deterministic UUID-sorted tick-rotated urgency-round-robin `selectFairCorridors` + `buildCorridorCandidates` eliminating `ServerPlayer` iteration-order starvation while preserving exact 1-player ordering and shared-ticket deduplication; added `ticketsAlreadyLoaded` & `ticketsPendingGen` counters)
  - `mods/ukgeo/src/main/java/com/ukgeo/worldgen/UkGeoChunkGenerator.java` (replaced spatial-radius `trimChunkPlanMap` (`putAndTrimChunkPlanMap` + `AtomicInteger`-bounded `O(1)` deque tracking) with FIFO insertion-order `ConcurrentLinkedDeque` tracking `chunkPlanOrder` and `decorationWaterPlanOrder` plus bounded dead-head reaping so distant active flight corridors do not evict each other's pending plans)
  - `mods/ukgeo/src/test/java/com/ukgeo/worldgen/TravelChunkPrefetchAndPlanMapTest.java` (unit tests for 1-player exact ordering, 3- and 4-player fair cap allocation independent of `PlayerList` order, overlapping corridor deduplication, and 5,000-chunk-apart FIFO plan retention)
- Commands/tests/results:
  - P5.3 worker sweep: `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --tests com.ukgeo.worldgen.BenchmarkFixtureTest.optionalBenchmarkRunner -Dukgeo.asyncChunkPlanning=true -Dukgeo.useDedicatedPlanPool=true -Dukgeo.planThreads=<2|4|6|8> -Dukgeo.enableRiverSearchIndex=true -Dukgeo.runBenchmark=true -Dukgeo.testShowStdout=true -Dukgeo.detailedPerfMetrics=true --rerun-tasks` -> `BUILD SUCCESSFUL` across all 4 worker counts.
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew check --no-daemon --rerun-tasks` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon -Dukgeo.detailedPerfMetrics=false --rerun-tasks` -> `BUILD SUCCESSFUL`
  - `JAVA_HOME="$HOME/.jdks/temurin-21.0.11" ./gradlew test --no-daemon --info --tests com.ukgeo.worldgen.TravelChunkPrefetchAndPlanMapTest --tests com.ukgeo.worldgen.PerfInstrumentationTest --tests com.ukgeo.worldgen.BenchmarkFixtureTest -Dukgeo.asyncChunkPlanning=true -Dukgeo.useDedicatedPlanPool=true -Dukgeo.planThreads=6 -Dukgeo.enableRiverSearchIndex=true -Dukgeo.runBenchmark=true -Dukgeo.testShowStdout=true -Dukgeo.detailedPerfMetrics=false --rerun-tasks` -> `BUILD SUCCESSFUL`
- Queue/flight report (P5.3 3-repeat synthetic sweep on 8c/16t Ryzen 7 3700X, Temurin 21.0.11, `-Dukgeo.detailedPerfMetrics=true`):
  - `planThreads=2`: `warm-cache` `188.76 / 168.25 / 179.28 c/s` (`avgPlanQ=0.056–0.063 ms`), `warm-concurrent-fill` `458.64 / 399.03 / 385.42 c/s` (`avgPlanQ=8.035–10.970 ms`, `p95PlanQ=15.222–19.235 ms`, `avgPlan=1.860–2.561 ms`).
  - `planThreads=4`: `warm-cache` `165.60 / 196.37 / 193.71 c/s` (`avgPlanQ=0.055–0.066 ms`), `warm-concurrent-fill` `457.85 / 333.80 / 373.08 c/s` (`avgPlanQ=4.925–6.704 ms`, `p95PlanQ=9.463–13.584 ms`, `avgPlan=2.422–3.735 ms`).
  - `planThreads=6`: `warm-cache` `120.18 / 123.16 / 118.98 c/s` (`avgPlanQ=0.091–0.137 ms`), `warm-concurrent-fill` `310.60 / 323.22 / 272.57 c/s` (`avgPlanQ=4.428–9.699 ms`, `p95PlanQ=8.498–15.756 ms`, `avgPlan=3.571–6.680 ms`, thermal/CPU contention with 6 Minecraft test fill threads on 8 cores).
  - `planThreads=8`: `warm-cache` `145.26 / 165.62 / 165.98 c/s` (`avgPlanQ=0.077–0.079 ms`), `warm-concurrent-fill` `236.43 / 417.02 / 452.94 c/s` (`avgPlanQ=1.802–6.045 ms`, `p95PlanQ=5.336–17.097 ms`, `avgPlan=3.701–11.284 ms`).
  - Conclusion: Keep runtime default `planThreads` configuration unchanged until measured alongside full server FULL-promotion + MSPT load; `2–4` threads give lower contention when 6 Minecraft worker threads also share the 8-core CPU, while `6–8` reduce concurrent queue wait once downstream stages contend less.
- Before/after results (P5 post-change synthetic run, `planThreads=6`, `-Dukgeo.detailedPerfMetrics=false`):
  - `warm-cache`: `190.53 / 182.77 / 177.27 c/s` (`alloc=1,226.2–1,228.2 KB/chunk`, `0` GC); `warm-concurrent-fill`: `405.08 / 441.25 / 420.31 c/s` (`alloc=1,090.0–1,091.6 KB/chunk`), 100% SHA-256 identity to `synthetic_parity_baseline.txt`.
- Human test: Run one, two, three and (where possible) four aircraft at controlled speeds on fresh and pre-generated routes; verify no player is consistently disadvantaged, check `ticketsAlreadyLoaded`/`ticketsPendingGen`, and confirm ready lookahead improves.

---

## 9b. WG2 — Authorised vanilla 1.21.1 Caves & Cliffs on UKGeo terrain

**Priority:** Owner-authorised worldgen replacement (not an output-preserving optimisation).  
**Default:** `-Dukgeo.noiseCaveMode=vanilla` (also `legacy`, `both`, `off`).  
**Vertical cave range:** `-64..319` inside UKGeo world `-128..639`.  
**Human verification:** `Not tested`.

### Architecture

- Compose Minecraft 1.21.1 Overworld `finalDensity` cave subgraphs (`sloped_cheese`, entrances, spaghetti 2D/3D, pillars, noodle) onto UKGeo authoritative heightmap density via `UkTerrainContextFunction`, with top `slideOverworld` sky fade neutralised so peaks `> 240` are not scalped.
- Fast path: `VanillaCaveSampler.StandardOverworldFastKernel` (zero virtual dispatch, algebraic short-circuits, self-checked 0.0-ULP against registry slots) + convex-hull solid-cell skip + lazy noodle corner sampling and lazy noodle trilinear when main density already carves.
- Fluids: `VanillaCaveAquifer` mirrors `Aquifer.NoiseBasedAquifer` Voronoi/barrier/floodedness/lava rules with UKGeo `+/-8` valley probes, 6-block river/lake/ocean floor guard, 5-block dry-land surface guard, and steep-cliff noodle pinhole suppression.
- Do **not** enable `PRESERVE_DELEGATE_NOISE_CAVES` / `delegate.fillFromNoise()` in production; `NoiseBasedChunkGenerator` is a test-only oracle.

### AI verification

- `VanillaCaveSamplerTest`: registry binding, 0.0-ULP vs genuine `NoiseChunk`, seam equality, FastKernel present.
- `VanillaCaveIntegrationAndDiagnosticsTest`: mode coverage, ~99.96% cavity agreement vs oracle, mountain/ridge/water integrity, ASCII slices.
- `BenchmarkFixtureTest.syntheticFullStackParityAndWorkloadCoverage`: SHA-256 vs `synthetic_parity_baseline.txt` (`VANILLA`) and `synthetic_parity_legacy_baseline.txt` (`LEGACY`).
- `./gradlew check build` (`JAVA_HOME=$HOME/.jdks/temurin-21.0.11`) -> `BUILD SUCCESSFUL` (JAR built, not deployed).

### Benchmark (synthetic + GB, planThreads=6, detailedPerfMetrics=false; daemon-paired after opts; not live Chunky)

| Dataset / phase | LEGACY median | VANILLA median | VANILLA/LEGACY |
|---|---:|---:|---:|
| Synthetic warm-cache | 210.83 c/s (`avgNoise=1.375 ms`) | 219.80 c/s (`1.608 ms`) | **104.3%** |
| Synthetic warm-concurrent | 491.73 c/s (`1.308 ms`) | 475.10 c/s (`1.530 ms`) | **96.6%** |
| GB warm-cache | 179.20 c/s (`1.367 ms`) | 120.74 c/s (`3.185 ms`) | **67.4%** (below 90% goal) |
| GB warm-concurrent | 369.20 c/s (`1.323 ms`) | 199.84 c/s (`3.279 ms`) | **54.1%** (below 90% goal; run-to-run 54–72%) |

GB shortfall drivers (detailed metrics): vanilla `gridMs+interpMs` much greater than LEGACY FBM, and ~2x carved blocks (`~81k` vs `~43k` over the 13-chunk GB workload). Keep `-Dukgeo.noiseCaveMode=legacy` available for GB pre-generation throughput.

### Commits

- `47fb8ef6b2` modes + telemetry
- `b0134392b0` Fast registry sampler
- `c335f3dee7` aquifers + default vanilla
- `f34020e4f5` oracle/diagnostics suite
- `d2389191821d` FastKernel / aquifer / lazy-noodle perf

---

## 9c. WG3.1 — River/Ocean NODATA & Tidal Mouth Unification

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Not tested`  
**Commit:** `ec6b4e782b` (`fix(ukgeo): classify represented ocean in CombinedWaterField and unify river mouths (WG3.1)`)  
**Files changed:** `R16HeightTileLayer.java`, `HeightTileWindow.java`, `UkGeoChunkGenerator.java`, `RiverOceanNodataRegressionTest.java`

### Root causes confirmed on active GB dataset (`/tmp/ukgeo_wg3_overlay`)

1. `R16HeightTileLayer.sampleDm` collapsed sentinel `NODATA` (`-32768`), negative bathymetry (`raw < 0`, e.g. `-110..-1 dm`), out-of-bounds, missing-region, empty-tile, and corrupt-tile states into `0`.
2. `CombinedWaterField.build` classified non-river/non-lake `dm == 0` / `NODATA` / `NEGATIVE_BATHY` cells as `KIND_DRY (0)`, seeding `shoreOrBankDist = 1.0` inside estuaries and oceans, raising wet `dm == 0` tidal river beds above `originalSurfaceY`, pulling coastal river/lake mouths to `Y = 65` beside `Y = 64` sea water, and carving/raising coastal shorelines where `shoreSurfaceY` already owns the profile.
3. Site `(-1895, -2623)` was verified to be a pure inland control (`66,049 / 66,049 VALID`, `rawDm = 1029..2321`, `originalSurfaceY = 92..128`), confirming upland bank containment was unaffected by `NODATA`.

### Solution & invariants

- Added explicit `R16HeightTileLayer.HeightSampleState` (`VALID`, `NODATA`, `NEGATIVE_BATHY`, `OUT_OF_BOUNDS`, `MISSING_REGION`, `EMPTY_TILE`, `CORRUPT`) propagated through `TileCache.LoadedTile` and `HeightTileWindow` (`allTilesValidData` fast path preserved). Only `NODATA`, `NEGATIVE_BATHY`, and `VALID` `dm == 0` classify as represented ocean (`KIND_OCEAN = 4`, `water = seaLevelY`); `OUT_OF_BOUNDS`, `MISSING_REGION`, `EMPTY_TILE`, and `CORRUPT` remain `KIND_DRY` (`HeightStateClassifier` distinctions preserved).
- Split Pass 4 EDT into Pass 4a (`SEED_DRY`: internal water depth/bowl distance across `River ∪ Lake ∪ Ocean`) and Pass 4b (`SEED_SHAPED_WATER`: external bank conform seeded only by river/lake, excluding `KIND_OCEAN` so coastal cliffs/beaches stay owned by `shoreSurfaceY`).
- Bridged `1..3`-block coastal river-to-ocean raster gaps, blended ocean-connected river/lake mouths smoothly to `seaLevelY` (`OCEAN_MOUTH_BLEND_RADIUS = 15.0`), kept `KIND_OCEAN -> RiverShape.none(originalSurfaceY)` so `waterFloorY` owns ocean bathymetry, and clamped wet ocean-mouth beds `<= originalSurfaceY`.

### AI verification & benchmarks

- Diagnostics (`radius=128`, `66,049` cols/site, saved under `/tmp/wg3_diag/{before,after}`):
  - `(-1895, -2623)` inland control: `0 / 66,049` columns changed (100% bit-identical).
  - `(2023, -5497)` tidal estuary (`8,540 NEGATIVE_BATHY`): `wet_raised_bed: 168 -> 0`, `wet_touching_ocean_waterY_ne_64: 115 -> 0`.
  - `(6252, 12318)` broad estuary + `veg=10` lake (`9,296 NEGATIVE_BATHY`, `6,119 NODATA`): `wet_raised_bed: 39 -> 0`, `wet_touching_ocean_waterY_ne_64: 706 -> 0`, `false_ocean_lip: 1054 -> 0`.
- Automated tests: `./gradlew test --tests com.ukgeo.worldgen.RiverOceanNodataRegressionTest` (10 tests: synthetic `NODATA`/`NEGATIVE_BATHY`/`dm==0`/estuary-island/coastal-lake/river-channel/chunk-tile-seam/`OUT_OF_BOUNDS`-`MISSING`-`CORRUPT` + real GB assertions) + full `./gradlew check`.
- Isolated river/terrain planning benchmark (`BenchmarkFixtureTest`, `noiseCaveMode=off`, Temurin 21.0.11, `planThreads=6`):
  - Synthetic 16-chunk warm-cache: `181.29 c/s` mean (`187.81` peak, `avgPlan=1.78ms`, `avgWater=0.88ms`) -> `198.02 c/s` (`+5.4%` vs baseline peak, `avgPlan=1.45ms`, `avgWater=0.80ms`, `alloc=1359.1 KB/chunk`).
  - Synthetic 16-chunk warm-concurrent: `236.14 c/s` mean -> `234.93 c/s` mean (`-0.5%`, peak `242.23 c/s`).
  - Real GB 12-chunk warm (`OFF`): `196.22 c/s` -> `237.53 c/s` steady warm (`avgWater=0.35..0.50ms`).

---

## 9d. WG3.2 — Coastal Cave & Aquifer Boundary Alignment

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Not tested`  
**Commit:** `70fd3ce039` (`fix(ukgeo): unify coastal cave and aquifer boundaries with deterministic surface lookup (WG3.2)`)  
**Files changed:** `VanillaCaveSampler.java`, `VanillaCaveAquifer.java`, `UkGeoChunkGenerator.java`, `ChunkTerrainPlanner.java`, `CoastalCaveAquiferRegressionTest.java`, `synthetic_parity_baseline.txt`

### Root causes reproduced against Minecraft 1.21.1 `Aquifer.NoiseBasedAquifer`

1. **Chunk-origin-dependent `fastApproximatePreliminarySurfaceY` + nearshore/offshore ocean mismatch:** Read `plan.columns()` inside `[chunkMinX..chunkMinX+15, chunkMinZ..chunkMinZ+15]` and raw DEM / hardcoded `seaLevelY - 12` (`52`) outside, producing `16` `BARRIER` vs `AIR` seam mismatches across `chunks (0,0) vs (1,0)`, failing `globalFluidPresentAtK1` (`k1 = surfY + 8 >= 64`) on shallow nearshore bathymetry (`57..62`), and masking deep offshore caves (`waterFloorY` down to `-36`).
2. **1-block sea-level off-by-one:** UKGeo fills oceans inclusively to `y == seaLevelY` (`64`), while `VanillaCaveAquifer` filled `y < seaLevelY` (`<= 63`), leaving a 1-block `64 -> 63` waterfall step at every sea-level cave mouth.
3. **`d1 > 0` coastal water-table depression:** Vanilla `Aquifer.java` returns `fluidStatus.fluidLevel` whenever `d1 > 0.0`, whereas `VanillaCaveAquifer` clamped `!fluidPresent` to `maxSurfaceLevel` (`52` near sea cells), depressing coastal cliff aquifers 12 blocks below sea level (`LOCAL_VALLEY_OFFSETS_BLOCKS` is only needed on `d0 > 0` perched hillside aquifers).
4. **Below-sea-level dry guard & submerged seabed slab:** `columnDryGuardY = surfTop - 6` and `stripStrayCaveWaterAfterCarving` (`terrainTop - 5`) forced dry `AIR` down to `Y = 59..63` on `Y = 64..69` cliff toes/beaches between flooded cliff caves and open sea, while unconditional `maxColY = floorY - 6` on sea columns left a 6-block horizontal floating stone slab (`Y = 57..62`) across submerged cliff cave mouths.

### Solution & invariants

- Replaced `fastApproximatePreliminarySurfaceY` with pure world-coordinate-deterministic `aquiferPreliminarySurfaceY` backed by zero-allocation primitive caches (`worldSurfKeys` 4096-slot + `oceanFloorKeys` 1024-slot) on `ChunkCaveScratch`: represented ocean uses `Math.min(seaLevelY - 14, approxOceanFloorY)` (`globalFluidPresentAtK1` holds nearshore and deep offshore floors track `waterFloorY`), non-ocean `OUT_OF_BOUNDS`/`MISSING_REGION`/`EMPTY_TILE`/`CORRUPT` return `seaLevelY`, and inland river/lake depressions apply deterministically without consulting `ChunkTerrainPlan`.
- Aligned `VanillaCaveAquifer` `globalWaterLevel = seaLevelY + 1` (`65` exclusive -> `WATER` at `y <= 64`), restored vanilla `if (d1 > 0.0) return globalFluidLevel;`, and kept `LOCAL_VALLEY_OFFSETS_BLOCKS` on `d0 > 0` perched aquifers so hillside/mountain dry caves never leak fluid above `seaLevelY`.
- Clamped dry-column guards at sea level (`columnDryGuardY = Math.max(seaLevelY, surfTop - 6)`, `stripStrayCaveWaterAfterCarving` `minStrayY = Math.max(seaLevelY + 1, terrainTop - 5)`), preserving the full 6-block dry hillside/cliff-face guard above sea level while letting aquifers connect cleanly at `y <= seaLevelY`.
- On submerged sea columns, allowed `WATER` cave states up to `floorY` (with `enforceWaterColumns` placing coherent `GRAVEL` on `solidContact`) while retaining `columnOceanFloorGuardY = floorY - 6` against `AIR`/`LAVA` so dry/lava sub-seabed caves never drain the ocean, and keeping unconditional `floorY - 6` under all inland rivers and lakes.

### AI verification & benchmarks

- `CoastalCaveAquiferRegressionTest` (10 coastal fixtures + controlled vanilla 1.21.1 `Aquifer.NoiseBasedAquifer` reference, slices & 6-category aquifer decision maps saved to `/tmp/wg3_cave_diag/after_report.txt`): `96.65%`–`100.00%` agreement across all 10 scenarios, `0` chunk/tile seam mismatches, bit-identical forward vs reverse chunk generation order.
- Parity (`BenchmarkFixtureTest`): `15 / 16` synthetic chunks 100% bit-identical; only `offshore_ocean` changed by 6 blocks (`fluidBound: 1300 -> 1294`); `synthetic_parity_legacy_baseline.txt` 100% untouched; all `172` tests across `36` classes pass (`./gradlew check build`).
- Cave/aquifer benchmark (`noiseCaveMode=vanilla`, Temurin 21.0.11, `planThreads=6`):
  - Synthetic 16-chunk warm-cache: `142.79 c/s` mean (`avgNoiseCave=2.07ms`, `alloc=1272.2 KB/chunk`) -> `189.15 c/s` mean (**`+32.5%`**, `avgNoiseCave=1.73ms` = **`-16.4%`**, `alloc=1258.5 KB/chunk`).
  - Synthetic 16-chunk warm-concurrent: `165.10 c/s` mean (`avgNoiseCave=1.91ms`, `alloc=1137.1 KB/chunk`) -> `228.72 c/s` mean (**`+38.5%`**, `avgNoiseCave=1.68ms` = **`-12.0%`**, `alloc=1121.9 KB/chunk`).
  - Real GB 12-chunk coastal/estuary/highland warm: `VANILLA` `167.42 c/s` median vs `LEGACY` `161.99 c/s` median (**`103.4%`**).

---

## 9e. WG3.3 — River Channel Depth Through Ocean/NODATA Overlaps

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Not tested`  
**Commit:** `2e5997bac3` (`fix(ukgeo): preserve river channel depth through ocean/NODATA overlaps (WG3.3)`)  
**Files changed:** `UkGeoChunkGenerator.java`, `ChunkTerrainPlanner.java`, `RiverChannelOceanRegressionTest.java`, `RiverChannelOceanDiagnosticsTest.java`, `RiverOceanNodataRegressionTest.java`, `BenchmarkWorkloads.java`, `BenchmarkFixtureTest.java`

### Root causes

1. **River columns over represented ocean lost their channel.** After WG3.1, a river-raster column whose height sample is `NODATA` or negative bathymetry is `KIND_OCEAN`, and `KIND_OCEAN` returned `RiverShape.none(originalSurfaceY)`. The bed was therefore the raw seabed, which on tidal flats is only `-1..-11 dm` below sea level (1–2 blocks of water). In-bounds `NODATA` columns without height data were skipped before water shaping altogether.
2. **Near-mouth river beds were flattened by the ocean blend.** Wherever `oceanMouthWeight > 0` (up to 15 blocks from the sea), river and lake beds were lerped up towards `oceanContactBed = min(originalSurfaceY, waterY - SHALLOW_WATER_DEPTH)`, collapsing the bowl to a shallow contact depth before the channel reached the sea.
3. **Wrong distance for bowl depth.** Bowl depth used `shoreOrBankDist` (Pass 4a, distance to dry land across River ∪ Lake ∪ Ocean). Once ocean is wet, that is the distance to the external dry coastline rather than to the river-channel edge.

### Solution & invariants

- Pass 1 marks represented-ocean cells covered by a wet river reach (`riverReachIdAt != 0 && isBaseWetRiverCell`) as **ocean-channel** cells. They stay `KIND_OCEAN` in the water-connectivity mask, so the WG3.1 NODATA classification, split EDTs and sea-level mouth transition are unchanged.
- **Pass 4c** computes a river-only channel-edge EDT (seeds: dry land and non-channel ocean). It replaces `shoreOrBankDist` for river bowl depth, lake bathymetry and lake-mouth depth blends. It is skipped (falling back to `shoreOrBankDist`) when the chunk has no inner channel water.
- Ocean-channel beds follow the river's own bowl (`smoothBowlDepth(edge, halfWidth, maxDepth)`) and are only ever cut **below** the existing ocean floor (never raised). `mergeBedIntoOpenOcean` caps beds next to non-channel ocean at `seaLevelY - SHALLOW_WATER_DEPTH`, relaxing by one block per block of channel-edge distance, so the channel never rises into a sill where it meets open ocean. The open ocean outside river reaches is unchanged.
- The ocean-mouth `oceanContactBed` lerp was removed; beds are clamped to `<= originalSurfaceY` near the sea as before. Highland incision safeguards (`RiverBankFit.capBedIncision`, `combinedShoreDist <= 1.05` edge rule) are unchanged.
- Lake-mouth weights for ocean-channel cells come from an exact per-chunk lake distance transform (bounded ring-search fallback).

### AI verification & benchmarks

- Real-data diagnostics (`RiverChannelOceanDiagnosticsTest`, opt-in, `/tmp/ukgeo_wg3_overlay`, CSV + cross-sections in `/tmp/wg3_3_diag/{before,final}`), share of channel columns with water depth `<= 2`:

| Site | Near mouth (VALID, `<=15` from ocean) | Over ocean, `<=12` from land | Over ocean, `>12` from land |
|---|---|---|---|
| `(2023,-5497)` tidal estuary | `96.5% -> 49.6%` (mean depth `1.88 -> 2.74`) | `86.9% -> 2.9%` (`2.15 -> 4.98`) | `27.4% -> 0.0%` (`2.83 -> 6.32`) |
| `(6252,12318)` broad estuary | `86.7% -> 45.1%` (`2.03 -> 4.74`) | `67.6% -> 6.4%` (`2.48 -> 4.18`) | `10.6% -> 0.0%` (`5.97 -> 9.33`) |
| `(14588,3718)` estuary | `90.5% -> 61.4%` (`2.42 -> 3.23`) | `61.4% -> 32.3%` (`3.61 -> 4.32`) | `4.5% -> 0.0%` |
| `(-7748,11206)` coast | `100% -> 80.2%` | `16.7% -> 11.7%` | `0.2% -> 0.0%` |
| `(-1895,-2623)` inland control | no ocean columns; unchanged | — | — |

  `channel-over-ocean raised above original floor`: `0` at every site before and after. Wet 4-neighbour steps `>= 3` did not increase at any site (`117 -> 50` at `(6252,12318)`).
- Tests: `RiverChannelOceanRegressionTest` (10 synthetic cases: VALID-only river unaffected, river into in-bounds NODATA, river across negative bathymetry, merge into ocean floor without sill, angled coast entry, broad estuary, narrow mouth with no dry gap or sill, river parallel to the coast straddling the shoreline, chunk/tile-seam order independence, differing baked water elevations meeting sea level), updated `RiverOceanNodataRegressionTest`, full `./gradlew check build`.
- Throughput (`BenchmarkFixtureTest`, `noiseCaveMode=off`, interleaved base/new rounds, medians; logs `/tmp/wg33_bench/long2`): synthetic cold `-1.7%` (n=120), warm `-4.6%`, warm-concurrent `-4.9%`; estuary cold `-4.5%` (n=50), warm `+4.3%`, concurrent `+4.8%`; GB warm `-1.7%`, concurrent `+2.2%` (n=9). All within the 5% budget; the synthetic warm/concurrent figures are close to it.

### Limitations

- Single-block local bumps inside channels increased where the bowl meets an irregular ocean floor (`(2023,-5497)` `12 -> 49`, `(6252,12318)` `5 -> 97`); all are 1 block high, none form cross-channel sills. Bumps of `>= 2` blocks at `(14588,3718)` come from source bathymetry and are unchanged.
- Channels that the river raster does not cover over the sea (e.g. where the GIS river ends at the coastline) still take the raw seabed.
- Not compared against the live ~115 c/s Chunky figure; no comparable live workload was run.

---

## 9f. WG3.4 — Natural Variable-Width Beaches

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Not tested`  
**Commit:** `bf2ee8c018` (`feat(ukgeo): natural variable-width beaches (WG3.4)`)  
**Files changed:** `ShoreBeach.java` (new), `UkGeoChunkGenerator.java`, `ChunkTerrainPlanner.java`, `HeightTileWindow.java`, `ChunkLifecycleMetrics.java`, `BeachFixtureTest.java` (new), `ShoreBeachTest.java` (new), `BenchmarkFixtureTest.java`, `RiverPlanningTest.java`, `CaveCleanupPaletteTest.java`, `synthetic_parity_baseline.txt`, `synthetic_parity_legacy_baseline.txt`

### Design

- **Inputs (Pass 4d in `CombinedWaterField`):** exact EDT to any water over the chunk ± 4 blocks, nearest-water seed, its water level, and a water-body class from box sums (±8 blocks around the nearest water cell) over the 64×64 field: open coast, estuary (ocean with river/channel nearby, or river/lake with `>= 6` ocean cells nearby), large lake (lake perimeter in the box `>= 26` cells), small pond, riverbank. The pass is skipped when no water lies within beach reach (11.5 blocks) of the window or the window is entirely water.
- **Width:** `w = minWidth + (maxWidth - minWidth) * clamp(0.85 * shapeNoise(x, z) + 0.15 * scale, 0, 1)`, where `shapeNoise` is two-octave world-coordinate value noise (wavelengths 33 and 12 blocks, seeded per body class) and `scale` is the local water-body size. Ranges: open coast/estuary 3–8, large lake 3–7, small pond 2–5, riverbank 2–6.
- **Eligibility:** a column becomes sand when `dist <= w`, it is not steep/rocky, and its rise above the water is within `-1 .. min(3, 2 + dist/5)`; cliffs, mountain slopes, underwater and water columns never get sand.
- **Clean-up:** sand with fewer than 3 supporting sand neighbours (or 1-block wedges not facing inland) is removed; gap closing fills only columns within `w + 3` of water that lie between sand/water anchors at most 3 blocks apart along an axis (at least one anchor sand), so distant water bodies are not joined and inland ground is not filled.
- **Sand depth:** 2–4 blocks from world-coordinate noise. All state is world-coordinate deterministic; no chunk-local random state; per-chunk scratch is thread-local.
- **LOD:** `sampleLodColumn` uses the same `ShoreBeach` functions on the same beach grid (`lodBeachSandDepth`).

### AI verification & benchmarks

- `BeachFixtureTest` (14 fixtures, maps + histograms in `mods/ukgeo/build/beach-fixtures/`): mean measured widths: straight coast `5.56` (4–7), irregular coast `7.34`, wide river `3.57`, narrow stream `2.83`, large lake `5.86`, isolated pond `4.69`, close ponds `4.50`, river branches `4.65`, river into lake `5.21` (lake) / `5.08` (bank), river into ocean `6.23` (estuary) / `5.90` (coast), flat / gently sloping coast `5.56`; steep cliff and rocky mountain lake `0` sand columns. LOD agreement 100% on every fixture.
- `ShoreBeachTest` (7 tests): width ranges per body, smooth world-position variation, straight coasts rarely uniform (`<= 1%` of 96-block lines uniform, `>= 60%` with `>= 4` distinct widths), determinism independent of chunk-local state, sand depth 2–4, rise limit narrowing beaches on hills/cliffs, per-chunk planning equal to a global evaluation (no seams).
- Real GB data (5 sites, maps in `/tmp/wg34_real`): `0` dry non-steep waterline columns left as grass at every site; mean widths open coast `5.0–6.6`, estuary `3.6–7.3`, large lake `4.9`, small pond `3.3–4.8`, riverbank `3.0–5.1`.
- Parity: only `lake_edge` and `coast_transition` hashes changed (block/plan hashes; air/water/lava/fluid counts unchanged) in both synthetic baselines. Full `./gradlew check build`: 207 tests, 1 opt-in skipped, 0 failures.
- Throughput vs WG3.3 (`noiseCaveMode=off`, interleaved rounds, medians): estuary cold `-2.9%` (n=100, rounds `-2.7..-3.8%`), warm `+1.5%`, concurrent `+2.0%`; synthetic cold `+0.6%` (n=60), warm `-0.6%`, concurrent `-2.7%`; GB warm `+1.0%`, concurrent `-3.0%` (n=30). Synthetic and GB were measured before the beach-EDT early-out, which only removes work. Beach planning is 1–3% of warm plan time; the main cold cost is the extra EDT inside the field build.

### Limitations

- Measured widths can exceed 8 in concave coves and around sandbars because the run is measured along the direction of increasing distance (irregular coast histogram reaches 13).
- Water-body classification is local (box sums ±8 blocks around the nearest water cell), so a long narrow lake can classify as a pond and a wide river mouth as an estuary.
- Not compared against the live ~115 c/s Chunky figure; no comparable live workload was run.

## 9g. WG3.5 — Exact Ocean-Floor Land Distance Without Lattice Misses

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Not tested`  
**Commit:** `a619b44974` (`fix(ukgeo): exact ocean-floor land distance without lattice misses (WG3.5)`)  
**Files changed:** `HeightTileWindow.java`, `UkGeoChunkGenerator.java`, `OceanFloorMicroHeightRegressionTest.java`, `Wg35LandStepCompareTest.java`, `Wg35UnderwaterFormationDiagnosticsTest.java`, `UKGEO_PERFORMANCE_PROGRAM.md`

### Root cause

`nearestHeightLand` / `nearestHeightSample` used a stepped lattice (`OCEAN_FLOOR_SLOPE_SAMPLE_STEP=8`) with only a local box refine around the best lattice hit. Isolated VALID micro-heights (`dm` 1–8) in NODATA ocean that fell between lattice points were invisible, so nearby ocean columns reported `landDist` ≈ 40–46 instead of ≈ 1 and `waterFloorY` plunged toward the deep-ocean target (geometric underwater towers/terraces near `(14547,3754)`).

### Design

- **`HeightTileWindow` land EDT:** lazy synchronized Felzenszwalb separable squared-distance field to nearest VALID land (`normalizeSample != NODATA && > 0`), `INF_DIST_SQ = 1<<28`, `nearestLandBlocks` / `nearestLandBlocksOrNeg` capped by radius; uniform rows/columns short-circuit; thread-local EDT scratch.
- **`nearestHeightSample` hybrid:**
  - Land + refine + step>1 + covering window → amortized EDT (production `waterFloorY` path; window margin ≥96).
  - Land + refine + step>1 + null/incomplete window → exact Chebyshev shells from the origin with early exit (unit-test / null-window correctness).
  - Water path and land without refine → original baseline stepped lattice + local `[best±step]` box refine (shore smoothing unchanged).
- Does **not** flatten riverbeds or open-ocean bathymetry; only corrects nearest-land distance used by the existing slope blend.

### AI verification & benchmarks

- `OceanFloorMicroHeightRegressionTest` + `Wg35LandStepCompareTest` (+ opt-in real overlay checks): step-8 refined matches step-1 (null-window Chebyshev and covering-window EDT); synthetic micro-height towers gone; real formation cross-section disagree=0, cliff=0 when overlay present.
- Formation dump at `(14547,3754)` radius 48: ocean-floor neighbour cliffs ≥12 **`1645 → 0`** (full r=128 dump `5772 → 0`); floor beside micros sits near Y≈62 instead of Y≈16–24.
- Throughput vs `ee46131961` (`noiseCaveMode=off`, interleaved base/new, logs `/tmp/wg35_bench/r2`): warm-cache / warm-concurrent medians — estuary `321.6→355.2` **`+10.5%`** / `326.8→392.9` **`+20.2%`** (n=10/10); synth `328.5→316.0` **`-3.8%`** / `424.3→424.1` **`-0.1%`** (n=25/25); GB `230.4→263.1` **`+14.2%`** / `286.8→292.8` **`+2.1%`** (n=15/15). All warm medians within ≤5% regression; prior GB warm `≈-13.9%` was an unfair cross-session base (incomplete/r1 reuse) — fair interleaved GB is faster; production ocean path reports `oceanProbes=0` with EDT refines.

### Limitations

- Null-window callers still pay Chebyshev-shell cost (tests only; production always supplies a covering `HeightTileWindow`).
- Land EDT is computed per height window (once per chunk plan), not baked offline.

## 9h. WG3.6 — Dry-Land Ocean-Floor Seeds & Ocean-Channel Consistency

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Not tested`  
**Commit:** `ce0fbcfd7f` (+ follow-up `e9687405cf` beach/steep + solid ocean-channel bed)  
**Build:** Succeeded (WG3.6 deploy + WG3.7 clean rebuild/deploy)  
**Human visual verification:** Pending  
**Files changed:** `DryLandSeedPolicy.java`, `HeightTileWindow.java`, `UkGeoChunkGenerator.java`, `ChunkTerrainPlanner.java`, `OceanFloorMicroHeightRegressionTest.java`, parity baselines, `UKGEO_PERFORMANCE_PROGRAM.md`

### Root cause

1. **False ocean-floor land seeds:** WG3.5 treated any `VALID` positive DEM sample (`dm > 0`) as coastline for the land EDT / `nearestHeightSample` path. Sub-metre speckles (`dm` 1–8) often round to ≤1 generated block above sea (or zero) after height/lowland scaling, yet still anchored local shelves and underwater geometry.
2. **Ocean-channel floor hard-coded to sand:** `oceanChannelShape` always returned `Blocks.SAND`, so channel columns over represented ocean ignored the open-ocean sand→dirt/rock seabed stack.
3. **Chunk river-bed smoothing applied to ocean channels:** `smoothRiverBedsInComponents` selected all non-lake water, flattening ocean-channel bowls toward inland-river neighbour rules.
4. **Reach-less river raster became channel-edge seeds incorrectly:** `isOceanChannelCell` required `riverReachIdAt != 0`, so positive river cells without a reach ID stayed wet but not ocean-channel — Pass 4c treated them as open-ocean channel-edge seeds and could paint huge widen radii via wet-cell logic mismatches with `mayCarryOceanChannel`.

### Fix

- **Dry-land seed policy:** `DryLandSeedPolicy` (heightScale + lowlandExtraScale + lowlandCeilingMetres) requires `emergesAboveSea` after the same lowland scaling as coastal `rawSurfaceY`; NODATA/negative never seed; isolated 1-block emergents need a 4-connected emergent neighbour **or** `blocksAboveSea >= 2`. Cached once per `HeightTileWindow` for EDT/`containsAnyLand`; null-window fallback uses the same static predicate.
- **`RiverShape.oceanChannel`:** seventh component; `oceanChannelShape` sets it true with open-ocean sand bed (solid — `enforceWaterColumns` cannot place AIR); `columnStateFor` uses open-ocean sand→dirt/rock for ocean channels; smoothing skips `oceanChannel`; reconstructions preserve lake/oceanChannel where wet. Follow-up `e9687405cf`: `isSteep` ignores submerged ocean samples so deepened shelves do not falsely cliff normal beaches.
- **Mask membership:** with reach ID → full `isBaseWetRiverCell`; without reach ID → exact `riverLayerValue > 0` only. `mayCarryOceanChannel` aligned to represented ocean + stations enabled + (reach ID or positive river layer).

### AI verification & benchmarks

- Focused: `./gradlew test --tests com.ukgeo.worldgen.OceanFloorMicroHeightRegressionTest` → **Passing**.
- No throughput benches claimed for this increment.

### Limitations

- Cave prelim ring search uses `emergesAboveSea` without neighbourhood (speed OK; approximate only).
- Does not redesign beaches, inland rivers, or cave generators beyond the prelim seed tweak.
- Ocean-channel *bed carving* from WG3.3 is superseded by WG3.7 (union floor); WG3.6 mask/seed/beach fixes remain.

## 9i. WG3.7 — River ∪ Represented Ocean as One Floor Body

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Not tested`  
**Commit:** `b652d9f362` (`fix(ukgeo): treat river∪ocean as one floor body (WG3.7)`)  
**Files changed:** `UkGeoChunkGenerator.java`, `RiverChannelOceanRegressionTest.java`, `RiverOceanNodataRegressionTest.java`, `Wg35UnderwaterFormationDiagnosticsTest.java`, `UKGEO_PERFORMANCE_PROGRAM.md`

### Root cause

WG3.3 carved separate river bowls into `KIND_OCEAN` columns wherever the river raster overlapped NODATA / negative bathymetry (`oceanChannelShape` + Pass 4c river-only edge EDT measuring distance to dry land **or open non-channel ocean**). When the river raster fragmented at the mouth, those bowls became chopped underwater finger-like trenches protruding into deep ocean — visible around `(14547,3754)`.

### Fix (owner-required behaviour)

Treat **river ∪ represented ocean as one continuous water body for the floor**:

- `computeSurfaceWaterShape` `KIND_OCEAN` branch always returns `RiverShape.none(oceanFloorY)` — never calls `oceanChannelShape`.
- Removed `oceanChannelShape` / `channelBowlDepth`; overlapping ocean keeps normal `waterFloorY` / open-ocean seabed.
- Pass 4c remapping of ocean-channel→river remains for **inland** bowl edge metrics so landward rivers do not shoal into a 1-block lip at the coast; `mergeBedIntoOpenOcean` still opens inland beds into the sea without a sill.
- Do not paint huge ocean radii as river; WG3.1 ocean classification, WG3.2 caves, WG3.4 beaches, WG3.5/WG3.6 dry-land seeds preserved.

### AI verification

- Focused: `RiverChannelOceanRegressionTest`, `RiverOceanNodataRegressionTest`, related beach/ocean-floor tests, `./gradlew check` / `build`.

## 9j. WG3.8 — Unify Non-Emergent DEM River Overlaps as Ocean

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Not tested`  
**Commit:** `f5ab11a43a` (`fix(ukgeo): unify non-emergent DEM river overlaps as ocean (WG3.8)`)  
**Files changed:** `UkGeoChunkGenerator.java`, `HeightTileWindow.java`, `RiverOceanNodataRegressionTest.java`, `BeachFixtureTest.java` (emergent shoreline heights under production scale), `UKGEO_PERFORMANCE_PROGRAM.md`

### Root cause

In `CombinedWaterField.build()` Pass 1, `isRepresentedOcean()` only covered `NODATA` / `NEGATIVE_BATHY`. River classification ran **before** the late `dm == 0` ocean check, so river reaches over zero DEM became `KIND_RIVER`. WG3.7's no-carve path only applies to `KIND_OCEAN`, so those columns kept inland river bowls. Positive non-emergent samples (failing `DryLandSeedPolicy` emerge / neighbourhood rules, e.g. `dm=3` under production heightScale) could likewise become `KIND_RIVER`. Separately, `computeSurfaceY` only special-cased `NODATA`; positive non-emergent still used `rawSurfaceY` near sea level instead of `waterFloorY`.

### Fix

- Shared `UkGeoChunkGenerator.isEffectiveDryLand` (= HeightTileWindow EDT / `isDryLandSeedSample` emerge + neighbour/islet rules); window path prefers `HeightTileWindow.isDryLandSeedAt` when neighbours are covered.
- Pass 1 after lake: if `!isEffectiveDryLand` → `KIND_OCEAN` (+ ocean-channel **flag** only when river overlaps); river → `KIND_RIVER` only on effective dry land. Removed redundant late `dm == 0` branch. Do **not** change `HeightSampleState.isRepresentedOcean()`; do **not** reintroduce ocean-channel bed carving; Pass 4c inland bowls unchanged.
- `computeSurfaceY`: `NODATA || !isEffectiveDryLand` → `waterFloorY`; emergent dry land keeps `waterSmoothedSurfaceY`.
- `hasHeightData` left as VALID height presence (not redefined as effective land).

### AI verification

- Focused (from `mods/ukgeo`): `./gradlew test --tests '*RiverOcean*' --tests '*OceanFloor*' --tests '*ShoreBeach*' --tests '*BeachFixture*'` → **Passing**.
- Beach fixtures that used sub-emerge DEM (1.0 m / 0.6 m) were raised to emergent 2.0 m shoreline heights so open-coast beaches still have dry-land seeds under the shared WG3.8 predicate.

## 9k. WG4 — Real Bathymetry and Unified Waterbody Floor

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Pending`  
**Commits:** `bc96678d8c` (`feat(ukgeo-tools): EMODnet bathymetry layer aligned to height tiles (WG4)`), `505ac03e56` (`feat(ukgeo): seabed from bathymetry layer, river mouths blend into it (WG4)`)  
**Supersedes:** the WG3.5–WG3.8 distance-generated seabed. No further `DryLandSeedPolicy` / smoothstep / threshold tuning (no WG3.9).

### Source, resolution, coverage

- **Primary:** EMODnet Digital Bathymetry DTM 2024 (doi:10.12770/cf51df64-56f9-4a99-b1aa-36b8d7b743a1), NetCDF tiles **D3, D4, E3, E4**, 1/16 arc-minute (1/960°, ≈115 m N–S). Variables inspected: `elevation` (LAT, NaN = NODATA), `interpolation_flag` (1 = interpolated), `cdi_reference`/`quality_index` (recorded, not used as values). Interpolated cells are kept but softened (Gaussian σ 2 coarse cells, strength 0.75) so they cannot dominate surveyed relief.
- **High resolution:** 107 EMODnet HR DTM archives found by WFS bbox query; **100 used** (EDMO 366: 51, EDMO 42: 48, EDMO 2607: 1), 7 skipped (6 outside the world extent, 1 without NetCDF). 1/64–1/256 arc-minute. Applied coarse→fine with a 12-block smoothstep feather (EDT on a 4×-coarsened validity mask) so there are no HR/DTM seams.
- **Coverage (block counts):** HR 492,866,915; DTM surveyed 1,906,542,085; DTM interpolated 2,588,272,215; procedural fallback 32,009,632; coastal fill 48,896,023; height-layer low ground 21,493,347; no data 451,906,087. Range −2845.0 m … +304.0 m.
- **Licence/terms:** EMODnet open data, attribution required (recorded in the manifest `sources` block).

### Datum transformation

EMODnet elevations are relative to **Lowest Astronomical Tide**; height tiles are ODN. `elevation_common = elevation_LAT + offset(x, z)`, where `offset = CD − OD` is interpolated spatially (IDW, `w = 1/(d² + L²)²`, `L = 20 km`) from **57 NTSLF chart-datum/ordnance-datum port values** (`examples/ntslf_chart_datum_offsets.csv`, Irish ports via OD Belfast = OD Dublin + 2.71 m) on a 64-block grid, sampled bilinearly. Offset range −6.36 … −0.22 m; max distance to a station 515 km. **Uncertainty:** about ±0.3 m within ~20 km of a port; offshore 1–1.5 m (no open VORF-equivalent model). `sea_level_y` remains the single water datum.

### Procedural fallback

Only where neither DTM nor HR nor valid low ground exists. Generated offline from the continuous coarse coastline mask (32-block grid, islands < 3 cells dropped), a broad shelf (EDT slope 1/250, max 120 m) and low-frequency ±3 m detail, faded (σ 6 cells) into known data. No per-pixel runtime distance, no island rings. Marked as source class 4.

### Data format and manifest

- `bathymetry/` — `.r16` int16 little-endian **decimetres**, NODATA −32768, packed as `ukgeo-region-tiles-v1` regions (8×8 tiles), exactly the height-tile grid (`tile_size` 512, 134×196 tiles). Domain: blocks where height is NODATA or < 5 m.
- `bathymetry_source/` — `.u8` source class: 0 none, 1 HR, 2 DTM surveyed, 3 DTM interpolated, 4 procedural fallback, 5 coastal fill, 6 height-layer low ground (copied through where DTM is absent, e.g. Broads/Fens).
- `manifest.json`: **`manifest_version` 2**, `bathymetry` block (`schema_version` 1, unit, scale 0.1, NODATA, vertical datum, domain, region metadata, `source_layer`, `sources`, `datum_transformation`, `processing`, `statistics`). Height layer unchanged. Manifests without the block load exactly as before.
- Command: `ukgeo-tools make-bathymetry-tiles --dtm … --hr-dir … --datum-stations … --manifest … --out …` (wired into `rebuild_uk_world_data_gb.sh` behind `BATHYMETRY_ENABLED`; data fetched by `fetch_emodnet_bathymetry.sh`). `validate-tiles` checks the new layers.

### Runtime integration

- `BathymetryLayer` (new): opens from the manifest (null when absent), uses the shared `TileCache` (`ukgeo.bathymetryTileCacheEntries`, default 96) and `PackedRegionTileReader`; distinguishes `VALID`, `NO_COVERAGE`, `OUT_OF_BOUNDS`, `MISSING_TILE`, `CORRUPT` (warns once). Deterministic world-coordinate sampling, negative coordinates covered by tests.
- Depth→Y: `depth·(0.27 + 0.045·(1 − d/120))` to 200 m, then a C1-continuous asymptote capped at `OCEAN_DEEP_FLOOR_DEPTH` (100 blocks); clamped to `[minY+1, sea−1]`.
- `waterFloorY` returns the bathymetry floor first; `deterministicOceanPrelimY` (caves/aquifers) uses `min(sea−14, bathymetry floor)`.
- **Unified waterbody:** ocean, estuary and river share one floor. In `KIND_OCEAN` ocean-channel columns the river bowl fades over 2–16 blocks from the dry bank: `bed = lerp(oceanFloor, min(oceanFloor, bowlBed), fade)`, water surface at sea level, sand bed. No trench, no abrupt end, no ridge. River metadata, inland bowls, banks, lake planes, beaches, caves/aquifers untouched.

### Removed / bypassed (when the bathymetry layer is present)

- `waterFloorY` legacy nearest-land distance path and `nearestHeightLand` ocean search (≤96 blocks) — bypassed.
- `deterministicOceanPrelimY` ring search — bypassed.
- `sampleMargin()` 96-block ocean search margin → `OUTER_HALO + WATER_EDGE_SMOOTHING_RADIUS` (47).
- WG3.7 "no carve under ocean ∪ river" invariant → replaced by the WG4 mouth blend (`assertMouthBlendsIntoSeabed`).
- Legacy paths remain only for manifests without `bathymetry`.

### AI verification

- Python: `tests/test_bathymetry.py` (tile alignment/seams, monotone gap fill, spatial datum) + config/manifest/tiles tests → Passing. `validate-tiles` → passed.
- Java: `BathymetryLayerTest` (alignment incl. negative coords and states, legacy manifest, monotone bounded mapping), updated `RiverOceanNodataRegressionTest` / `RiverChannelOceanRegressionTest` (mouth blend, centreline continuity, real-GB seam step ≤ 1); full suite 215 tests, 0 failed, 1 skipped; `synthetic_parity` baselines refreshed for `coast_transition` only.
- Dataset site checks (1000×1000): screenshot area floor 59–63 max step 1; Minch 32–37; Irish HR edge 61–63 step ≤ 1; Thames 60–63.

### Build and deploy (2026-12-09)

- `ukgeo-2.11.4.jar` built; `ONLY_UKGEO=1 scripts/deploy-uk-create.sh server` installed it (old JAR in `backups/ukgeo-jar-20261209T011545.141214318Z`); other mods untouched.
- Data: server dataset backed up to `uk_world_data.backup.20261209-010627-pre-wg4` (31 GB); only `bathymetry/` (1.6 GB, checksum-verified), `bathymetry_source/` (20 MB) and `manifest.json` transferred. Server log: `UKGeo bathymetry layer enabled schema=1 manifest_version=2`.
- World: previous world kept as `world.backup.20261209-011551-pre-wg4`; regenerated under the pregen profile; Chunky (sequential, square, concentric, radius 500, quiet 5) — 4225 chunks each: (14782, 3472) 1:57, (14547, 3754) 1:02, (6252, 12318) 2:16, (2023, −5497) 1:26, (−1895, −2623) 4:38. No UKGeo errors.
- Play profile and `server.properties` restored, server restarted and joinable (status ping 1.21.1, RCON `list`).

**Human visual verification: Pending.**

## 9l. WG4.1 — Preserve Lowland River Beds With Bathymetry

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Pending`  
**Commit:** `a8914f0fdf` — `fix(ukgeo): preserve lowland river beds with bathymetry`

### Root causes

1. Preprocessing copied low-ground DEM (`SOURCE_HEIGHT_LAYER`, tidal rivers / sub-ODN marsh) into the seabed elevation; `floorY` clamps positive values to `sea−1`, so those rivers became 1-block-deep water.
2. `CombinedWaterField` Pass 1 and `computeSurfaceY` treated every `!isEffectiveDryLand` column as ocean (WG3.8), so active rivers over non-emergent valid DEM became `KIND_OCEAN` on that floor.
3. `oceanMouthShape` faded the channel by distance to dry land only (gone 16 blocks offshore), flattening wide estuaries.
4. `BathymetryLayer` ignored the `bathymetry_source` provenance.

### Fix

- `BathymetryLayer`: source classes `NONE 0 … HEIGHT_LAYER 6` (match Python), source tiles via the dedicated `bathymetrySourceStorage` (`PackedRegionTileReader`, 1 byte/cell; loose tiles too), `sampleSourceClass`, `isMarineFloorSample`: HR / surveyed / interpolated when the elevation is `VALID`; fallback only when `VALID` and `< 0 dm`; coastal fill, height-layer low ground, none, and missing/corrupt/out-of-bounds/no-coverage never. Without a source layer every `VALID` sample stays marine (WG4 behaviour).
- `bathymetryFloorY` returns `NO_BATHYMETRY` unless the sample is marine (non-marine non-river ocean falls back to the legacy distance floor).
- Pass 1: represented ocean (`NODATA` / `NEGATIVE_BATHY`) → ocean as before; lakes as before; non-emergent DEM → `KIND_OCEAN` (+ ocean-channel flag) only when it has no active river evidence (reach id, baked water Y, wet river cell) or is marine seabed; otherwise the shared river branch (mountain safeguard unchanged) makes it `KIND_RIVER`. Emergent land is never re-classified as ocean by bathymetry.
- `computeSurfaceY`: non-emergent `dm ≥ 0` with active river evidence off marine seabed returns the DEM `rawSurfaceY`, so the inland bowl carves below it; all other non-emergent / NODATA columns keep `waterFloorY`.
- `oceanMouthShape`: bowl from channel edge / half-width / order (`smoothBowlDepth`, lake-mouth blend, `bedUnderPlane`), faded in from the channel edge over `min(0.5·halfWidth, 3)` blocks, `bed = min(oceanFloor, lerp(oceanFloor, channelBed, fade))`. Kept for the whole channel at any distance from dry land; outside the channel the seabed is untouched; never above the marine floor; water at sea level.
- `bathymetry.py` (future builds): domain = height `NODATA` or (`< 5 m` **and** coarse source in HR / surveyed / interpolated / fallback / coastal fill). Low ground without DTM keeps source `height_layer_low_ground` but elevation `NODATA`; open sea inside a low-ground coarse cell is marked fallback. Manifest domain rule and class notes updated. No dataset regeneration needed for the runtime fix.

### AI verification

- Java: `BathymetryLayerTest` (source sampling, marine gating per class, corrupt/missing/OOB, legacy no-source); `RiverOceanNodataRegressionTest` — WG3.8 `zeroDemAndNonEmergentRiverOverlapClassifyAsOceanNotRiver` rewritten as `nonEmergentDemUnderActiveRiverKeepsRiverBowl` (dm 0 / 3 + river → `KIND_RIVER`, `originalSurfaceY` 64, depth ≥ emergent inland bowl; zero DEM without river still ocean), new `heightLayerAndCoastalFillBathymetryDoNotFlattenLowlandRiver` and `marineDtmUnderRiverStaysOceanAndKeepsChannelAcrossWideEstuary` (shore distance ≥ 16, bowl ≥ 2 below DTM floor, off-channel seabed untouched, centreline step ≤ 2). `assertMouthBlendsIntoSeabed` now checks channel membership instead of `shoreDist ≥ 16`. `SyntheticGrid` can write bathymetry + source tiles. Full suite 219 tests, 0 failed, 1 skipped (optional dump); synthetic parity unchanged; real-GB regression (seam step ≤ 1 at `(6279..6289, 12277)`) passing.
- Real GB `(6276..6292, 12277)`: height-layer cells `x 6282–6283` (dm 0/9) now `KIND_RIVER` at Y 55 instead of a `sea−1` floor; the estuary channel stays 5–9 blocks deep, 11–16 blocks from dry land, steps ≤ 1.
- Python: `tests/test_bathymetry.py` + `test_low_ground_without_dtm_keeps_provenance_but_is_not_seabed` → 4 passed.

### Deploy (2026-12-09)

- Runtime-only `ukgeo-2.11.4.jar` (sha256 `92eab119…86aabc`) via `ONLY_UKGEO=1 DO_DATA=0 scripts/deploy-uk-create.sh server` after RCON `save-all flush` + `stop` (0 players). Previous JAR kept in `backups/ukgeo-jar-20261209T092926.145371866Z`.
- World moved to `world.backup.20261209-092933-pre-wg41` (kept); play `server.properties` / `user_jvm_args.txt` saved with the same timestamp.
- Pregen profile (`config/server/pregen/user_jvm_args.txt`, `max-tick-time=-1`, VD 6 / SD 4); Chunky radius 500 sequentially at `(14782,3472)`, `(14547,3754)`, `(6252,12318)`, `(2023,-5497)`, `(-1895,-2623)` → all 4225/4225 chunks. Log: `UKGeo bathymetry layer enabled schema=1 manifest_version=2`, no UKGeo exceptions or bathymetry warnings (cold-cache slow plan/fill WARNs only).
- Play profile restored (`max-tick-time=300000`, VD 10 / SD 8, repo `config/server/user_jvm_args.txt`); server `Done`, RCON `list` 0/15, status ping 1.21.1 OK.

**Human visual verification: Pending.**

## 9m. WG4.2 — Unify Ocean Floors, Component Beaches, Dithered River Bowls

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Pending`  
**Commit:** `537c5b1971`

### Fixes

- **A.** `KIND_OCEAN` always `RiverShape.none(originalSurfaceY)`; removed `oceanMouthShape` / `MOUTH_CHANNEL_FADE_*`. Ocean-channel masks kept for estuary beaches; `mergeBedIntoOpenOcean` still opens inland beds.
- **B.** Beach lake class from 4-connected `KIND_LAKE` component size (≥250 large, ≥25 pond, else none). Tiny local river box sums suppress riverbank sand. `ShoreBeach` pond/riverbank minWidth 0; gap closing requires matching body class.
- **C.** Continuous bowl + world-stable dithered rounding in `RiverChannelForm`; `smoothBowlDepth(..., x, z)`; chunk river-bed smooth max 1 pass.

### AI verification

Focused: `RiverChannelOcean*`, `RiverOceanNodata*`, `Beach*`, `ShoreBeach*`, `RiverChannelForm*`, `RiverWaterPlane*`.

## 9n. WG4 revert — Remove EMODnet Bathymetry Integration

**Implementation:** `Implemented` | **AI verification:** `Passing` | **Human verification:** `Pending`  
**Commit:** `5e366f0475` — `revert(ukgeo): remove EMODnet bathymetry integration`

### Why

The EMODnet seabed (WG4/WG4.1) and the marsh/shelf workarounds that followed it (`6a6424ce62`, `794e5f0903`, `90ec216899`) kept producing shallow marsh sheets, shelf river bowls and provenance special cases. The integration is removed and the ocean floor returns to the pre-WG4 distance-to-land floor.

### Removed

- **Preprocessing:** `src/ukgeo/bathymetry.py`, `fetch_emodnet_bathymetry.sh`, `examples/ntslf_chart_datum_offsets.csv`, `tests/test_bathymetry.py`, the `make-bathymetry-tiles` CLI command, `bathymetry_layers` packing/validation in `tiles.py` / `validate.py`, the `BATHYMETRY_*` keys in `config.yml`, the bathymetry stage of `rebuild_uk_world_data_gb.sh`, and the EMODnet `.gitignore` entries. These files are now identical to their pre-`bc96678d8c` state. OS Terrain, BGS, rivers, lakes and vegetation are unchanged.
- **Runtime layers:** `BathymetryLayer` (+ test), `DrainedLowGround` (+ test) and its `R16HeightTileLayer` / `U8OreTileLayer.tile` / `UkGeoVegetationBiomeSource` hooks, the `TileManifest` bathymetry storages / schema version / `manifestVersion`, and `RuntimeData.bathymetry`.
- **Runtime branches:** `bathymetryFloorY`, `NO_BATHYMETRY`, `isMarineFloorAt`, `nonMarineShelfFloorY`, `shelfWaterFloorY`, `riverMaskEdgeDistance`, `SHELF_CHANNEL_EDGE_REACH`, the shelf bed ramp (`computeShelfBedFloors`, `CombinedWaterField.shelfBedFloorY` and its scratch arrays), the bathymetry shortcuts in `waterFloorY` and the aquifer preliminary floor, and the bathymetry-conditional `sampleMargin`.
- **River/ocean compatibility:** the WG4.1 rule that made an active river over non-emergent, non-marine DEM `KIND_RIVER` with a DEM surface (`hasActiveRiverEvidence`), and the always-false ocean-channel flags (`CombinedWaterField.isOceanChannel`, `RiverShape.oceanChannel` and the planner checks on it). `oceanMouthShape` / `MOUTH_*` were already gone after WG4.2 and `37458e16fb`.

### Restored behaviour

- `waterFloorY` is the only ocean floor: `sea − 2` at the shore, deepening along the smoothstep distance-to-land curve to the deep floor over `OCEAN_FLOOR_SLOPE_RADIUS` (same code as before `bc96678d8c`). The aquifer preliminary floor uses the same land search again.
- `sampleMargin` is `max(WATER_EDGE_SMOOTHING_RADIUS, OCEAN_FLOOR_SLOPE_RADIUS) + …` again, so the full land search is always covered.
- WG3.8 classification: non-emergent DEM and NODATA are `KIND_OCEAN` before any river test, and `computeSurfaceY` gives them the ocean floor. Rivers keep their stations, reaches, width, depth, bowl and banks on emergent valid heightmap only. Over NODATA / represented ocean there is no river bowl, bank or ocean-channel trench (`KIND_OCEAN` → `RiverShape.none`).
- Kept: caves and riverbed/waterbed cave protection, carver resealing, aquifers, inland river bowls and banks (WG4.2 dithered bowls), component beaches, caches and async planning. River tile preprocessing is untouched.

### AI verification

- Java focused suite (`*River*`, `*Ocean*`, `*Bathymetry*`, `*Water*`, `*CaveCleanup*`, `*Coastal*`): 130 tests, 0 failed. Bathymetry-only tests were deleted; `zeroDemAndNonEmergentRiverOverlapClassifyAsOceanNotRiver` (WG3.8) restored in place of the WG4.1 lowland and marsh/shelf tests.
- `BenchmarkFixtureTest` synthetic parity: digests regenerated before and after the change are identical for every workload (vanilla and legacy caves). The committed vanilla baseline already differs from HEAD at `lake_artifact_corridor` (block hash only, plan hash equal), so it was left unchanged.
- Python `ukgeo-tools` tests: 130 passed.
- `./gradlew assemble`: `ukgeo-2.11.4.jar` built. Not deployed.
- Server dataset `bathymetry/` folders are not touched by this change; the runtime ignores the `bathymetry` manifest key.

**Human visual verification: Pending.**

## 9o. P8 — Post-WG throughput reboot

**Implementation:** `In progress` | **AI verification:** `Passing` (baseline recorded) | **Human verification:** `Not tested`  
**Baseline revision:** `a498be025b` (`I AM HAPPY WITH RIVERS`)  
**Constraint:** Output-preserving only — **no worldgen geometry changes**. No deploy. No push.

### Goal

Recover ≥~**10%** warm-cache median throughput on at least one of **synth / estuary / gb** versus the P8 baseline below, with **no >5% regression** on the other two. Prefer estuary or gb wins.

### Baseline harness

Same driver as `/tmp/wg_p8_bench/r1/run_baseline.sh`:

- `JAVA_HOME=$HOME/.jdks/temurin-21.0.11`
- `./gradlew test --tests com.ukgeo.worldgen.BenchmarkFixtureTest.optionalBenchmarkRunner --rerun-tasks --no-daemon`
- `-Dukgeo.runBenchmark=true -Dukgeo.testShowStdout=true -Dukgeo.detailedPerfMetrics=true`
- `-Dukgeo.noiseCaveMode=vanilla -Dukgeo.asyncChunkPlanning=false`
- Workloads: synth (built-in), estuary (`benchmarkDataRoot=…/uk_world_data_gb`, `benchmarkWorkload=estuary`), gb (same root, `benchmarkWorkload=gb`)
- Cold repeats 3 (gb cold 1); warm repeats 3
- Artifacts: `/tmp/wg_p8_bench/r1/{synth,estuary,gb,gb_vanilla,gb_off,gb_legacy}.log`

### Warm-cache median throughput (c/s)

| Workload | Warm r1 / r2 / r3 | **Median** | Notes |
|---|---|---|---|
| synth | 110.39 / 105.42 / 109.33 | **109.3** | 16 chunks |
| estuary | 182.62 / 184.23 / 182.17 | **182.6** | 180 chunks |
| gb | 77.77 / 90.37 / 101.30 | **90.4** | 13 chunks; high run-to-run noise |

### GB cave-mode comparison (warm median, same harness)

| `noiseCaveMode` | Warm median (c/s) | Log |
|---|---|---|
| vanilla | **~107** (`87.02 / 108.29 / 107.49` → 107.49) | `gb_vanilla.log` |
| legacy | **~102** (`101.97 / 121.23 / 77.01` → 101.97) | `gb_legacy.log` |
| off | **~152** (`144.22 / 151.66 / 161.21` → 151.66) | `gb_off.log` |

Caves remain costly on GB tall terrain; vanilla ≈ legacy at this revision (FastKernel path). Off is ~+42% vs vanilla median — upper bound if cave work were free.

### Ranked warm hotspots (from detailed metrics)

1. **Vanilla cave grid + interp + aquifer write** — estuary warm: `gridMs≈126`, `interpMs≈120`, `noiseEvals≈395k`; GB warm: `avgNoiseCave≈3.5–5.4 ms/chunk`. Dominant wall time on all three workloads when caves are on.
2. **Carver water-column enforce** — estuary warm `carverEnforceMs≈123` across 180 chunks (post-carve `enforceWaterColumns`).
3. **Ocean-floor land EDT / seed build** — estuary warm `oceanMs≈58–60` with `oceanProbes=0` (EDT path); `oceanRefines=36904`. Per-chunk `HeightTileWindow` rebuilds seeds+EDT.
4. **Shore-smooth water lattice** — estuary `landProbes(shoreSmooth)=3,247,834`, `landMs≈12` warm; cold beach/field build also heavy.
5. **Vein2 / stray cleanup** — estuary warm `vein2Ms≈41`, section palette skips already active.

### Candidate output-preserving wins (queue)

| Priority | Change | Status | Files |
|---|---|---|---|
| P8.1 | `HeightTileWindow` EDT/seed single-flight (build inside `synchronized`) | Done | `HeightTileWindow` |
| P8.2 | Skip ocean-floor EDT/seed when no `dm≤0` / NODATA columns call `waterFloorY` (`mayNeedOceanFloorSlope`) | Done | `HeightTileWindow` |
| P8.3 | Shore identity early-outs (`h<=1` or `h>=39`) without `nearestHeightWater` | Done | `RiverBankFit`, generator |
| P8.4 | Lattice+refine-equivalent shore-water field (coarse per-phase EDT + lazy box refine). **Not** exact water EDT — exact changes `shoreSurfaceY` | Reverted (estuary regression) | `HeightTileWindow`, generator |
| P8.5 | 0.0-ULP FastKernel `wy<=-64` bottomDelta short-circuit | Done (`edb07dbdb7`) | `VanillaCaveSampler` |
| P8.6 | Carver water-column enforce: section-skip solid search + flood early-out / section water seeding / sized BitSet; FastKernel `wy>=-40` botGrad=1.0 path (0.0-ULP) | Done | `ChunkTerrainPlanner`, `VanillaCaveSampler` |

### First win — identity early-outs + ocean-floor skip + cave bottom short-circuit (P8.1 + P8.2 + P8.3 + P8.5); P8.4 reverted

**Constraint:** output-preserving. Exact Euclidean water EDT was prototyped and **rejected**: off-lattice water and refine-box misses change `RiverBankFit.shoreSurfaceY` vs step-4 + local box refine (random trials frequently differ). A lattice+refine-equivalent amortized shore-water field (P8.4, `4327cb7f26`) was also tried and **reverted**: fair re-bench showed estuary warm −14.7% with `landMs` ~2× (coarse EDT × step phases per window). Amortize matched stepped-lattice synthetic digests; it was dropped for estuary throughput, not parity.

**Implementation (kept):**
- `RiverBankFit.shoreSurfaceYAlwaysIdentity`: skip probes when `heightAboveSea <= 1` or `>= 39` (proven identity for all distances).
- `HeightTileWindow.mayNeedOceanFloorSlope` / `anyOceanFloorQueryState`: skip ocean-floor seed+EDT when the window has no NODATA/`dm<=0` samples (P8.2).
- Land/ocean EDT builds stay inside `synchronized` after null check (P8.1).
- `VanillaCaveSampler`: `wy<=-64` returns `bottomDelta` without density eval (0.0-ULP; P8.5).
- Shore-smooth water remains on stepped lattice + local box refine (no window field call site).

**Fair warm-cache medians** (`vanilla`, `async=false`, same flags as r1; identity + ocean skip + NO amortize + cave short-circuit at `/tmp/wg_p8_bench/r8` vs `/tmp/wg_p8_bench/r1`):

| Workload | Baseline median (c/s) | After win median (c/s) | Δ |
|---|---|---|---|
| synth | 109.33 | **131.15** (`131.15` / `126.65` / `142.64`) | **+20.0%** |
| estuary | 182.62 | **178.02** (`178.02` / `183.56` / `168.33`) | **−2.5%** (within 5%) |
| gb | 90.37 | **106.53** (`90.15` / `107.7` / `106.53`) | **+17.9%** |

Estuary counters (warm): `landProbes` ~`1.32M` (not 0), `landEarlyOuts` `45672`, `landMs` ~5–6 ms. Focused tests: `RiverBankFitTest`, `BenchmarkFixtureTest`.

### Second win — carverEnforce section skips + flood early-out + FastKernel wy≥−40 (P8.6)

**Constraint:** output-preserving (identical water/flood when water exists; 0.0-ULP FastKernel vs clampedMap path).

**Implementation:**
- `ChunkTerrainPlanner.enforceWaterColumns`: skip air-/fluid-only sections when scanning for solid contact under planned water; skip `floodSurfaceConnectedCaves` when the chunk has no planned water and `region == null`.
- `floodSurfaceConnectedCaves`: early-out when no planned ceiling and no region; size `BitSet` to planned water band (+32 when region can raise scannedTop); seed planned-water columns only through sections that `maybeHas` water; skip dry-column neighbor seeding when the chunk has no planned water.
- `VanillaCaveSampler.StandardOverworldFastKernel`: when `wy >= -40`, use literal `botGrad = 1.0` multiply form (skip `clampedMap`); still not `return topSlid` (not bit-identical for `bottomDelta=0.4`).

**Fair warm-cache medians** (`vanilla`, `async=false`, same flags as r1; `/tmp/wg_p8_bench/r10` vs `/tmp/wg_p8_bench/r1`; secondary vs r8):

| Workload | r1 median | r8 median | r10 median (c/s) | Δ vs r1 | Δ vs r8 |
|---|---|---|---|---|---|
| synth | 109.33 | 131.15 | **154.40** (`152.50` / `154.40` / `174.88`) | **+41.2%** | +17.7% |
| estuary | 182.62 | 178.02 | **197.59** (`198.70` / `197.59` / `192.22`) | **+8.2%** | +11.0% |
| gb | 90.37 | 106.53 | **90.24** (`83.10` / `90.24` / `94.79`) | **−0.1%** | −15.3% (noisy; within r1 band) |

Estuary warm `carverEnforceMs` ~`128→85` (−34%). Focused tests: `CaveCleanupPaletteTest`, `VanillaCaveSamplerTest`, `RiverBankFitTest`.

**In-game relevance:** carverEnforce runs on every AIR carve with a live `WorldGenRegion` — section-skip solid search helps ocean/river columns on the play JVM; flood early-out for fully dry chunks still pays neighbor-edge seeding when `region != null`. Cave grid/interp remain the dominant wall; cold GB still dominated by tile inflate. Do not redeploy from this agent.

### Status record

- Implementation: `Implemented` (bar met: ≥10% synth warm cumulative vs r1; P8.6 adds estuary +8.2% with no >5% regression; P8.4 reverted)
- AI verification: `Passing` for baseline + first win (`/tmp/wg_p8_bench/r8`) + P8.6 (`/tmp/wg_p8_bench/r10`)
- Human verification: `Not tested`
- Commit(s): docs baseline `c8003239de`…; P8.5 `edb07dbdb7`; P8 keep/revert `2ad0bc20cc`; P8.6 `86e1e046957a4359f2bcbea044446a1886df0342`
- Remaining risks: GB warm median remains noisy; cave grid/interp + ocean EDT still large; cold path largely unchanged

**Human verification: Not tested.**

## 10. P6 — Conditional offline/derived GIS fields

**Priority:** Deferred until profiling proves runtime searches remain important after P1/P2.  
**Dependency:** A measured residual hotspot and an approved data-versioning plan.  
**Indicative audit estimates:** 10–60 minutes of bake-kernel work for selected fields in preliminary estimates; this excludes full pipeline integration, data I/O, validation, packaging and review. Do not treat those as delivery estimates.

### P6 objective

Only move work offline when the new field can exactly represent the existing runtime behaviour, or when the owner explicitly approves a documented geography change. Every derived field must be optional and fingerprinted so older bundles remain valid.

### P6.1 Distance to land/ocean

Candidate from audit:

- A sparse 1-block distance field, possibly U8 half-block capped at 96 wet / 16 land, or U16 squared distance for exact integer geometry.
- The audit estimated a dense U8 field at 6.38 GiB raw and U16 at 12.75 GiB raw; sparse packed size depends on coastal coverage.

Requirements:

- First implement exact runtime short-circuits in P1.4.
- Do not assume a Euclidean EDT is equivalent to the current phased coarse-probe/refinement algorithm.
- If exact old answers are to be baked, bake the old algorithm's answer with all its phase, raw-height and refinement semantics.
- Include height/source fingerprint, algorithm version, resolution, encoding, caps, nodata and halo/invalidation metadata.
- Use edge-padded/correctly read neighbouring tile halos; test tile edges/corners and dataset boundaries.
- Preserve runtime fallback for old bundles.

### P6.2 Effective lake coverage/edge/plane

Potential multi-resolution design from audit:

- 4-block source cells for membership/plane ownership.
- 1-block rounded edge distances only where needed.
- U16 plane data at 4-block resolution has an approximate 816 MiB dense raw ceiling; sparse size must be measured.

Requirements:

- Encode effective-lake artefact rules, rounded ownership and valid-height masking.
- Preserve equal-distance tie order and lower-decile plane semantics.
- Local edge updates can invalidate a halo; source membership or plane changes may invalidate an entire component.
- Fingerprint source rasters and generator settings.
- Keep `LakeSurface` fallback for older bundles.

### P6.3 Woodland boundary

Do not replace the current woodland logic with a plain Euclidean EDT. The audit describes a Chebyshev ring and demotion-class vote, with runtime forest expansion.

Requirements:

- Implement the bounded quart X/Z cache in P2 first.
- If still justified, preserve ring phase and demotion-class voting exactly.
- Include the 48-block invalidation halo reported by the audit, revalidated against current code.
- Add source/config fingerprints and old-bundle fallback.

### P6.4 Highland smoothing/derivatives

Defer. The audit found the current highland average uses only 25 strided taps when enabled and can share raw-height results per window. A baked rounded mean or a slope based on raw DEM may not equal the planner's shaped/despiked-centre calculation. Do not add this field merely to replace cheap arithmetic.

### P6 acceptance criteria

- [ ] Residual runtime hotspot demonstrated by profiling.
- [ ] Field is either proven equivalent to existing output or explicitly approved as a geography change.
- [ ] Manifest metadata includes algorithm, source/config fingerprints and encoding.
- [ ] Old bundles retain correct fallback behaviour.
- [ ] Full tile-edge, seam, sparse/default, nodata and incremental invalidation tests pass.
- [ ] Runtime memory, disk footprint, bake cost and actual speedup are measured.

**P6 status record**

- Implementation: `Deferred`
- AI verification: `Not run`
- Human verification: `Not tested`
- Commit(s): —
- Proposed field and evidence: —
- Owner approval for output change, if any: —

---

## 11. P7 — Block-writing experiments (separate, low priority)

**Priority:** Deferred unless profiling finds block application is still significant after P1–P3.  
**Audit evidence:** Initial terrain and ore paths already use `FAST_SECTION_WRITES`; historical apply timing was around 6.8 ms in the older run and around 4.6 ms in the slow-fill sample.

### P7 objective

Avoid spending time rewriting a path that is not currently the largest measured bottleneck. Preserve NeoForge-specific behaviour and all stage-visible chunk metadata.

### Requirements

- First test whether the existing section writer's water-repair paths can safely reuse the same section cursor/cache without changing block semantics.
- Cave writes and vein stripping currently use `ChunkAccess.setBlockState`; this can perform heightmap/lighting work depending on stage. Do not replace it with raw palette mutation without proving every required side effect.
- `LevelChunkSection.setBlockState` still updates section counts in the current fast path; verify deployed NeoForge behaviour and modded empty-state handling.
- Bulk uniform-section fill is a separate experiment only for sections proven uniform before ores/carvers and excluding bedrock patterns, geological variants, water changes and pre-existing content.
- Validate palette contents, non-air/fluid counts, heightmaps, dirty state, lighting, fluid post-processing, biome palettes, save/reload and integration with Create/Aeronautics/Sable.
- Benchmark stage-specific apply time and total FULL throughput; do not accept a microbenchmark-only improvement that worsens actual chunk generation.

**P7 status record**

- Implementation: `Deferred`
- AI verification: `Not run`
- Human verification: `Not tested`
- Commit(s): —
- Evidence justifying experiment: —

---

## 12. R1 — Diagnose and resolve aircraft rubberbanding

**Priority:** Parallel measurement track; do not assume it is caused by world generation.  
**Dependencies:** P0 endpoint instrumentation and an aircraft/client test harness.  
**Objective:** Identify whether corrections are caused by generation latency, ticket/readiness timing, server tick stalls, Sable physics/networking, packet delivery, or client-side chunk availability.

### R1.1 Required controlled comparison

Use the same:

- Aircraft and configuration.
- Pilot/client machine and client settings.
- Server hardware, server configuration and mod/JAR hashes.
- Flight direction, altitude, speed and duration.
- Network path where practical.

Perform at least these tests:

1. **Pre-generated route:** fly a route whose chunks are already generated, FULL and available before takeoff.
2. **First-visit route:** fly an equivalent route over unsaved terrain at the same speed.
3. **No-aircraft generation test:** submit a synthetic chunk demand trace at the same rate without aircraft physics.
4. **Aircraft with server generation throttled/paused only if a safe test harness exists:** use this to isolate network/physics effects, not as a production setting.
5. **Walking baseline:** compare normal walking over existing chunks and fresh terrain.

Do not compare unrelated routes with different mountains, water, structures or network conditions and attribute the difference to generation.

### R1.2 Shared timeline

Record timestamps for:

- Aircraft position/velocity and each rubberband/correction event.
- Sable physics step and tick duration if accessible.
- Server tick duration/MSPT and TPS.
- Chunk request/ticket issue.
- Generation stage start/completion and FULL promotion.
- Chunk send/packet batch and client acknowledgement/availability where possible.
- Network latency, packet loss and retransmission if available.
- Client frame/tick stalls and missing chunk visibility if available.

Sable was reported to use two physics substeps per tick and to attempt UDP; validate this against the currently deployed code/version before relying on it. The UKGeo `PERF` counters alone cannot explain Sable correction behaviour.

### R1.3 Interpretation guide

- Rubberbanding on pre-generated routes points away from terrain generation and toward tick/physics/network/client causes.
- Rubberbanding only on fresh terrain, aligned with queue growth and delayed FULL/client-ready chunks, supports a generation/readiness cause.
- Rubberbanding when MSPT spikes but chunks are ready suggests server tick scheduling or another mod's tick work.
- Rubberbanding with low MSPT and ready chunks suggests physics/network/client issues.
- If chunks become FULL promptly but client-ready latency is high, investigate send queue, compression, network bandwidth and client handling.
- If chunks are generated but not ready before arrival, compare prefetch lead and ticket scheduling with actual aircraft velocity.

### R1.4 Acceptance criteria

Initial proposed targets from the audit; treat as targets to validate with the owner, not already achieved facts:

- Walking: no generation-attributable correction; p95 MSPT ≤40 ms and p99 ≤50 ms under the defined walking workload.
- One aircraft: sustain corresponding cardinal/diagonal demand without a rising one-minute queue trend; proposed p99 request-to-client-ready ≤2 seconds and at least one second of ready lookahead in steady state.
- Several aircraft: start with three concurrent aircraft on disjoint and overlapping routes; four is a stretch. No persistent late-player disadvantage.
- Long pre-generation: first milestone of at least 25% higher sustained FULL throughput on the same trace without worse p99 or late queue/heap/GC deterioration.

A successful chunk-generation benchmark alone does not satisfy R1. Human confirmation of aircraft behaviour is required.

**R1 status record**

- Implementation: `Not started`
- AI verification: `Not run`
- Human verification: `Not tested`
- Commit(s): —
- Route/test setup: —
- Pre-generated route result: —
- First-visit route result: —
- Timeline/report: —
- Human confirmation: —

---

## 13. Benchmark acceptance and release gates

### 13.1 Minimum comparison matrix

Every performance release should be measured against the immediately preceding `main` commit using the same test setup.

| Scenario | Required cases | Main measurements |
|---|---|---|
| Baseline terrain | Flat/lowland, mountain, mixed | FULL/s, stage times, queue, allocations |
| Water | River, lake, coast, offshore/ocean | Water subphase time, probe counts, output parity |
| Cave | Dry, wet, tall, ore-rich, cave-heavy | Per-pass reads/writes/time, cave parity |
| Biome | Woodland, coast, mountain, river, sulfur, underground | BIOME stage, allocations, all-Y palette parity |
| Data | Cold tile load, warm cache, missing/default, corrupt input | Physical I/O, decode, waits, memory, parity |
| Flight | Pre-generated and fresh route, cardinal and diagonal | Request-to-FULL, request-to-client-ready, correction events |
| Multiplayer | 2–3 disjoint and overlapping aircraft; 4 stretch | Per-player fairness, queue trend, useful prefetch lead |
| Long pregen | 30–60 minutes fixed trace | Sustained FULL/s, p95/p99, heap/GC trend |

### 13.2 Acceptance thresholds

Use these as programme targets, subject to owner confirmation and the actual baseline:

- First milestone: at least **25% higher sustained FULL-generation rate** on the same fixed pre-generation trace, without worse p99 or late queue/heap/GC deterioration.
- No output-preserving stage may introduce a difference in pinned generated output.
- One-aircraft flight must sustain the measured demand for the selected geometry/speed, with no steadily growing one-minute queue trend.
- For the flight corridor, target p99 request-to-client-ready ≤2 seconds and at least one second of ready lookahead during steady-state flight.
- Three concurrent aircraft are the initial multiplayer target; test both disjoint and overlapping routes. Four aircraft is a stretch target.
- Walking regression target: p95 MSPT ≤40 ms and p99 ≤50 ms under the agreed controlled walking workload.
- If the hardware cannot meet cold-route demand, publish a sustainable speed/player envelope and quantify the effect of pre-generating common corridors. Do not disguise the limit by slowing the aircraft or lowering the benchmark workload without reporting it.

### 13.3 Revert criteria

Revert or disable a change if any of the following occurs:

- Pinned output parity fails for an output-preserving task.
- Queue p95/p99, FULL throughput, MSPT or memory/GC materially regresses without a documented accepted trade-off.
- A player is starved or receives worse chunk readiness under multiplayer load.
- Old bundles fail to load or missing data silently produces incorrect geometry.
- A cache is unbounded, leaks across worlds or retains excessive memory.
- A generation future can remain incomplete, be completed twice or execute on an unsafe thread.
- A test only passes because it reused previously generated chunks or omitted a generation stage.

---

## 14. Suggested commit sequence

This is the intended sequence, not a requirement to combine every subtask into a fixed number of commits.

| Order | Suggested commit | Scope |
|---|---|---|
| 1 | `perf(ukgeo): add generation queue and stage metrics` | P0 queue and stage instrumentation |
| 2 | `test(ukgeo): add reproducible chunk benchmark fixtures` | P0 fixture/workload harness and baseline documentation |
| 3 | `perf(ukgeo): skip unused nearest river coordinate scan` | P1.1 |
| 4 | `perf(ukgeo): build river fallback index lazily` | P1.2 |
| 5 | `perf(ukgeo): prune exact lake and shore searches` | P1.3/P1.4, only if independently verified |
| 6 | `perf(ukgeo): reuse biome surface classification by column` | P2 |
| 7 | `perf(ukgeo): skip irrelevant cave cleanup sections` | P3.4 |
| 8 | `perf(ukgeo): reduce cave interpolation and aquifer work` | P3.5/P3.6, separate commits if possible |
| 9 | `perf(ukgeo): bound and reuse cave worker scratch` | P3.7, only if JFR supports it |
| 10 | `data(ukgeo): add lossless packed river layer support` | P4.2; keep geometry unchanged |
| 11 | `perf(ukgeo): improve measured tile cache miss path` | P4.4, only if supported by measurements |
| 12 | `perf(ukgeo): measure and tune planner worker scheduling` | P5 |
| 13 | `perf(ukgeo): improve measured aircraft prefetch fairness` | P5.2/P5.5, only if the flight trace supports it |

Do not create a commit merely to match this table if a task is not justified. Do not bundle P4.3 geography repair, P6 derived fields or P7 writer redesign into one of the output-preserving commits.

---

## 15. Human verification checklist

The AI agent maintains the code and automated-test state. A human must perform and explicitly confirm the following items before the programme is described as fully verified.

### 15.1 Performance behaviour

- [ ] P0 — Review baseline report and confirm the benchmark corresponds to the intended server configuration and exact active dataset.
- [ ] P1 — Inspect river, lake and coastal test locations in a fresh disposable world; confirm no visible changes to banks, water levels, lake edges or chunk seams.
- [ ] P2 — Inspect woodland edges, biome transitions, mountains, coasts, river biomes, sulfur regions and underground biome selection.
- [ ] P3 — Inspect caves in dry, wet, mountain and ore-rich terrain; confirm no unexpected cave openings, fluid changes, ore exposure or seams.
- [ ] P4 — Test the repacked bundle in a disposable server and compare generated rivers against the active-data baseline. Do not deploy before this check.
- [ ] P5 — Test at least one and then three aircraft on fixed fresh routes; inspect whether chunks are ready ahead of the aircraft and whether any player is disadvantaged.
- [ ] R1 — Compare the same aircraft on a pre-generated and a first-visit route and report whether rubberbanding persists.

### 15.2 Human sign-off record

| Item | Human tester | Date | Server/client/data revision | Result | Notes |
|---|---|---|---|---|---|
| P0 benchmark review | — | — | — | Not tested | — |
| P1 water visual parity | — | — | — | Not tested | — |
| P2 biome visual parity | — | — | — | Not tested | — |
| P3 cave visual parity | — | — | — | Not tested | — |
| P4 dataset parity | — | — | — | Not tested | — |
| P5 multiplayer flight | — | — | — | Not tested | — |
| R1 rubberbanding diagnosis | — | — | — | Not tested | — |
| WG1 river bowls & river/lake intersections | — | — | `99198ee9c6` | Not tested | Inspect disposable GB world at `(-732,-188)`, `(-195,333)`, `(668,-240)`, `(283,158)`, `(285,52..74)`, `(-375,450)` |
| WG2 vanilla Caves & Cliffs (cheese/spaghetti/noodle/aquifers/lava, rivers/lakes intact, no peak scalping) | — | — | d2389191821d | Not tested | Fresh disposable world: dry hills, tall peaks (`Y>240`), river/lake floors, coast, cliffs; confirm entrances/noodles/pillars/lava lakes; no surface fluid leaks; compare `-Dukgeo.noiseCaveMode=legacy` |
| WG3.1 river/ocean NODATA & estuary mouths | — | — | `ec6b4e782b` | Not tested | Fresh disposable GB world: inspect `(2023, -5497)` tidal estuary, `(6252, 12318)` broad estuary + coastal lake, and `(-1895, -2623)` inland river control; confirm flat `Y=64` river-to-sea mouth transitions, no raised estuary sandbars/lips, and intact coastal beaches/cliffs |
| WG3.2 coastal cave & aquifer boundaries | — | — | `70fd3ce039` | Not tested | Fresh disposable GB world along steep sea cliffs, beaches, estuaries, and nearshore/deep ocean floors: confirm flooded sea caves meet ocean smoothly at `Y=64` with no dry air trench or 1-block waterfall step, dry/lava caves under seabed keep solid 6-block roofs, and dry cliff faces above `Y=64` have no fluid leaks |
| WG3.3 river channel depth through ocean/NODATA | — | — | `2e5997bac3` | Not tested | Superseded for ocean-overlap floors by WG3.7; inland bowls still apply. Historic intent: estuary bowls over NODATA — replaced by union-floor behaviour |
| WG3.4 natural variable-width beaches | — | — | `bf2ee8c018` | Not tested | Fresh disposable GB world: same sites plus `(-7748,11206)`; confirm sand varies in width along coasts, lakes, ponds and riverbanks, no one-block strips or grass islands, no sand on cliffs/rocky slopes, no seams at chunk borders, LOD (Distant Horizons) matches near terrain |
| WG3.5 exact ocean-floor land distance | — | — | `a619b44974` | Not tested | Fresh disposable GB world at `(14547,3754)` / `(14588,3718)`: confirm no geometric underwater towers/terraces beside VALID micro-heights in NODATA ocean; riverbeds and open-ocean depth otherwise unchanged |
| WG3.6 dry-land seeds & ocean-channel consistency | — | — | `ce0fbcfd7f` | Not tested | Fresh disposable GB world at `(14547,3754)` / estuary mouths: confirm micro DEM speckles do not create local ocean shelves; ocean-channel beds match open-ocean sand→dirt/rock (not continuous sand); inland rivers unchanged |
| WG3.7 river ∪ ocean one floor body | — | — | `b652d9f362` | Not tested | Fresh disposable GB world at `(14547,3754)` / estuary mouths: confirm no chopped underwater river-trench fingers into NODATA ocean; continuous shelf into deep sea; inland river bowls and genuine islands/coastlines intact |
| WG3.8 non-emergent DEM river overlaps as ocean | — | — | `f5ab11a43a` | Not tested | Fresh disposable GB world at estuary mouths / tidal flats with dm≈0 or sub-metre DEM under river raster: confirm continuous ocean floor (no river trench), inland emergent rivers unchanged |
| P8 post-WG throughput reboot | — | — | `a498be025b` baseline + P8 first win (`2ad0bc20cc8522df41b3fee3e15f5a3c981e473b`) + P8.5 `edb07dbdb7` | Not tested | Confirm r8 warm medians (synth +20.0% / estuary −2.5% / gb +17.9%; no amortize); spot-check estuary shore + GB peaks for visual parity; P8.4 reverted |

The AI agent may fill the revision and attach test instructions/results, but must leave the human tester/result fields unchanged until the human supplies the outcome.

---

## 16. Current known risks and explicitly separate issues

These are not automatic implementation tasks. Track them separately and only act when the relevant evidence/approval exists.

1. **River width/distance data inconsistency:** missing loose nearest-width tiles and differing packed values. Requires a versioned data-integrity/geography proposal.
2. **Aircraft rubberbanding cause:** not proven by the historical generation logs. Requires controlled pre-generated/fresh route comparison and shared timeline.
3. **Planner queue backlog:** slow-only sample shows severe queue wait, but the queue's full-load distribution and cause need new telemetry.
4. **Plan eviction:** potentially risky map-trimming policy, but the audit did not observe an actual damaging eviction. Instrument before redesign.
5. **Sable/network/client delivery:** not measured by UKGeo counters. Keep separate from generator throughput.
6. **Optional optimisation mods:** C2ME, Noisium, Lithium and ModernFix were noted as candidate-compatible releases in the audit, but metadata is not proof of compatibility with the complete modpack. Test one at a time in an isolated copy only after the native UKGeo measurements are understood.
7. **New offline fields:** may reduce runtime probes but add bake, storage, invalidation and compatibility costs. No field should be added just because an EDT is available.
8. **Bulk block writing:** the initial terrain writer is already optimised; further writer work is low priority until fresh profiling says otherwise.
9. **WG2 GB cave throughput:** vanilla Caves & Cliffs on tall GB terrain remains below the 90% same-session `LEGACY` throughput target despite FastKernel/aquifer/interp opts; prefer `noiseCaveMode=legacy` for bulk GB pregen until further measured wins land. Do not treat synthetic ≥90% as Chunky/live FULL proof.

---

## 17. Change log

Append newest entries at the top. Every code commit for this programme should have a matching entry.

| Date | Commit | Work item | Summary | AI verification | Human verification |
|---|---|---|---|---|---|
| 2026-12-16 | `86e1e046957a4359f2bcbea044446a1886df0342` | P8.6 carverEnforce + FastKernel | Section-skip solid contact + flood early-out/section water seeding/sized BitSet; `wy>=-40` botGrad=1.0 FastKernel path. Fair warm vs r1 at `/tmp/wg_p8_bench/r10`: synth `109.33→154.40` (+41.2%), estuary `182.62→197.59` (+8.2%), gb `90.37→90.24` (−0.1%); estuary `carverEnforceMs` ~128→~85. | Passing (`CaveCleanupPaletteTest`, `VanillaCaveSamplerTest`, `RiverBankFitTest`, r10 benches) | Not tested |
| 2026-12-16 | `edb07dbdb7` | P8.5 FastKernel | 0.0-ULP `wy<=-64` → `bottomDelta` short-circuit in `StandardOverworldFastKernel.evalMainCorner` (skips density when botGrad is 0). | Passing (`VanillaCaveSamplerTest`) | Not tested |
| 2026-12-16 | `2ad0bc20cc8522df41b3fee3e15f5a3c981e473b` | P8.1+P8.2+P8.3 keep; P8.4 revert | Keep shore identity early-outs, ocean-floor skip (`mayNeedOceanFloorSlope`), EDT single-flight sync, and P8.5 cave short-circuit; drop estuary-regressing lattice shore-water field (P8.4). Fair warm medians vs r1 at `/tmp/wg_p8_bench/r8`: synth `109.33→131.15` (+20.0%), estuary `182.62→178.02` (−2.5%), gb `90.37→106.53` (+17.9%); estuary `landProbes` ~1.32M, `landEarlyOuts` 45672, `landMs` ~5–6 ms. | Passing (`RiverBankFitTest`, `BenchmarkFixtureTest`, r8 benches; baselines refreshed in this commit to match post-`a498be025b` geometry — P8 keep/revert is digest-neutral vs stepped lattice) | Not tested |
| 2026-12-16 | `4327cb7f26909d69b068a23f4734c85a292a209a` | P8.4 shore-water amortize (superseded) | Lattice+refine-equivalent shore-water field landed then superseded/reverted after fair re-bench: estuary warm −14.7% / `landMs` ~2× (amortize matched stepped-lattice synthetic digests). Historical claimed r8 numbers (synth +27% / estuary −1.8% / gb +13%; `landProbes→0`) described the amortize build, not the kept win. Exact water EDT rejected (changes `shoreSurfaceY`). | Passing (then reverted) | Not tested |
| 2026-12-16 | `c8003239de` | P8 baseline | Recorded post-WG throughput reboot baseline at `a498be025b`: warm medians synth `109.3` / estuary `182.6` / gb `90.4` c/s (`vanilla`, `async=false`, `/tmp/wg_p8_bench/r1`); GB cave-mode comparison (vanilla≈107, legacy≈102, off≈152); ranked hotspots; human verification Not tested. | Passing (baseline logs parsed) | Not tested |
| 2026-12-12 | `5e366f0475` | WG4 revert (Remove EMODnet bathymetry) | Removed bathymetry preprocessing, `BathymetryLayer`, `DrainedLowGround`, marsh/shelf floors and WG4.1 lowland/ocean-channel river special cases; ocean floor is the pre-WG4 distance-to-land `waterFloorY` again; rivers only on emergent valid heightmap. Not deployed. | Passing (130 focused Java tests, 130 Python tests, parity digests unchanged, assemble) | Pending |
| 2026-12-12 | `537c5b1971` | WG4.2 (Ocean floors / component beaches / dithered bowls) | No ocean-channel trench; lake beaches by component size; dithered inland bowls; 1-pass bed smooth. | Passing (focused) | Pending |
| 2026-12-09 | `a8914f0fdf` | WG4.1 (Lowland river beds with bathymetry) | Source-class-gated seabed (`isMarineFloorSample`); active rivers over non-emergent non-marine DEM stay `KIND_RIVER` with DEM surface; ocean-channel bowls follow channel geometry across wide estuaries; preprocessing stops copying low ground into seabed. Runtime-only; deployed, fresh world pregen at 5 sites (r500). | Passing (219 Java tests, Python bathymetry tests) | Pending |
| 2026-12-09 | `bc96678d8c`, `505ac03e56` | WG4 (Real bathymetry, unified waterbody floor) | EMODnet DTM 2024 + 100 HR DTMs with spatial LAT→ODN into `bathymetry/*.r16` (manifest v2, source layer); runtime seabed from `BathymetryLayer`, legacy distance seabed bypassed; river mouths blend into seabed. Deployed with data; world regenerated at 5 sites. | Passing (215 Java tests, Python bathymetry tests, validate-tiles, Chunky 5×4225 chunks) | Pending |
| 2026-12-08 | `f5ab11a43a` | WG3.8 (Non-emergent DEM ∪ river → ocean) | Shared `isEffectiveDryLand`; Pass 1 classifies non-emergent before river as `KIND_OCEAN`; `computeSurfaceY` uses ocean floor for non-emergent; zero/micro DEM river overlaps no longer `KIND_RIVER` carve. | Passing (focused RiverOcean/OceanFloor/ShoreBeach/BeachFixture) | Not tested |
| 2026-12-08 | `b652d9f362` | WG3.7 (River ∪ ocean one floor) | Stop carving ocean-channel river bowls into represented ocean; `KIND_OCEAN` always uses open-ocean `waterFloorY`; removes chopped estuary trench fingers while preserving inland bowls and WG3.1–3.6 invariants. | Passing (`RiverChannelOceanRegressionTest`, `RiverOceanNodataRegressionTest`, beach/ocean-floor/cave focused, `check`/`build`) | Not tested |
| 2026-12-08 | `ce0fbcfd7f` + `e9687405cf` | WG3.6 (Dry-land seeds & ocean channels) | Land EDT/`nearestHeightSample` seeds only emergent dry land (+ neighbour/islet rule); `RiverShape.oceanChannel` open-ocean seabed + skip river-bed smooth; ocean-channel mask accepts reach wet-cells or exact positive river raster; follow-up restores beaches via `isSteep` ignoring submerged ocean and keeps ocean-channel beds solid. | Passing (`OceanFloorMicroHeightRegressionTest`, BeachFixtureTest, BenchmarkFixtureTest, CoastalCaveAquiferRegressionTest) | Not tested |
| 2026-12-08 | `a619b44974` | WG3.5 (Ocean-floor land distance) | Lazy Felzenszwalb land EDT on `HeightTileWindow` with hybrid `nearestHeightSample` (EDT / Chebyshev shells / baseline water refine); fixes lattice misses on NODATA micro-heights that formed underwater towers; formation cliffs≥12 `~1653→0`; fair interleaved warm vs `ee46131961`: estuary `+10.5%`/`+20.2%`, synth `-3.8%`/`-0.1%`, GB `+14.2%`/`+2.1%` (prior GB `-13.9%` unfair). | Passing (`OceanFloorMicroHeightRegressionTest`, `Wg35LandStepCompareTest`, real overlay checks, `check`/`build`, benches `/tmp/wg35_bench/r2`) | Not tested |
| 2026-12-07 | `bf2ee8c018` | WG3.4 (Natural beaches) | Added `ShoreBeach` (shared chunk/LOD) and a `CombinedWaterField` beach grid (EDT to any water, water-body classes); variable-width sand by body type (coast/estuary 3–8, large lake 3–7, pond 2–5, riverbank 2–6) from world-coordinate noise, excluded from cliffs/rocky/steep ground, with thin-strip removal, bounded gap closing and 2–4 block sand depth; refreshed `lake_edge`/`coast_transition` hashes in both synthetic baselines; estuary cold `-2.9%`, other workloads within `±3%`. | Passing (207 tests: `BeachFixtureTest` 14 fixtures, `ShoreBeachTest`, `BenchmarkFixtureTest`, `check`/`build`) | Not tested |
| 2026-12-07 | `2e5997bac3` | WG3.3 (River channels over ocean) | Ocean-channel cells (represented ocean under a wet river reach) keep the river bowl; added Pass 4c river-only channel-edge EDT for bowl/lake depth; removed the shallow ocean-contact bed lerp; `mergeBedIntoOpenOcean` ramp (no sills, open ocean unchanged); exact lake-mouth weights for ocean channels; over-ocean shallow (`<=2`) channel columns near land `86.9% -> 2.9%` / `67.6% -> 6.4%` at the two main estuaries; worst throughput delta `-4.9%`. | Passing (`RiverChannelOceanRegressionTest`, `RiverOceanNodataRegressionTest`, `BenchmarkFixtureTest`, `check`/`build`) | Not tested |
| 2026-12-07 | `70fd3ce039` | WG3.2 (Coastal cave/aquifer boundaries) | Replaced chunk-dependent `fastApproximatePreliminarySurfaceY` with pure world-coordinate `aquiferPreliminarySurfaceY` + primitive caches (`0` chunk/tile seam mismatches); aligned `VanillaCaveAquifer` `globalWaterLevel = seaLevelY + 1` inclusive and vanilla `d1 > 0` water-table rule while keeping `LOCAL_VALLEY_OFFSETS_BLOCKS` on `d0 > 0` perched hillside aquifers; clamped dry guards at `seaLevelY` and allowed flooded sea caves to open through `waterFloorY` while keeping 6-block dry/lava seabed and river/lake bed roofs; refreshed `offshore_ocean` hash in `synthetic_parity_baseline.txt` (15/16 synthetic chunks bit-identical); lifted synthetic warm `+32.5%` and concurrent `+38.5%`. | Passing (172 tests: `CoastalCaveAquiferRegressionTest`, `VanillaCaveSamplerTest`, `VanillaCaveIntegrationAndDiagnosticsTest`, `BenchmarkFixtureTest`, `check`/`build`) | Not tested |
| 2026-12-07 | `ec6b4e782b` | WG3.1 (River/ocean NODATA & mouths) | Added `R16HeightTileLayer.HeightSampleState` (`VALID`, `NODATA`, `NEGATIVE_BATHY`, `OUT_OF_BOUNDS`, `MISSING_REGION`, `EMPTY_TILE`, `CORRUPT`) propagated through `TileCache` and `HeightTileWindow`; classified represented ocean (`NODATA`, `NEGATIVE_BATHY`, non-river/lake `dm==0`) as `CombinedWaterField.KIND_OCEAN` while keeping missing/OOB/corrupt states `KIND_DRY`; split Pass 4a internal depth EDT from Pass 4b river/lake bank conform (`shoreSurfaceY` preserved on coasts), bridged `1..3`-block mouth gaps, and blended ocean-connected mouths to `seaLevelY`; `0/66,049` inland diff at `(-1895,-2623)` and `0` raised estuary beds / false ocean lips at `(2023,-5497)` and `(6252,12318)`. | Passing (`RiverOceanNodataRegressionTest`, `RiverProfileAndLakeIntersectionTest`, `BenchmarkFixtureTest`, `check`/`build`) | Not tested |
| 2026-12-06 | `47fb8ef6b2`…`f34020e4f5`, `d2389191821d` | WG2 (Owner-authorised vanilla caves) | Replaced hand-written noise caves with Minecraft 1.21.1 Overworld Caves & Cliffs density + aquifers on UKGeo heightmaps (default `vanilla`); FastKernel 0.0-ULP sampler, lazy noodle interp, stamp-cached aquifers, height-tile ref cache; synthetic warm/concurrent ≥90% of `LEGACY` (104%/97%); GB warm/concurrent below 90% (~67%/54%, documented; `LEGACY` retained); terrain/water integrity + diagnostic slices; JAR built, not deployed. | Passing (`VanillaCaveSamplerTest`, `VanillaCaveIntegrationAndDiagnosticsTest`, `BenchmarkFixtureTest` parity, `check`/`build`) | Not tested |
| 2026-12-06 | `1a22c9acbc`, `99198ee9c6` | WG1 (Owner-authorised worldgen fix) | Replaced vertical-rim semicircle `bowlDepth01` and `1.0` linear bank talus with smooth rounded-bowl polynomial + shoreline slope cap and `0.5`-talus S-curve bank (`RiverChannelForm`, `RiverBankFit`), stopped double-counting `halfWidth` on pre-buffered GIS `water/rivers` / `river_distance`, made `isRiverArtifactFreshwater` origin-invariant on the coarse vegetation grid, and unified `(River ∪ Lake)` wet bathymetry, mouth elevation blending, `1..3`-block seam bridging, and external shoreline shaping via chunk-amortised 2-pass parabola-envelope EDT (`CombinedWaterField`); refreshed 6 river/lake-rim hashes in `synthetic_parity_baseline.txt` (10/16 non-water-rim chunks 100% bit-identical); lifted 6w warm serial `146.75 -> 201.03 c/s` (+37.0%, `-37.9%` alloc) and 6w concurrent `286.30 -> 440.07 c/s` (+53.7%, `-44.2%` alloc). | Passing (149 tests: `RiverProfileAndLakeIntersectionTest`, `RiverLakeProfileDiagnosticsTest`, `BenchmarkFixtureTest`, `WaterPlanningFastPathTest`, `check`, `detailedPerfMetrics=true/false`) | Not tested |
| 2026-12-06 | `03c14cac2a` | P5.3, P5.5, P5.6 | Completed 2/4/6/8-worker P5.3 synthetic sweep (retaining existing default pending live server FULL/MSPT telemetry), replaced `PlayerList`-order ticket truncation in `TravelChunkPrefetch` with deterministic UUID-sorted tick-rotated urgency-round-robin `selectFairCorridors` + `ticketsAlreadyLoaded`/`ticketsPendingGen` counters, and replaced spatial-radius `trimChunkPlanMap` (`putAndTrimChunkPlanMap` + `AtomicInteger`-bounded `O(1)` deque tracking) in `UkGeoChunkGenerator` with FIFO insertion-order `ConcurrentLinkedDeque` eviction + bounded dead-head reaping; added `TravelChunkPrefetchAndPlanMapTest`. | Passing (`TravelChunkPrefetchAndPlanMapTest`, `BenchmarkFixtureTest`, `check`, `detailedPerfMetrics=false`) | Not tested |
| 2026-12-06 | `e63711a116` | P4.4 | Fixed `TileCache` post-`inFlightLoads.putIfAbsent` duplicate-load race (`doubleCheckHits`), added bounded 512-region `TOC_CACHE` validated by `(fileSize, lastModifiedNanos)` with single combined header+TOC read and zero-open empty-entry defaults, and shared immutable default byte arrays across verified read-only layer callers; cut 256-tile cold packed region reads from `39 ms` to `12 ms` (-69%) and repeated cold-tile sweeps from `6–10 ms` to `3 ms`. | Passing (`TileCacheAndReaderTest`, `PackedRegionTileReaderTest`, `BenchmarkFixtureTest`, `check`, `detailedPerfMetrics=false`) | Not tested |
| 2026-12-06 | `b6f7a72587` | P3.6–P3.7 | Hoisted `fbm2` regional aquifer term per column (`regionalAquifer[256]`) with exact `floorLimit`/`ceilingLimit` cutoffs across Pass 2 + smoothing, replaced per-call `new int[][]` neighbor allocations with `CAVE_CARDINAL_OFFSETS`, decoded indices by bit-shift, used section-direct neighbor reads, and added bounded `ThreadLocal<NoiseCaveScratch>`; cut `selectMs` by 70%, alloc/chunk to `1,112–1,449 KB` (`-57%` to `-66%`), and lifted 6w concurrent median to `403.58 c/s` (peak `463.48 c/s`, `detailed=false`) with 100% synthetic & GB cave pilot parity. | Passing (`CaveGridAndAquiferTest`, `BenchmarkFixtureTest`, `optionalGbPilotScan`, `check`, `detailedPerfMetrics=false`) | Not tested |
| 2026-12-06 | `134c51e485` | P3.5 | Pruned `noiseCaveSolidTops` via section palette `maybeHas`, skipped grid/interp/select/write on 0-eligible-column ocean chunks, hoisted X/Z weights and Y-slab X-lerps + `NOISE_CAVE_TY_LUT` with exact `X->Y->Z` IEEE-754 order, and replaced Pass 2's 662k rescan + `densityBins` array with compact `candidateIndices`/`candidateBins`; cut `solidTopsMs` by 71.8%, `interpMs` by 56%, and lifted warm serial to `191.78 c/s` and 6w concurrent to `371.11 c/s` (`detailedPerf=false`) with 100% parity. | Passing (`CaveGridAndAquiferTest`, `CaveCleanupPaletteTest`, `BenchmarkFixtureTest`, `check`, `detailedPerfMetrics=false`) | Not tested |
| 2026-12-06 | `dd0d9abd39` | P3.4 | Added conservative `LevelChunkSection.maybeHas(...)` section pruning and block-identity vein strip caching for `stripFloatingCaveVeins` (`vein1`/`vein2`), `stripStrayCaveWaterAfterCarving`, and `collectFluidBoundaryTicks`; cut `vein2` reads by 90.7% and `stray` reads by 95.0%, lifting warm serial throughput to `160.16 c/s` (+53.4%) and 6w concurrent to `286.24 c/s` (+107.4%) (`detailedPerf=false`) with 100% parity. | Passing (`CaveCleanupPaletteTest`, `BenchmarkFixtureTest`, `check`, `detailedPerfMetrics=false`) | Not tested |
| 2026-12-06 | `ac91a0f187` | P2 | Added per-instance bounded 4,096-slot (`64×64` quart) `AtomicReferenceArray` X/Z cache with lazy surface biome resolve, X/Z-hoisted `caveNoise` cave-eligibility flags, and zero-alloc exact `voteSmoothedClass`; cut `biomes.totalMs` by 94.7% (`44.05 -> 2.35 ms`), `softenProbes` by 99.47% (`342,640 -> 1,824`), warm alloc by 55.7%, and lifted warm serial throughput to `104.43 c/s` (`detailedPerf=false`) with 100% parity. | Passing (`VegetationBiomeCacheTest`, `BenchmarkFixtureTest`, `check`, `detailedPerfMetrics=false`) | Not tested |
| 2026-12-06 | `270b85062e` | P1.4 | Short-circuited `waterSmoothedSurfaceY` when `rawSurfaceY - seaLevelY >= SHORE_TALUS_MAX_HEIGHT` (exact identity) and skipped `nearestHeightSample` probes via lazy `HeightTileWindow.containsAnyLand()` and `mayHaveWaterInDisk(...)` with `coversBox` safety; cut `shore.landProbes` by 89.5% (`441,648 -> 46,512`), raised `detailedPerf=false` warm median to `90.21 c/s` (`avgWater=0.682 ms`), and evaluated/deferred P1.5 (`WaterShapeCache`). | Passing (`WaterPlanningFastPathTest`, `BenchmarkFixtureTest`, `check`, `detailedPerfMetrics=false`) | Not tested |
| 2026-12-06 | `26ea417e0d` | P1.3 | Added distance-pruned `nearestEffectiveLake` (both direct ascending disk and chunk-scoped 80×80 coarse-cell `ChunkLakeWindow`), dry-center immediate `0.0` + first-dry-exit `nearestLakeEdge`, lazy `rawSurfaceY` fallback on `waterY`, and per-caller metrics; cut `nearestContains` by 99.90% (`3,220,464 -> 3,339`), warm alloc by 69.8%, and lifted 6w concurrent throughput to `140 c/s` with identical SHA-256 outputs. | Passing (`WaterPlanningFastPathTest`, `BenchmarkFixtureTest`, `check`, `detailedPerfMetrics=false`) | Not tested |
| 2026-12-06 | `5f62c39416` | P1.2 | Deferred `RiverSearchIndex` construction into per-chunk thread-safe `LazyRiverSearchIndex` built at most once on covered fallback; reduced synthetic index builds & mask probes by 87.5% (`16 -> 2` chunks, `200,704 -> 25,088` probes) and -442 KB/chunk warm alloc with identical SHA-256 outputs. | Passing (`WaterPlanningFastPathTest`, `PerfInstrumentationTest`, `BenchmarkFixtureTest`, `check`, `detailedPerfMetrics=false`) | Not tested |
| 2026-12-06 | `20a8976de9` | P1.1 | Removed dead `nearestRiverMaskCell()` scan on finite `riverDistanceLayer` hits (verified zero reads of `nearestX`/`nearestZ` repo-wide); added `WaterPlanningFastPathTest`; eliminated `624` scans / `238,880` probes in synthetic suite with identical SHA-256 outputs. | Passing (`WaterPlanningFastPathTest`, `BenchmarkFixtureTest`, `River*Test`, `check`) | Not tested |
| 2026-12-06 | `c3327ca137` | P0.4–P0.5 | Added `BenchmarkWorkloads`, `ChunkParitySnapshot`, `BenchmarkFixtureTest`, frozen synthetic/GB workload coordinates, `synthetic_parity_baseline.txt`, `-Dukgeo.*` test property forwarding in `build.gradle`, and `docs/performance/P0_BASELINE_REPORT.md`. | Passing (116 tests `detailedPerfMetrics=true/false`, 3-repeat synthetic benchmarks, GB non-river cave pilot; active-server GB river run `Blocked` offline) | Not tested |
| 2026-12-06 | `d9cd855d64` | P0.1–P0.3 | Added planner queue/executor saturation metrics, full lifecycle stage transitions (`STRUCTURE_STARTS`..`FULL`..`PACKET_SENT`), detailed subphase/tile-I/O/biome/cache counters gated by `-Dukgeo.detailedPerfMetrics`, `/ukgeo perf {lifecycle,detail,reset}`, and `PerfInstrumentationTest`. | Passing (`./gradlew test`, `test -Dukgeo.detailedPerfMetrics=false`, `check`) | Not tested |
| 2026-12-06 | — | Programme created | Initial plan derived from the supplied UKGeo performance audit. No repository code or runtime data changed by creating this document. | Not run | Not tested |

---

## 18. First task for Cursor

Begin with **P0.1–P0.4**, then implement **P1.1 and P1.2** as separate, output-preserving commits. Do not start P2/P3 until those changes have tests and parity evidence, unless P0 reveals a dependency that makes another order materially safer.

Before editing, verify the current repository state and the audit revision. If `main` has advanced, inspect the intervening commits and update this plan to match current code. Do not overwrite local user changes.

For each task:

1. State the current finding and evidence.
2. Identify the exact code path and its callers.
3. Define the output invariant and test before implementation.
4. Make the smallest change.
5. Run focused tests and the relevant broader build/tests.
6. Compare output and benchmark data against the prior commit.
7. Update the status board, work-item record and change log in this file.
8. Commit to `main` with a focused message.
9. Continue to the next eligible task.

When P1.1/P1.2 are complete, report the commit SHAs, tests, parity results and before/after water metrics. Leave human verification pending until the owner runs the manual checks. Then continue into the next safe stage rather than waiting for a response, while keeping all intentionally output-changing work deferred for explicit approval.

**Definition of programme completion:** All non-deferred work items have implementation and AI verification recorded; the human verification table records the owner's actual checks; the aircraft issue has a supported diagnosis; performance results are reproducible; and any remaining hardware/player/speed limit is documented honestly. “All tasks committed” alone is not completion.
