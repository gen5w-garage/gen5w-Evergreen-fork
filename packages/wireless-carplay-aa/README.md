# Wireless CarPlay/AA package (`wireless.carplay.aa`)

NEMESIS package source. It installs four parts in order, with one reboot at the end:

| Part | Folder | What it changes |
|---|---|---|
| Wireless projection | `comp/1_projection` | Wireless feature flags, region folder from `ro.mobis.targetdir` (hotspot only) |
| Turn-by-turn | `comp/2_tbt` | Projection apps (NEMESIS community package). Refuses unless the firmware has every cluster call it uses. |
| CarPlay bridge | `comp/3_bridge` | Projection apps + `libCarPlayCore` via lpatch (`carplay-core-wifi`) |
| CarPlay audio | `comp/4_audio` | `libCarPlayAudio` / `libCarPlayUtils` via lpatch, plus `libev6aac.so` where needed |

Nothing modified is shipped. The head unit patches its own files:

- **Native libraries:** `lpatch` patches them in place from the hash-only recipes in `/recipes`.
- **Projection apps** (`HKMC_DiPO`, `HKMC_GPM`, `HKMC_Navi_ExSL`, `Iap2ServerApp`) and `libautoreceiver_infobank.so`: `scripts/build.sh` rebuilds them from the unit's stock files with the patch sets in `/patches`, before any part installs. For each app, `lpatch delta` rebuilds the modified code from the stock `.odex` (only if that `.odex` is the exact expected original), and `lpatch zipadd` adds it to the stock APK. Each result must match the md5 in `patches/<car>/manifest`. If the unit's stock files are not the expected ones, nothing is written and the unknown-unit report runs.

ADB over network: the stock switch (`persist.service.adb.tcp.enable=1`, which NEMESIS's Enable ADB sets) also gives the internal `eth0` link `192.168.0.123`, in the hotspot's range, and phones then never get an address, so wireless projection drops after about a minute. When it is on, the installer switches ADB over network to `persist.adb.tcp.port=5555` instead: same ADB on port 5555, `eth0` left alone. Uninstall puts the stock setting back.

## Building the zip

```
tools/build-package.sh
```

Everything comes from this repository. To add a car or change an app, see `patches/README.md`.

## Android Auto switches (260903 turn-by-turn builds)

GPM and the navigation app read system properties `persist.eg.<name>`, each on only at `1`
(read again within seconds, except `aa_hevc`, read as GPM starts). An empty marker file next to
`NEMESIS.data` on the install drive turns one on; installing again without it, or an uninstall,
turns off what the marker turned on. A later install leaves a switch set another way (`setprop`
as root, or `bin/ctl.sh` below) as it is; an uninstall removes the switches `bin/ctl.sh` takes.

| Marker | Switch | What |
|---|---|---|
| `EVERGREEN-AR-HUD` | `ar_hud` | The car's own 3D turn view as you near a turn: its distance steps and bar counted down, from where the car's navigation would show the turn (0.3 mi on streets, 1.1 mi on freeways); the car's own exit, fork and keep cards before it, and the junction's side roads from the car's driver-assist map. |
| `EVERGREEN-AA-LANES` | `aa_lanes` | The phone's lanes in the cluster's lane box, as the car's navigation shows its own, with their distance. |
| `EVERGREEN-CAR-LANES` | `car_lanes` | The car navigation's lanes in the lane box: the turn's junction, and each junction on the way with its own distance. |
| `EVERGREEN-NIGHT-HOLD` | `night_hold` | Day and night colours kept through tunnels and shade. |
| `EVERGREEN-AA-RESUME` | `aa_resume` | Music back after a dropped session. |
| `EVERGREEN-AA-LINK` | `aa_link` | The connection timing for wireless sessions: an 8 s ping timeout, a 1 s wait before reconnecting after a connection error, up to 6 video frames waiting. |
| `EVERGREEN-TBT-LOG` | `tbt_log` | The turn-by-turn and lane log, in each app's own `files/evergreen/` folder. |

Without a marker, set by hand: `side_roads` (where the 3D view's other roads come from: `map`, also
while unset; `lanes`; `both`; `off`), `aa_dpi` (Android Auto's screen density, 100-320),
`detailed_logs` (names in the logs) and `aa_hevc` (H.265 video offered to the phone, once a test at
GPM's start finds a library and a decoder that take it; otherwise H.264 as before).

### For a settings UI: `bin/ctl.sh`

`bin/ctl.sh`, run as root, reads and sets the switches above, and `aa_ev` and `carplay_ev` (Android
Auto's EV features and CarPlay EV routing, each on while unset, read at the next install or update).
It also passes requests to the core service, `svc/core.sh`:

```
nemesis root -c "sh '/data/nemesis/apps/wireless.carplay.aa/bin/ctl.sh' get"
nemesis root -c "sh '/data/nemesis/apps/wireless.carplay.aa/bin/ctl.sh' set 'ar_hud' '1'"
nemesis root -c "sh '/data/nemesis/apps/wireless.carplay.aa/bin/ctl.sh' req 'mark' 'ar_right'"
nemesis root -c "sh '/data/nemesis/apps/wireless.carplay.aa/bin/ctl.sh' set 'adas_log' '1'"
```

- `get` prints `name=value` lines: each switch as GPM and the navigation app see it (`aa_dpi=240`
  for the car's own), then `adas_log`, then the status (`core.build`, `core.logs`, `car.hud`,
  `car.dist_unit`, `adas.since`).
- `set` takes 0 or 1; `aa_dpi` 100-320, or `default` for the car's own (stored as 240, which GPM
  doesn't override); `side_roads` `off`, `lanes`, `map` or `both`. A switch set this way is the
  owner's: a later install without its marker leaves it as it is.
- `req` (`clear_logs`, or `mark <category>`) prints `seq=<n>` and sets `eg.req.core` to
  `<verb>[:<arg>]:<uptime>:<n>` (uptime: when it was made, in seconds since boot). The service
  answers in `eg.res.core` as `<verb>:<n>:ok` or `:failed`, or `:expired` for a request it saw more
  than 30 s after it was made (not done). A mark (`ar_right`, `ar_early_late`, `ar_wrong_way`,
  `fork_right`, `fork_wrong`, `roundabout_wrong`, `lanes_wrong`, `spinner`, `other`) adds a line
  with the time and the category to `/data/nemesis/evergreen/logs/evergreen_marks.log`, and saves
  the recent system and kernel logs, scrubbed (addresses masked, network names hidden, lines about
  keys and location left out), in `logs/captures/` (the last 8). Clear Logs removes the
  turn-by-turn, navigation and driver-assist map logs and the captures, and keeps the marks.
- `set adas_log 1` or `0` switches the navigation app's driver-assist map log
  (`debug.eg.adas_log`, not persistent, so the head unit's restart at car-off ends it) at once and
  records its start (`debug.eg.adas_since`, seconds since 1970, kept while it stays on).
- A refused `set` or `req` prints `error=<reason>` and exits 1.

The service publishes `debug.eg.adas_log=0` at start, so a settings UI can tell a core that takes
it; `eg.core.build` (the `BUILD` stamp); and `eg.core.logs` (the turn-by-turn, navigation and
marks logs' sizes in kB: at start, every 30 s when they changed, and right after a mark or Clear
Logs). On 260903 firmware it also publishes `eg.car.dist_unit` (`mi` or `km`: GPM gives the
cluster's distances in the car's unit) and `eg.car.hud` (`<HUD type>:<mode>:<turn-by-turn on the
HUD>`), from read-only getters of the car's settings service. An uninstall removes the switches
`ctl.sh` takes (also ones set with `setprop`) and clears the status and requests; an update keeps
them.
