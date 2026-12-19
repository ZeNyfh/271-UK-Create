"""DEPRECATED (temporary fix, replaced by DataTrees in the ukgeo mod; kept for reference).

ONE-OFF: have the ukgeo-treebackfill add-on plant data trees in every chunk that exists.

Run instead of nfqueue.py (stop that first). It covers all chunks found in the world's region files with
35x35-chunk squares (1-chunk overlap, so square edges get planted with all neighbours loaded), nearest
Nottingham first, sending `treebackfill area` for each; the add-on loads only chunks that exist on disk. Like nfqueue it only works while nobody is online, and it waits for the
add-on's queue to drain (`treebackfill status`) before loading the next square. Resumable.

When it prints "backfill complete": stop the server, delete mods/ukgeo-treebackfill-*.jar and this script,
start the server and nfqueue.py again.
"""
import json, os, re, struct, sys, time
import nfqueue as nq

D = os.path.dirname(os.path.abspath(__file__))
REGION = "/media/zenyfh/Fast1/uk-create-server/world/region"
STATE = os.path.join(D, "tree_backfill-state.json")
HOST = "127.0.0.1"
STEP, R = 33, 17  # tile centres 33 apart, radius 17 -> 35x35 squares overlapping by one chunk
OX, OZ = 13, 4    # same tile grid as nfqueue's tiles
PENDING_RX = re.compile(r"pending=(\d+)")
MAX_IN_FLIGHT = 600  # chunks still waiting before the next square is sent
ACTIVE_RX = re.compile(r"enabled=(\w+)")


def existing_chunks():
    found = set()
    for name in os.listdir(REGION):
        m = re.fullmatch(r"r\.(-?\d+)\.(-?\d+)\.mca", name)
        if not m:
            continue
        rx, rz = int(m[1]), int(m[2])
        with open(os.path.join(REGION, name), "rb") as f:
            head = f.read(4096)
        if len(head) < 4096:
            continue
        for i in range(1024):
            if struct.unpack_from(">I", head, i * 4)[0]:
                found.add((rx * 32 + (i & 31), rz * 32 + (i >> 5)))
    return found


def build_tiles():
    chunks = existing_chunks()
    tiles = {((cx - OX + STEP // 2) // STEP * STEP + OX, (cz - OZ + STEP // 2) // STEP * STEP + OZ) for cx, cz in chunks}
    order = sorted(tiles, key=lambda t: (max(abs(t[0]), abs(t[1])) // STEP, t[0] * t[0] + t[1] * t[1]))
    print(time.strftime("%H:%M:%S"), f"{len(chunks)} existing chunks -> {len(order)} tiles", flush=True)
    return {"queue": [list(t) for t in order], "current": None, "done": 0, "total": len(order), "chunks": len(chunks)}


def pending():
    r = nq.rcon(HOST, "treebackfill status")
    m = PENDING_RX.search(r)
    if not m:
        # A garbled or empty RCON reply happens now and then; treat it like the server being busy.
        raise OSError(f"treebackfill add-on not answering: {r.strip()[:120]}")
    return int(m[1])


def main():
    st = json.load(open(STATE)) if os.path.exists(STATE) else build_tiles()
    if st.get("current"):
        st["queue"].insert(0, st["current"]); st["current"] = None  # redo the square that was in flight
    paused = None
    while st["queue"] or st["current"]:
        try:
            players = nq.online(HOST)
            busy = pending() > MAX_IN_FLIGHT  # start the next square while the last one finishes
        except OSError:
            time.sleep(10); continue  # server restarting
        if players:
            if paused is None:
                pass  # the square in flight finishes on the add-on's small with-players budget
                print(time.strftime("%H:%M:%S"), f"paused: {players} player(s) online", flush=True)
            paused = time.time(); time.sleep(2); continue
        if paused is not None:
            if time.time() - paused < nq.RESUME_AFTER:
                time.sleep(2); continue
            paused = None; print(time.strftime("%H:%M:%S"), "resumed: no players online", flush=True)
        if busy:
            time.sleep(0.5); continue
        if st["current"]:
            st["done"] += 1; st["current"] = None
        if st["queue"]:
            cx, cz = st["queue"].pop(0)
            try:
                r = nq.rcon(HOST, f"treebackfill area {cx-R} {cz-R} {cx+R} {cz+R}")
            except OSError as e:
                # Slow or lost reply: try the square again (asking twice is harmless).
                print(time.strftime("%H:%M:%S"), f"area {cx} {cz} not confirmed ({e.__class__.__name__}), retrying", flush=True)
                st["queue"].insert(0, [cx, cz]); time.sleep(5); continue
            st["current"] = [cx, cz]
            print(time.strftime("%H:%M:%S"), f"[{st['done'] + 1}/{st['total']}]", cx, cz, "->", r.strip()[:80], flush=True)
        json.dump(st, open(STATE + ".tmp", "w")); os.replace(STATE + ".tmp", STATE)
        time.sleep(0.5)
    while pending() > 0:
        time.sleep(1)
    print(time.strftime("%H:%M:%S"), "backfill complete:", nq.rcon(HOST, "treebackfill status").strip(), flush=True)


if __name__ == "__main__":
    if "--plan" in sys.argv:
        st = build_tiles(); print("first tiles:", st["queue"][:5]); sys.exit()
    main()
