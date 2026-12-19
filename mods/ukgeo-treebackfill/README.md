# ukgeo-treebackfill (deprecated)

> **Deprecated: a temporary fix, replaced by the logic in the ukgeo mod. Do not install it.**
> ukgeo's `DataTrees` now plants data trees in every chunk as it is generated. This add-on only
> existed to plant trees once, in December 2026, into the roughly 3.9 million chunks generated
> before the `trees` layer existed. That run is finished and the add-on is no longer on the
> server. It gets no updates and may not build against newer ukgeo versions. It is kept for
> reference only.

## How it worked

- `treebackfill area <x1> <z1> <x2> <z2>` (chunk coordinates) reads the overworld region file
  headers and asks only for chunks that already exist on disk, so it never generates new ones.
  Each one is held loaded with a ticket until it is planted, then released.
- A chunk is planted once its neighbours are loaded, so trees near the edges aren't cut off.
  Edge trees whose canopy would reach into an unloaded chunk are skipped. Placement is
  deterministic per block column, so going over a chunk again adds nothing.
- Chunks where players have spent time (inhabited time over 10 minutes) are left alone,
  so builds and cleared land stay as they are.
- Work is spread over server ticks: 35 ms per tick when nobody is online, 2 ms with players.
- It also plants any old chunk that loads while it is installed (for example a player walking
  into it).
- `treebackfill status` prints its progress: `pending processed planted skippedInhabited dropped`.

Settings (JVM `-D` flags):

| Flag | Default | Meaning |
|---|---|---|
| `ukgeo.treeBackfillMaxInhabitedTicks` | `12000` | skip chunks inhabited longer than this |
| `ukgeo.treeBackfillBudgetMsIdle` | `35` | ms per tick with nobody online |
| `ukgeo.treeBackfillBudgetMsPlayers` | `2` | ms per tick with players online |
| `ukgeo.treeBackfillNeighbourWaitTicks` | `100` | how long to wait for neighbours before planting the inner columns anyway |

## Running a backfill (historical)

These are the steps used for the one-off run, kept for reference.

1. Build: `./gradlew build` (needs `../ukgeo/build/libs/ukgeo-2.11.4.jar`, built first, to compile against).
2. Back up the world. Stop the pregen queue (`nfqueue.py`).
3. Put the server's `uk_world_data/trees/` layer in place, copy `build/libs/ukgeo-treebackfill-1.0.0.jar`
   into the server's `mods/`, and restart the server.
4. Copy `tree_backfill.py` into the server's `pregen/` folder, next to `nfqueue.py` (it reuses its
   RCON and player-check functions; RCON password in `pregen/.rconpw`), and run it:

   ```bash
   setsid ./tree_backfill_supervise.sh < /dev/null > /dev/null 2>&1 &
   ```

   The supervisor restarts `tree_backfill.py` 15 s after any crash, until it logs `backfill complete`.

   It covers every existing chunk in 35x35-chunk squares, nearest Nottingham first, and waits for each
   square to finish. Like `nfqueue.py` it pauses while anyone is online. It can be stopped and restarted;
   progress is kept in `tree_backfill-state.json`. `python3 tree_backfill.py --plan` shows the plan
   without sending anything. The first full pass took about 11 hours.
   **Split across two machines.** The second half of the run was shared with a second machine. Each
   server gets `-Dukgeo.treeBackfillOwnRegionX=MIN:MAX` (a region-x range; either side may be empty) and
   its driver the same range as `TB_OWN_RX` (plus `TB_REGION` and `TB_STATE` for its world and state
   file). A server never plants a chunk outside its range and treats such chunks as not loaded, so no
   tree crosses the split. The second machine works on a copy of its region files. Afterwards they are
   merged back chunk by chunk: a chunk that changed on the main server since the copy was taken is
   kept. Then the strip along the split is planted on the main server with no range set.
5. When the log says `backfill complete`: stop the server, remove the jar from `mods/` and the script
   and its state file from `pregen/`, start the server and `nfqueue.py` again.
