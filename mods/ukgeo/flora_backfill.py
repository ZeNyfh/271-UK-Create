"""Sweep every existing chunk through ukgeo's flora backfill (`florabackfill area`).

Copy next to pregen/nfqueue.py and run there instead of nfqueue.py (stop that first). It covers every
chunk found in the world's region files with 33x33-chunk squares, nearest Nottingham first, and waits
for the backfill queue to drain (`florabackfill status`) before sending the next square. The server only
loads chunks that exist on disk, and each chunk is backfilled once (a saved marker), so stopping and
re-running is harmless. Like nfqueue it pauses while anyone is online. Resumable from its state file.

Chunks generated with this ukgeo version already carry the marker, so they cost a load and nothing more.
"""
import json, os, re, struct, sys, time
import nfqueue as nq

D = os.path.dirname(os.path.abspath(__file__))
REGION = os.environ.get("FB_REGION", "/media/zenyfh/Fast1/uk-create-server/world/region")
STATE = os.environ.get("FB_STATE", os.path.join(D, "flora_backfill-state.json"))
HOST = "127.0.0.1"
STEP, R = 33, 16  # squares 33x33 chunks, no overlap (flora needs no neighbours)
OX, OZ = 13, 4    # same tile grid as nfqueue's tiles
PENDING_RX = re.compile(r"pending=(\d+)")
MAX_IN_FLIGHT = 1200  # chunks still waiting before the next square is sent


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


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
    log(f"{len(chunks)} existing chunks -> {len(order)} squares")
    return {"queue": [list(t) for t in order], "current": None, "done": 0, "total": len(order), "chunks": len(chunks)}


def pending():
    r = nq.rcon(HOST, "florabackfill status")
    m = PENDING_RX.search(r)
    if not m:
        raise OSError(f"flora backfill not answering: {r.strip()[:120]}")
    return int(m[1])


def main():
    st = json.load(open(STATE)) if os.path.exists(STATE) else build_tiles()
    if st.get("current"):
        st["queue"].insert(0, st["current"]); st["current"] = None  # redo the square that was in flight
    paused = None
    while st["queue"] or st["current"]:
        try:
            players = nq.online(HOST)
            busy = pending() > MAX_IN_FLIGHT
        except OSError:
            time.sleep(10); continue  # server restarting
        if players:
            if paused is None:
                log(f"paused: {players} player(s) online")
            paused = time.time(); time.sleep(2); continue
        if paused is not None:
            if time.time() - paused < nq.RESUME_AFTER:
                time.sleep(2); continue
            paused = None; log("resumed: no players online")
        if busy:
            time.sleep(0.5); continue
        if st["current"]:
            st["done"] += 1; st["current"] = None
        if st["queue"]:
            cx, cz = st["queue"].pop(0)
            try:
                r = nq.rcon(HOST, f"florabackfill area {cx-R} {cz-R} {cx+R} {cz+R}")
            except OSError as e:
                log(f"area {cx} {cz} not confirmed ({e.__class__.__name__}), retrying")
                st["queue"].insert(0, [cx, cz]); time.sleep(5); continue
            st["current"] = [cx, cz]
            log(f"[{st['done'] + 1}/{st['total']}] {cx} {cz} -> {r.strip()[:80]}")
        json.dump(st, open(STATE + ".tmp", "w")); os.replace(STATE + ".tmp", STATE)
        time.sleep(0.5)
    while pending() > 0:
        time.sleep(1)
    log("backfill complete: " + nq.rcon(HOST, "florabackfill status").strip())


if __name__ == "__main__":
    if "--plan" in sys.argv:
        st = build_tiles(); print("first squares:", st["queue"][:5]); sys.exit()
    main()
