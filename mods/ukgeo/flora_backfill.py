"""Sweep every existing chunk through ukgeo's flora backfill (`florabackfill area`).

Copy next to pregen/nfqueue.py and run there instead of nfqueue.py (stop that first). It covers every
chunk found in the world's region files with 33x33-chunk squares, nearest Nottingham first, and waits
for the backfill queue to drain (`florabackfill status`) before sending the next square. The server only
loads chunks that exist on disk, and each chunk is backfilled once (a saved marker), so stopping and
re-running is harmless. While nobody is online it freezes world time and raises the tick rate (FB_RATE; the
server handles unloads per tick, so this is several times faster) and puts both back when someone joins or
the script ends, even if it is killed. It holds off while too many chunks are loaded (FB_MAX_LOADED):
unloads can lag behind loads until the heap is full. Like nfqueue it pauses while anyone is online. Resumable from its state file.

Chunks generated with this ukgeo version already carry the marker, so they cost a load and nothing more.
"""
import json, os, re, signal, struct, subprocess, sys, time
import nfqueue as nq

D = os.path.dirname(os.path.abspath(__file__))
REGION = os.environ.get("FB_REGION", "/media/zenyfh/Fast1/uk-create-server/world/region")
STATE = os.environ.get("FB_STATE", os.path.join(D, "flora_backfill-state.json"))
HOST = "127.0.0.1"
STEP, R = 33, 16  # squares 33x33 chunks, no overlap (flora needs no neighbours)
OX, OZ = 13, 4    # same tile grid as nfqueue's tiles
PENDING_RX = re.compile(r"pending=(\d+)")
DROPPED_RX = re.compile(r"dropped=(\d+)")
MAX_IN_FLIGHT = 1200  # chunks still waiting before the next square is sent

RATE = int(os.environ.get("FB_RATE", "100"))  # ticks per second while nobody is online; 0 = leave ticks alone
MAX_LOADED = int(os.environ.get("FB_MAX_LOADED", "30000"))  # chunks the server may hold before we wait
MAX_LIVE_MB = int(os.environ.get("FB_MAX_LIVE_MB", "10000"))
SERVER_DIR = os.path.dirname(os.path.dirname(os.path.abspath(REGION)))
CHECK_EVERY = 20  # seconds between memory checks (each one is a full collection, about a second)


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
    """(chunks waiting, chunks given up on since the server started)"""
    r = nq.rcon(HOST, "florabackfill status")
    m = PENDING_RX.search(r)
    if not m:
        raise OSError(f"flora backfill not answering: {r.strip()[:120]}")
    return int(m[1]), int(DROPPED_RX.search(r)[1])


def loaded():
    """(chunks held, live heap MB) of the server using this world."""
    for pid in filter(str.isdigit, os.listdir("/proc")):
        try:
            if os.readlink(f"/proc/{pid}/cwd") != SERVER_DIR or not os.readlink(f"/proc/{pid}/exe").endswith("/java"):
                continue
            jcmd = os.path.join(os.path.dirname(os.readlink(f"/proc/{pid}/exe")), "jcmd")
        except OSError:
            continue
        out = subprocess.run([jcmd, pid, "GC.class_histogram"], capture_output=True, text=True, timeout=120).stdout
        total = re.search(r"^Total\s+\d+\s+(\d+)", out, re.M)
        held = re.search(r"\s(\d+)\s+\d+\s+net\.minecraft\.server\.level\.ChunkHolder ", out)
        if total:
            return int(held[1]) if held else 0, int(total[1]) >> 20
    raise OSError("no memory reading from the server")


def ticks(fast):
    if RATE:
        for c in (("tick freeze", f"tick rate {RATE}") if fast else ("tick rate 20", "tick unfreeze")):
            nq.rcon(HOST, c)


def guard():
    """Child process: put the ticks back once the parent is gone, however it ended."""
    r, w = os.pipe()
    if os.fork():
        os.close(r); return  # the parent keeps w open until it dies
    os.close(w); os.setsid()
    for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(sig, signal.SIG_IGN)
    os.read(r, 1)
    for _ in range(60):
        try:
            ticks(False); log("ticks back to normal"); break
        except OSError:
            time.sleep(5)
    os._exit(0)


def main():
    st = json.load(open(STATE)) if os.path.exists(STATE) else build_tiles()
    if st.get("current"):
        st["queue"].insert(0, st["current"]); st["current"] = None  # redo the square that was in flight
    if RATE:
        guard()
    paused, fast, checked, full = None, False, 0, False
    recent, last_dropped = [], None  # last squares sent; drops seen so far
    while st["queue"] or st["current"]:
        try:
            players = nq.online(HOST)
            waiting, dropped = pending()
            busy = waiting > MAX_IN_FLIGHT
        except OSError:
            fast = False; time.sleep(5); continue  # server restarting: ticks are normal after that
        if last_dropped is not None and dropped > last_dropped:
            # The mod gives up on a chunk after 2400 ticks: sweep the squares in flight again at the end.
            again = [t for t in recent if t not in st["queue"]]
            st["queue"] += again; st["total"] += len(again)
            log(f"{dropped - last_dropped} chunks not loaded in time, {len(again)} squares queued again")
        last_dropped = dropped
        if players:
            if fast:
                try:
                    ticks(False); fast = False
                except OSError:
                    continue
            if paused is None:
                log(f"paused: {players} player(s) online")
            paused = time.time(); time.sleep(2); continue
        if paused is not None:
            if time.time() - paused < nq.RESUME_AFTER:
                time.sleep(2); continue
            paused = None; log("resumed: no players online")
        try:
            if not fast:
                ticks(True); fast = True
            if RATE:
                nq.rcon(HOST, "tick step 2")  # short-lived chunk tickets only expire while time moves; frozen, nothing unloads
            if time.time() - checked > CHECK_EVERY:
                held, live = loaded(); checked = time.time()
                if (held > MAX_LOADED or live > MAX_LIVE_MB) != full:
                    full = not full
                    log(f"{'waiting for unloads' if full else 'carrying on'}: {held} chunks loaded, {live} MB live")
        except (OSError, subprocess.TimeoutExpired) as e:
            log(f"check failed ({e}), waiting"); time.sleep(5); continue
        if busy or full:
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
            recent = (recent + [[cx, cz]])[-4:]
            log(f"[{st['done'] + 1}/{st['total']}] {cx} {cz} -> {r.strip()[:80]}")
        json.dump(st, open(STATE + ".tmp", "w")); os.replace(STATE + ".tmp", STATE)
        time.sleep(0.5)
    while pending()[0] > 0:
        time.sleep(1)
    log("backfill complete: " + nq.rcon(HOST, "florabackfill status").strip())


if __name__ == "__main__":
    if "--plan" in sys.argv:
        st = build_tiles(); print("first squares:", st["queue"][:5]); sys.exit()
    main()
