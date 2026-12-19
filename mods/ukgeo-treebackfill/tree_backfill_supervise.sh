#!/bin/bash
# Keeps tree_backfill.py running until it logs "backfill complete": restarts it 15 s after any exit or crash.
cd /media/zenyfh/Fast1/pregen || exit 1
while :; do
  python3 tree_backfill.py >> tree_backfill.log 2>&1
  code=$?
  grep -q "backfill complete" tree_backfill.log && break
  [ -f tree_backfill.py ] || break
  echo "--- $(date +%T) driver exited (code $code), supervisor restarting it in 15 s" >> tree_backfill.log
  sleep 15
done
