# Android Auto directions on the cluster and HUD: sources and rebuild

The Android Auto turn-by-turn work for the cluster and HUD on the 260903
GPM and navigation app: the car's 3D turn view inside the car's own turn
window (distance steps, bar, countdown, stop-line distance), the car's own
flat cards before it (freeway exits, Y forks and keeps), the destination
symbol on the stop's side, roundabout icons by angle, no spinner fallback,
turns-ahead icons by angle, a lane box like the car's own navigation's (each
car junction on the way with its lanes and its own distance, empty between
them, the turn's lanes from 0.3 mi or at the car's junction for it, with lane
guidance from the car's lanes there for an app that sends none; for such an
app each car junction is placed against the turn from the app's distance read
as a range, taken again with both distances carried on to the same moment
until it is placed, and shows its lanes with none lit until then, nothing past
the turn), day and
night kept through tunnels and shade. Outside the cluster, in GPM: the custom key's connectivity
pop-over closed when GPM brought Android Auto forward for that press, and,
behind switches, the connection timing (for wireless sessions an 8 s ping
timeout and a 1 s wait before reconnecting after a connection error, up to 6
unacknowledged video frames), music back after a dropped session and a
screen density override.

It ships as three deltas, rebuilt from the car's stock files and the sources
in `src/hud/` (no stock or decompiled code is in the repo):
- `patches/universal/HKMC_GPM.tbt.b0a8811e.lpd` and
  `patches/universal/HKMC_Navi_ExSL.tbt.16e7883d.lpd`, keyed to the code in
  the stock `.odex`: the Ioniq 5 US and Canada 260903 set takes them through
  its `code` lines, and so would an unlisted car whose apps have that code.
  The Palisade (`lx2pe`) has the same code: its set takes this GPM through a
  `code` line ahead of its own build (added with the cluster cards) and
  keeps its own navigation app.
- `patches/universal/HKMC_GPM.ev.b0a8811e.lpd`: the same GPM plus the EV build
  (`ev/`), keyed to the same code, which the 260903 sets with the EV features
  take (the Ioniq 5's and the EV6's) unless `EVERGREEN-NO-EV` is set.

## Switches

Each switch is a system property, `persist.eg.<name>`, on only at `1`
(unset, empty or anything else is off unless the table says otherwise), read
at most every 2 s unless noted. The install doesn't set them yet: set one by
hand from a shell, as root (`setprop persist.eg.<name> 1`).

| Property | What |
|---|---|
| `ar_hud` | The car's 3D turn view inside the turn window, the car's own arrows for forks, merges and lane changes, and the junction feed's exits and forks, the distance and bar counted down between the phone's updates (every 250 ms). Also, only while it is 1: the destination's street line at arrival; no frame the same as one sent under a second before; the car's speed checked against the phone's (`files/evergreen/car-speed-unit-ok`); the navigation app passes its trap frames (for the view's distance bar) to GPM |
| `aa_lanes` | The lane box: the phone's lanes as the car's own navigation shows its own (one arrow per lane, lit or grey, day colours), with the distance box beside them. Off (and `car_lanes` off), GPM's `sendLanes` runs as the base has it and GPM sends no lane distance; at the end of guidance GPM blanks the box only if it drew a distance in it |
| `car_lanes` | The lane box (as `aa_lanes`) with the car's own lanes in it, at the turn's junction, at the junctions on the way, and where the phone sends none; the navigation app passes its lane frames and distance to GPM only while it is 1 |
| `side_roads` | With `ar_hud`, where the 3D turn view's other roads at the junction (code 13's side streets) come from: `map` (also unset or any other value), the car navigation's map, the junction the feed matches, as before the switch; `lanes`, a road for every way the step's own lanes point (all lanes: straight 0, slight 45, turn 90, sharp 135 each side; U-turns none), where that gives two roads or more and one of them is the arrow's own way, else no junction from the map (a slight turn keeps its fixed picture, the road going on straight beside it); `both`, the lanes' picture where there is one, else the map's; `off`, no junction from the map, the slight turn's fixed picture kept. Only the side streets change: the arrow, the exits, forks and the junction match are the same in each. The phone's keep left or right is the fork with its side lit, whatever the map or the lanes say, and gets no other road in any of them; the straight arrow is only for going straight. The picture a turn's 3D view starts with holds to the junction: a map match that comes later, or is lost, doesn't change it (a side it adds to a fork or exit without one does), and a reroute picks it again. The lanes are the step's: a dump's go with the first maneuver callback its maneuver type fits (event and side), at once for a new step, else with that callback's distance; a new maneuver never shows the last one's, and a reroute drops them. |
| `night_hold` | Day and night (the phone's and the lane colours') as the car's screens when its theme follows hours or the sun, else kept through tunnels and shade (below); the navigation app passes its tunnel state to GPM only while it is 1 |
| `aa_resume` | Music back after a dropped session (below); read once per session |
| `aa_dpi` | Android Auto's screen density, 100-320; unset, or 240 (the car's own), is no override |
| `aa_link` | The connection timing: a wireless session's ping timeout 8 s (GPM's 3 s; the session ends when the phone's answer is that late), the next try after a wireless connection error after 1 s (GPM's 3 s), up to 6 video frames waiting for the phone's acknowledgement (GPM's 4). Off, GPM's own values pass through unchanged (`AaLink`). Read as a session starts, and at each error |

Whatever the switches: "Exit N" goes before a roundabout's road name (`Exit 3 · Ramp`, or `Exit 3` alone
for a blank name), from the approach through Google's separate exit step, as the card is drawn from
the angle and can be far from the exit taken; not for an entry-only step, an exit number that doesn't
fit the angle, or a name that already starts with "Exit ".

Whatever the switches: the road name comes first on the cluster's road line. A turn's text is the
step's instruction; the step block also carries the plain road name. When the road name is in the
instruction, line 1 is the instruction up to the end of the road name (an exit number before it
stays) and line 2 what follows (signposts, an address); an instruction without the road name goes
on line 2 under it, and a blank instruction (some apps' roundabouts) gives the road name alone,
after "Exit N". The instruction stays as the app sent it when the road name is blank, when nothing
follows it, or when line 1 would not fit a cluster line; line 2 too wide is cut with "…" so neither
line runs past the cluster's (`NameLines.roadFirst`, widths erring wide: a cluster line holds 21 digits, 20 capitals or
15 W's, and a line 1 too long hides line 2). A roundabout step that would get two lines keeps its instruction. The HUD shows line 1, or
both joined when they fit (`forHud`).

Whatever the switches: the cluster's road line of one line too wide for line 1 goes out as two lines, so that line 1
always shows whole (`NameLines.forCluster`, in the road name's hook, after everything above). Line 1 ends at
` · ` or ` • ` (after an exit's number) when line 2 then fits whole, the later such one. Otherwise at the natural
break that leaves it longest and still fitting: ` · ` and the other separators (` • `, ` / `, ` - `, ` – `, ` — `),
dropped as the line break takes their place; a comma, semicolon or colon, which ends line 1; before ` (`; or the end
of the step's road name when the line is the step's instruction (`TurnFormat.stepRoadIn`). Without one, at the last
space that fits and is a good one, keeping names together. Line 2 doesn't start with a word of one letter or digit
(an exit's number, a route's direction), a street type (`STREET_TYPES`: St, Ave, Rd… and their full forms, any case)
or a name suffix (`NAME_SUFFIXES`: Jr, Sr, II…), each staying with the word before it. A direction (`DIRECTIONS`: N,
S, E, W, NE…) is a route's or a street's when the word before it has a digit or is a street type ("I-90 W", "St N"),
else the next name's prefix, which starts line 2 and doesn't end line 1. St and Dr are street types only at a name's
end (last, or before a direction, a number, punctuation or a lower-case word); before a name they start it (Saint,
Doctor). "Exit" doesn't end line 1 before its number. Line 1 doesn't end on a small word (`SMALL_WORDS`: to, toward,
the…, in lower case), which goes to line 2, unless line 1 is small words only and no other space is good. Without a
good space that fits, or when the good one would have the cluster cut 8 digit widths (`LOT_CUT`, about a long word)
more of line 2, at the last space that fits; with no space that fits, line 1 is cut with "…" and line 2 is the rest. Line 2 is whatever remains, cut by the cluster if it
must. A line that fits, or has two lines already, is sent as it is, and the HUD's road name is unchanged.

Whatever the switches: under phone guidance the navigation app mutes its own compass frames (with
some others), and once the route ends the car sends a compass only when the heading moves on
by a 22.5° step, so a parked car's cluster would show its loading ring until then. The navigation app keeps
the latest compass, sent or muted, and the first of its frames after the route ends (it sends one
about every second) starts a thread that, 1 s after that end, sends it once unless a route has
started again, then ends.

Two lines at most: the cluster draws a line break as a second line and has room for two, so no
name goes out with more. Every name GPM sends to the cluster or the HUD (the road name, the HUD
list's road name, the destination name from both its senders, the turn list's names) comes last
out of `NameLines.atMostTwo`: a name with one break or none is sent as it is; with more, or with
another separator (CR, vertical tab, form feed, NEL, line or paragraph separator), the first line
stays and the others join the second with ` · `, blank lines dropped. The turn list's exit number is not a name and is left alone.

The HUD list's road name is one line (`NameLines.forHud`): the HUD draws a line break as nothing,
running the two lines together, and shows one line of about 16 digits, then cuts it with its own
"...". Two lines go out as `line 1 · line 2` when that fits (`hudWidth`, in digit widths: digits
1, capitals 0.95, lower case 0.75, narrow letters and spaces 0.4, wide 1.25, CJK and Hangul 1.6; at
most 16), otherwise as line 1 alone, so the HUD's cut never falls in the second line. `patch_hud_smali.py`
stops the build if any String written into a cluster frame, or the HUD list's bytes, does not come
straight out of `NameLines` or the name hooks, or if their number (5) changes, so a new text path
has to be guarded and counted; `build.sh` runs the same check (`check-names`) on the EV tree. The
other text GPM hands the car (the song title and artist, the connected-phone message) is not a
navigation name and is not checked.

Day and night (`persist.eg.night_hold`, on at 1): in automatic dimming GPM's night mode
follows the car's light sensor, which goes dark in a tunnel and under bridges and trees, while the
car's screens follow its theme and the cluster keeps its day theme through those. `LaneLogger.nightFor`,
called from GPM's `setNightMode` with the value it computed, gives back the one GPM keeps and
reports to the phone, and the lane colours follow the same value. When the theme follows scheduled hours or sunrise and sunset (the theme
service's `getMode()` 2 or 3), that is the system night mode the theme service sets at each change
(`UiModeManager.getNightMode()`: 2 night, 1 day; this car's Android applies it outside car mode
too), at once and whatever the light sensor says. A change of it is a configuration change, on
which GPM, while a session is up, sets its night mode again and sends it to the phone if it
changed. With a fixed theme (always light or always dark), or a mode or night mode that can't be
read, the light sensor, held: a turn to night is withheld while the car is in a tunnel (the
navigation app's tunnel state, sent to GPM on each change and every 5 s in one; a state not heard
again for 15 s lapses, and a tunnel withholds night for 10 minutes at most), for up to 60 s after a
tunnel when the dark began in it, and otherwise until it has lasted 15 s. A turn to day, a night or
day chosen by hand, and the first value of a session pass at once. While a night is withheld GPM
checks once a second, then sets its night mode again and sends it to the phone.

Driver-assist map feed (`persist.eg.ar_hud`): the navigation app's
`NativeCall.sendClusterADASUnited` hands its
arguments to `LaneLogger` first thing; while `persist.eg.ar_hud=1` it copies each `0x31`-`0x33`
horizon packet into a ring allocated once (256 slots of at most 64 bytes, the cap taken before the
copy), with no allocation or I/O on the engine's thread and nothing thrown, and the logger thread
drains them and forwards decoded junctions to GPM over `com.evergreen.CAR_LANES`
(`kind="adas"`) so the turn view shows the car's own freeway exits (`17`/`18`), multi-lane forks (`25`),
diverging branches past `STRAIGHT` (`13` + `SIDE`) and crossing side streets (`SIDE` on `13`).

Music back after a drop (`MediaResume`, switch `persist.eg.aa_resume`: on
at 1, read once per session): GPM's session start
(`GalConnectionSession.initializeGal`), end (`finalizeGal`) and each media
status it takes (`GalConnectionSession$3.onMediaStatus`, state 2 = playing)
are handed to it. When a session ends while the phone last reported playing,
and the next begins within 120 s, that session's first media status decides:
not playing, and one MEDIA_PLAY press (126, down then up) goes to it on GPM's
main thread, the way a steering-wheel key is forwarded
(`GalConnectionSession.sendKeyEvent(key, action, 0)`). Each session decides
once, and that uses up the drop; a session that ends before any media status
leaves the drop as it was.

The custom key (`ConnectivityKey`): with the head unit's custom key set to
Phone Projection (keycode 279), one short press makes the car's mode manager
send `GPM_CUSTOM_SHORTCUT` (GPM brings Android Auto's screen forward unless it
is already in front) and makes PhoneProjection open its connectivity pop-over
(`WirelessAlertDialogActivity`, `popup_type` 7-10, which only this key opens).
GPM's key listener (`GalReceiverService$6.onAllKeyForService`) starts a press
at the key's first down and keeps GPM's own check of AA in front then
(`d.cd()`, which looks past HKMC pop-ups). If AA was not in front, GPM's
shortcut receiver (`GalReceiverService$13.onReceive`, just before it starts
AA's screen, for a hardware-key shortcut only) marks the press, and a pop-over
that starts after that (`GalReceiverService$3.onActivityStarting`) is armed.
When it resumes (`onActivityResume`; it registers its close receiver in
`onCreate`), within 3 s of the key down, GPM sends PhoneProjection's own close
broadcast (`com.daudio.app.PhoneProjection.WIRELESS_CLOSE`, a bare intent, as
PhoneProjection sends it), and once more 0.8 s later if the pop-over is still
on top. A press that found AA in front, a pop-over that started first, any
other pop-up type of that activity (one starting cancels the press) and
anything late leave the pop-over as PhoneProjection shows it; each key down
drops what the last press left. Each decision is one `connectivity-key` line
in the system log (tag `Leafia`), with the pop-up type and times in ms.

## What is where

| Path | What |
|---|---|
| `src/hud/gpm/src/` | `TurnFormat` (turn, roundabout, ahead and AR HUD formatting, smooth distance), `LaneLogger` (lane frames, car lanes, distance box, density override), `MediaResume` (music back after a drop), `ConnectivityKey` (the custom key's pop-over), `AaLink` (the connection timing), compiled into GPM |
| `src/hud/gpm/stubs/` | For javac only: `NavigationCluster` (the real class is in the car's `automotive.jar`), and `GalConnectionSession` and `sink/d/d` (GPM's own) |
| `src/hud/gpm/test/` | `TurnFormatTest`, `LaneLoggerTest`, `MediaResumeTest`, `TbtReplayTest`, `ConnectivityKeyTest` and `AaLinkTest` with small `android.os` shims; `DriveReplayTest`, recorded callbacks in `test/fixtures` (numbers and lane strings only) replayed in virtual time; `ClusterBudgetTest` (the sends to the cluster through those drives, by kind and per minute, against the build before the lane box sequence, and no repeats but the named keep-alives); `PerfBudgetTest` (allocation and time of the lane box rebuild, the junction verdicts and the bar, on C1 only so every allocation counts); `sh src/hud/gpm/test/run.sh` |
| `src/hud/navi/src/`, `src/hud/navi/stubs/` | The navigation app's `LaneLogger` (the car's lanes for GPM, the driver-assist feed's tap), and a `NaviConfig` stub |
| `src/hud/navi/test/` | `NaviLoggerTest`; `NaviPerfTest` (the tap allocates nothing over 100,000 calls, on and off); `adas_alloc_check.py` (the tap's path on the engine's threads allocates nothing, from `javap`); `patch_smali_test.py` (the tap's hook: the first statement, the parameters in order, no result taken; the car-lanes hook inside the app's lane-frame drop (#42), refused without it); `sh src/hud/navi/test/run.sh` |
| `src/hud/patch_hud_smali.py` | Every hand edit to the apps' own smali (GPM: `GpmNaviTBTManager`, `VideoSink`, `sink/b/l`, `GalReceiver`, `GalReceiverService$ConnectionHandler`, `GalConnectionSession`, `GalConnectionSession$3`, `GalReceiverService$3`, `$6`, `$13`; navigation: `sendClusterData`, cluster messages, status calls, the driver-assist feed's entry), as anchored edits |
| `src/hud/gpm/test/patch_smali_test.py` | The connection timing's three hooks only add the pass through `AaLink` (nothing of GPM's changes) and refuse other shapes; the `MediaResume` and `ConnectivityKey` hooks; the destination path and the roundabout hand-over to GPM's method; the name hooks, the turn list's names through `NameLines` and the check that every name sent is; the check of our calls and field references into GPM's classes (run by `src/hud/gpm/test/run.sh`) |
| `src/hud/build.sh` | The whole rebuild, and the check against the committed set |
| `src/hud/steps.sh` | The build steps `build.sh` runs (odexdex, baksmali, compile, smali) |
| `tools/test-hud-build.sh` | Those steps, the smali edit script and `mkdelta.py` on a made-up app, with no stock files (CI): no edits give the base dex back byte for byte, a test edit and a compiled class change only what they should, the delta rebuilds the result |

Each edit names its method; the `.method` line must occur once in the class
and the anchor once in that method, or the run stops. `aheadType`, replaced
whole, and `setRoundAboutDisplayType`, kept whole under a new name behind ours,
are checked by the sha256 of their base text instead of carrying it. The script
also stops if a class it installs already exists, if an edit calls a method our
classes don't have, or if our classes or edits name a method or field of the
app's own classes that the base doesn't have (a stub that drifted); on the car
that would be a `NoSuchMethodError` or `NoSuchFieldError`, or if a name for the cluster
or the HUD skips `NameLines` (above).

## Base

The base is the committed universal turn-by-turn build of each app at
`BASE_REV` (`34c338d`, `beta/1.5` with the cluster cards): `build.sh` takes the
code out of the stock `.odex` (`lpatch-host odexdex`), applies
`patches/universal/<App>.tbt.<code>.lpd` as it was at that commit
(`git show`, so the clone needs that commit: not shallow), checks that it gives
that build's dex (`23c0fa69` and `668e5383`), and disassembles it with
`baksmali d --api 18`. The edits here go on top, and the fixes already in
those builds stay:
- GPM's Android Auto roundabout fix (a lone `ROUNDABOUT_ENTER` sent the
  roundabout way from `onNextTurn`, a missing exit angle guessed from the exit
  number, an exit with no side taken as right). `setRoundAboutDisplayType` is
  kept whole as `setRoundAboutDisplayTypeBase`; ours hands `TurnFormat` the
  roundabouts it draws by angle (event 13 with an angle, or with neither an
  angle nor an exit number) and everything else (events 11 and 12, and 13 with
  an exit number but no angle) to GPM's.
- GPM's cluster cards (`leafia*` in `GpmNaviTBTManager`): the 3D roundabout's
  direction on a 45-degree grid, the side street for a roundabout, a ramp's
  card (`leafiaRamp0`) and the exit cards by region (`leafiaNaExit`: 164, 165
  and 163 on North American units, else GPM's 81, 82 and 86). The turns-ahead
  rows take ours (`TurnFormat.getAheadType`) in place of `leafiaAheadType`, and
  `start()` asks `leafiaNaExit` once for the right exit's code and tells
  `TurnFormat.setExitCards`, so every exit card of ours (the rows, the main
  card outside the window, the HUD's) follows the same rule. A fork with no
  side gets the fork card (0xac) inside `leafiaRamp0`, where the base sets none.
- The navigation app's lane-frame drops (0x17ef) while a phone guides, in
  `sendClusterData` and `NativeCall.sendClusterParser`. Both stay; the car-lanes
  hook runs inside the `sendClusterData` drop, just before its return.

The EV build is this GPM tree plus `ev/gpm-ev` and
`ev/tools/patch_gpm_smali.py`, unchanged (`notes/ev-features.md`), so it needs
no edits of its own here.

## Rebuild and verify

Tools as in `notes/ev-features.md`: smali/baksmali 2.5.2 (Ubuntu's
`libsmali-java`, or `SMALI_JAR`/`BAKSMALI_JAR`), Android `platforms;android-19`
and `build-tools;34.0.0` under `ANDROID_HOME`, a JDK that still takes
`-source 8` (tested with OpenJDK 17 and 25), the host `lpatch`
(`cc -DHOST -O2 -o tools/lpatch/lpatch-host tools/lpatch/lpatch.c`), and
Python with `bsdiff4` (`tools/requirements.txt`). Stock files: the car's
`HKMC_GPM` and `HKMC_Navi_ExSL` `.apk`/`.odex` (a port kit's
`LEAFIA/private/stock`); `build.sh` checks them against
`patches/neev23_260903/stock`.

```
ANDROID_HOME=<sdk> PYTHON=<python with bsdiff4> \
sh src/hud/build.sh <stock dir> <work dir outside the repo>
sh src/hud/gpm/test/run.sh
sh src/hud/navi/test/run.sh
```

`build.sh` compiles our Java (javac `-source 8 -target 8` against
android-19, d8 `--min-api 19`, baksmali), applies `patch_hud_smali.py` to the
base trees, assembles with `smali a -j 1 --api 18` (one thread: more give a
different, equivalent dex each run), builds the EV tree, then runs
`lpatch-host zipadd` and `tools/mkdelta.py` (the universal deltas from the
code dex, the EV one from the stock `.odex`). With no edits and no sources it
gives back the base builds byte for byte: the round trip through baksmali and
smali 2.5.2 is exact. For each delta it compares the dex md5 with the target
in the committed `.lpd`, `patches/universal/manifest` and the set's `code`
line, the APK md5 on this stock APK with `patches/universal/results` (the EV
build: with the set's `+ev` line), the `.lpd` bytes, and the smali of our dex
with the committed one's. The `.lpd` bytes are reported but don't fail the
check when the dex is the same: bsdiff's output varies by platform (on
Ubuntu 24.04 with Python 3.12 the committed deltas don't come back byte for
byte either; on Fedora with Python 3.15 they do). With JDK 17 and Ubuntu's
`libsmali-java` the dex, APK and smali are the same as with OpenJDK 25 and the
smali 2.5.2 release jars.

The committed deltas are still `beta/1.5`'s. The sources here are ahead of
them, so until the stage that rebuilds the deltas, `build.sh` reports
`DIFFERS` for all three builds (the GPM, the EV GPM and the navigation app)
and exits 1, after applying every edit and passing the patcher's checks:

```
HKMC_GPM.tbt: dex <md5> DIFFERS (committed <md5>)
  universal/manifest DIFFERS (committed <md5>), neev23_260903 code line DIFFERS (committed <md5>)
  apk on stock 66ceb9f7: <md5>, universal/results DIFFERS (committed )
  lpd DIFFERS, smali DIFFERS (<work dir>/cmp/HKMC_GPM.tbt.smali.diff)
HKMC_GPM.ev: dex <md5> DIFFERS (committed <md5>)
  neev23_260903 +ev code line DIFFERS (committed <md5>)
  apk on stock 66ceb9f7: <md5>, universal/results DIFFERS (committed )
  lpd DIFFERS, smali DIFFERS (<work dir>/cmp/HKMC_GPM.ev.smali.diff)
HKMC_Navi_ExSL.tbt: dex <md5> DIFFERS (committed <md5>)
  universal/manifest DIFFERS (committed <md5>), neev23_260903 code line DIFFERS (committed <md5>)
  apk on stock 98ed8950: <md5>, universal/results DIFFERS (committed )
  lpd DIFFERS, smali DIFFERS (<work dir>/cmp/HKMC_Navi_ExSL.tbt.smali.diff)
```

The work dir holds decompiled trees (`*-base-smali`, `*-tbt-smali`,
`gpm-ev-smali`, `cmp/`): keep it private and delete it when done.

## Changing a build

Edit the Java or `patch_hud_smali.py` and run `build.sh`: it reports `DIFFERS`
and writes `<work dir>/cmp/<name>.smali.diff`, the change against the
committed build. Then, from `<work dir>/out`:
- copy `HKMC_GPM.tbt.b0a8811e.lpd`, `HKMC_GPM.ev.b0a8811e.lpd` and
  `HKMC_Navi_ExSL.tbt.16e7883d.lpd` into `patches/universal/`;
- put the new dex md5s in `patches/universal/manifest` and in the `code` lines
  of every set that takes them (`grep -l b0a8811e patches/*/manifest`; the EV
  one in the `2_tbt+ev code HKMC_GPM` lines), and the new APK md5s in the
  `patches/universal/results` rows for the stock APKs `66ceb9f7` (both GPMs)
  and `98ed8950`. A set with another stock GPM APK (the EV6 260903's
  `1727919d`) needs its own rows, made with `lpatch-host zipadd` on that APK;
  a result missing from `results` makes `compat-built.py` leave the app out
  of the car's built list, and one wrong md5 sends every car of the set to
  basic mode;
- run `tools/compat-built.py` (never `--release`), `build.sh` again (all
  `same`), the host tests, and the mock install, comparing its `installed.md5`
  with the last build's: only `HKMC_GPM` and `HKMC_Navi_ExSL` should differ
  (the mock's own stand-ins, `system/bin/dexopt` and `system/xbin/nemesis`,
  differ on every run).

A smali anchor that no longer fits stops the script; fix the edit rather than
loosening the check.

