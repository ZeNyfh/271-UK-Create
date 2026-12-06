# Server JVM arg profiles (zenvibelaptop, 32G)

| Profile | Path | Use |
|---------|------|-----|
| **play** (default) | `user_jvm_args.txt` / `play/user_jvm_args.txt` | Players online; deploy syncs this |
| **pregen** | `pregen/user_jvm_args.txt` | Chunky / mass chunk gen |

Deploy (`scripts/deploy-uk-create.sh`) always syncs `config/server/user_jvm_args.txt` (play). It does **not** auto-switch to pregen.

## Switch on the live server

Active file is `user_jvm_args.txt` next to `run.sh`. Profiles are also mirrored under `jvm-args/`:

```bash
cd /media/zenyfh/Fast1/uk-create-server
cp jvm-args/pregen/user_jvm_args.txt user_jvm_args.txt   # then restart
cp jvm-args/play/user_jvm_args.txt user_jvm_args.txt     # then restart
```

Or from this repo (the server lives on the laptop's NVMe, which the `~/laptop_home` sshfs mount does not expose):

```bash
scp config/server/pregen/user_jvm_args.txt zenyfh@zenvibelaptop:/media/zenyfh/Fast1/uk-create-server/user_jvm_args.txt
scp config/server/play/user_jvm_args.txt   zenyfh@zenvibelaptop:/media/zenyfh/Fast1/uk-create-server/user_jvm_args.txt
```

Restart the Minecraft process after switching. Deploy will overwrite live args with **play** on the next `start_server` / JVM sync.

## server.properties overrides

Do **not** blindly overwrite remote `server.properties`. Merge by hand from:

- `pregen/server.properties.overrides.txt` — `max-tick-time=-1`, VD 6 / SD 4
- `play/server.properties.overrides.txt` — `max-tick-time=300000`, VD 10 / SD 8

## BlueMap (live web map)

- Mod jar: `bluemap-5.7-neoforge` (drop in server `mods/`).
- Web UI: port **8100** — `http://<laptop-hostname>:8100`. Open the firewall: `sudo ufw allow 8100/tcp`.
- Config lives in `config/server/bluemap/` (`core.conf`, `webserver.conf`, `maps/world.conf`). Sync it to the server's `config/bluemap/`:

```bash
scp -r config/server/bluemap/. zenyfh@zenvibelaptop:/media/zenyfh/Fast1/uk-create-server/config/bluemap/
```

- Regenerate the UK border into a **complete** `maps/world.conf` (header + inlined `marker-sets`; no HOCON include — BlueMap 5.7 bare include is classpath-only) from the height layer (land != NODATA, stride 64, Douglas-Peucker simplified). Default `--out` is `config/server/bluemap/maps/world.conf`:

```bash
cd tools/ukgeo-tools && python3 scripts/export_bluemap_uk_border.py
```

  Flags: `--stride`, `--epsilon`, `--min-points`, `--dry-run`, `--fixture` (synthetic test shape; overwrites `--out`, so don't commit its output).
- Then run `/bluemap reload` in the server console. Toggle **UK Border** under the marker sets in the BlueMap UI.
