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
night kept through tunnels and shade, and the turn-by-turn and cluster
loggers. Outside the cluster, in GPM: the custom key's connectivity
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
  keeps its own navigation app; `tools/mkuniversal.py` leaves these two lines
  alone (`BUILT_ELSEWHERE`).
- `patches/universal/HKMC_GPM.ev.b0a8811e.lpd`: the same GPM plus the EV build
  (`ev/`), keyed to the same code, which the 260903 sets with the EV features
  take (the Ioniq 5's and the EV6's) unless `EVERGREEN-NO-EV` is set.

## Switches

Each switch is a system property, `persist.eg.<name>`, on only at `1`
(unset, empty or anything else is off unless the table says otherwise), read
at most every 2 s unless noted. The install sets those with a marker:
an empty file of that name next to `NEMESIS.data` on the install drive sets
its switch to 1 and records that it did (`/data/nemesis/wireless.carplay.aa.hud.<name>`);
an install without the marker, or the uninstall, sets a switch it set back
to 0. A switch set another way (`setprop` from a shell, as root) is left as it is.

| Property | Marker | What |
|---|---|---|
| `ar_hud` | `EVERGREEN-AR-HUD` | The car's 3D turn view inside the turn window, the car's own arrows for forks, merges and lane changes, and the junction feed's exits and forks, the distance and bar counted down between the phone's updates (every 250 ms). Also, only while it is 1: the destination's street line at arrival; no frame the same as one sent under a second before; the car's speed checked against the phone's (`files/evergreen/car-speed-unit-ok`); the navigation app passes its trap frames (for the view's distance bar) to GPM |
| `aa_lanes` | `EVERGREEN-AA-LANES` | The lane box: the phone's lanes as the car's own navigation shows its own (one arrow per lane, lit or grey, day colours), with the distance box beside them. Off (and `car_lanes` off), GPM's `sendLanes` runs as the base has it and GPM sends no lane distance; at the end of guidance GPM blanks the box only if it drew a distance in it |
| `car_lanes` | `EVERGREEN-CAR-LANES` | The lane box (as `aa_lanes`) with the car's own lanes in it, at the turn's junction, at the junctions on the way, and where the phone sends none; the navigation app passes its lane frames and distance to GPM only while it is 1 |
| `side_roads` | | With `ar_hud`, where the 3D turn view's other roads at the junction (code 13's side streets) come from: `map` (also unset or any other value), the car navigation's map, the junction the feed matches, as before the switch; `lanes`, a road for every way the step's own lanes point (all lanes: straight 0, slight 45, turn 90, sharp 135 each side; U-turns none), where that gives two roads or more and one of them is the arrow's own way, else no junction from the map (a slight turn keeps its fixed picture, the road going on straight beside it); `both`, the lanes' picture where there is one, else the map's; `off`, no junction from the map, the slight turn's fixed picture kept. Only the side streets change: the arrow, the exits, forks and the junction match are the same in each. The phone's keep left or right is the fork with its side lit, whatever the map or the lanes say, and gets no other road in any of them; the straight arrow is only for going straight. The picture a turn's 3D view starts with holds to the junction: a map match that comes later, or is lost, doesn't change it (a side it adds to a fork or exit without one does), and a reroute picks it again. The lanes are the step's: a dump's go with the first maneuver callback its maneuver type fits (event and side), at once for a new step, else with that callback's distance; a new maneuver never shows the last one's, and a reroute drops them. With `tbt_log`, each code-13 frame's `cluster-TBTInfo` line ends `side=lanes`, `map`, `fixed` or `none` |
| `night_hold` | `EVERGREEN-NIGHT-HOLD` | Day and night (the phone's and the lane colours') as the car's screens when its theme follows hours or the sun, else kept through tunnels and shade (below); the navigation app passes its tunnel state to GPM only while it is 1 |
| `aa_resume` | `EVERGREEN-AA-RESUME` | Music back after a dropped session (below); read once per session |
| `aa_dpi` | | Android Auto's screen density, 100-320; unset, or 240 (the car's own), is no override |
| `aa_link` | `EVERGREEN-AA-LINK` | The connection timing: a wireless session's ping timeout 8 s (GPM's 3 s; the session ends when the phone's answer is that late), the next try after a wireless connection error after 1 s (GPM's 3 s), up to 6 video frames waiting for the phone's acknowledgement (GPM's 4). Off, GPM's own values pass through unchanged (`AaLink`). Read as a session starts, and at each error |
| `aa_hevc` | | Android Auto's video offered as H.265 (codec type 7) instead of H.264 (3), once a test at GPM's start has found the H.265 library and a decoder (below). Read as GPM's service starts (on takes effect after a restart) and as each session starts (off takes effect then) |
| `tbt_log` | `EVERGREEN-TBT-LOG` | The loggers (below), and `files/evergreen/aa-state` (each Android Auto session's start and end, with the car's speed), for a service that saves the system log when a session drops |
| `detailed_logs` | | Names in the logs (below) |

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
must. A line that fits, or has two lines already, is sent as it is; so is the name
probe's text, and the HUD's road name is unchanged.

Whatever the switches: under phone guidance the navigation app mutes its own compass frames (with
some others), and once the route ends the car sends a compass only when the heading moves on
by a 22.5° step, so a parked car's cluster would show its loading ring until then. The navigation app keeps
the latest compass, sent or muted, and the first of its frames after the route ends (it sends one
about every second) starts a thread that, 1 s after that end, sends it once (`compass-resend` in its
log) unless a route has started again, then ends.

The loggers write in each app's
own files folder, `files/evergreen/` (0700: the app's uid and root only;
GPM is `com.google.android.projection.sink`, the navigation app
`com.mnsoft.navi`), rotating as before. Unless `persist.eg.detailed_logs` is
1, each destination, street or crossroad name is logged as its length
(`<n chars>`), the navigation app's value arrays (they may be positions) as
their count (`<n values>`), and the bytes that may carry text (the
navigation app's `sendClusterData` bytes and `sendClusterParser` frames,
GPM's `TurnListNew`) as their length (`<n bytes>`). A name that is logged is escaped (`\\`,
`\n`, `\r`, `\t`): some apps put a line break in a name. The turn-by-turn numbers
(int arrays) and lane frames are logged as they are. Lines for the system log
use the tag `Leafia`, which the `EVERGREEN-TRACE` capture takes.

Cluster probe (`debug.eg.tbt_probe`, not persistent, so a restart clears it;
Android 4.4 lets the shell user set `debug.*` properties): for filming what the cluster and HUD draw
for each code while parked. Unset or empty, nothing changes. Set to `CODE`,
`CODE:ANGLE`, `CODE:ANGLE:SIDE` or `CODE:ANGLE:SIDE:COMBI` (code 0-255, angle in
degrees, SIDE the side-street bits 0-65535, COMBI the combined side street 0-4)
while guidance is active, every turn frame and the HUD list's current row carry
exactly that code and angle at the real distance, whatever the window. The side
street is SIDE when given, else 0 below 64 and 65535 from 64; COMBI, when given,
replaces GPM's combined side street. Any other value is off. GPM reads it every
500 ms only while guidance is active; a change has the cluster handler re-send
the frame (its message 3), so it shows within a second with a parked phone, and
is written back to `debug.eg.tbt_probe_seen` as parsed (`off` for a value it
refused), which the host reads to confirm. Each probe frame is a
`cluster-probe` line in the turn-by-turn log (code, angle, side street,
combined side street, distance, scale), each change a `cluster-probe-set` line,
when that log is on. While the car is known to be moving (GPM's speed above
0), both probes read as unset, so neither stands in for a real arrow or lane on
the road; stopped again, they come back at the next read.

Lane probe (`debug.eg.lane_probe`, not persistent): for filming what the cluster draws for each
lane piece while parked. Set to the first bytes of a lane frame in hex (`f1`, the lane count, `00`,
a status byte per lane, and from byte 19 three piece codes per lane; 2 to 43 bytes) while guidance
is active, the lane box shows exactly that frame, uncoloured, whatever the phone and the car say
about lanes. It is read with the cluster probe's switch every 500 ms; a change sends the box at
once, is written back to `debug.eg.lane_probe_seen` (the hex as taken, `off` for a value it
refused) and is a `lane-probe-set` line in the turn-by-turn log; the frame itself is a `lanes`
line as ever. Unset or empty, the box is built as before.

Turn pictures (`debug.eg.nav_image`, not persistent): GPM tells the phone its navigation service
takes symbols only (`ENUM`, with 480×480 16-bit pictures offered), so the turn message's picture
arrives empty from every app. Set to `1` before a session starts (from a shell, `setprop
debug.eg.nav_image 1`, then reconnect the phone), `GalReceiver.init` asks for pictures (`IMAGE`)
for that session; the choice is a `nav-cluster-type` line in the turn-by-turn log. Each new picture
(by CRC-32, at most 200 a process) is kept beside the log as
`turnimg-<n>-e<event>-s<side>-n<turn number>-a<angle>-<crc>.png` (`.bin` when it is not a PNG), and
the turn's `raw-turn` line gains its CRC (and the file name the first time). Unset, the setup is
GPM's own. Whether the phone still sends the turn's numbers and the newer blocks in `IMAGE` mode is
what a parked test checks first.

Protocol version (`persist.eg.gal_version`, or `debug.eg.gal_version`, which a restart clears and
which comes first while it is set): the Android Auto library asks the phone for protocol 1.6, and the
phone sends some navigation messages only to later versions: the vehicle energy forecast (0x8008) to
5.1 and later, route info (0x8009) perhaps to 7.0 and later. Set to `M.m` (from 1.6 to 99.99),
`GalReceiver.start` writes it to GPM's `files/evergreen/gal-version` just before each session's
link starts, and the library's version request (this car set's EV library, below) reads the file,
empties it and asks for `M.m`; any other value removes the file, and the request is 1.6 as before
(`debug.eg.gal_version` at 1.6, or at any other value, keeps a persistent version from the
sessions until a restart). Other libraries ignore the file. The choice is a `gal-version` line in
the turn-by-turn log, and the library logs the phone's answer (`Phone reported version major=%hu
minor=%hu`, tag `GalReceiver`, logcat's system buffer). The phone answers with its own version
and from then on treats the session as the version asked for, so audio and video can change with
it (no acknowledgement of each audio frame from 5.0, media and video options from 5.1 and 6.0,
which the head unit doesn't handle). The stock library answers a message it doesn't handle with an
"unexpected message" reply, on which a phone can reset the link. In a session whose request is 1.7
or lower (1.6 without a file) this library does the same, with the stock line `Sending unexpected
message on channel %d`. In a session that asks for more it sends no reply and logs the message
instead: the endpoint's own line (the media endpoints' `Failed to dispatch message of type %d
size=%lu`), then `Dropped unexpected message on channel %d` (tag `GalReceiver`, logcat's system
buffer). The library logs 0x8008 and 0x8009 as `raw-turn` lines of event 33 starting `M `
and `J ` (the length, then up to 600 bytes in hex), as it does the step (`S `) and position (`P `)
blocks, and parses neither. These lines hold the route: they stay with the logs.

H.265 video (`aa_hevc`): GPM offers the phone H.264 (codec type 3). With `aa_hevc` at 1 when
GPM's service starts (at boot), `AaHevc` tests once, on a thread of its own: the Android Auto
library must hold `video/hevc` (only `patch_library_hevc.py` adds it, so a set with another
library never passes), and a `video/hevc` decoder must be made and configured for 1920×1080, then
released. Once it has passed, each session that starts offers 7 (H.265); a failed test, one not
finished as the session starts, or the switch off keeps 3, and nothing waits for the test. On takes
effect after a restart, off at the next session. The test's result, each offer (with the reason
when the switch is on and it stays 3) and the type the phone's Setup chose are `aa-hevc` lines in
logcat (tag `Leafia`) and in the turn-by-turn log; the library logs the decoder's MIME as it starts
it. The library (`patch_library_hevc.py`, below): the Setup's parse takes 7 (on any media channel:
an audio Setup naming 7 would now parse and reach the audio sink, which doesn't check the type; the
audio focus request, which shares the parse code, still refuses it); the video sink takes a Setup
of 3, or of 7 when 7 was offered, and keeps its type for the session, as the decoder can be made
again without a new Setup; the decoder is `video/hevc` when both say 7; and with 7 offered each
video configuration carries field 10 = 7 as well as the service's field 1 (the configuration's
field 7, the viewing distance, which GPM leaves at 0 so it is never sent, is written as 10).
Whatever the switch, a decoder that can't be made no longer crashes GPM: the renderer stops, with
no picture until the next surface or resume. Open until a car test: whether the phone reads the
codec from field 1 or field 10 (both are sent), and whether it tries H.265 at protocol 1.6 or only
from 6.0 (the protocol version, above: `setprop debug.eg.gal_version 1.6` over a persistent later
version, then 6.0). A phone whose own encoder test fails sends a Setup of 3, which plays as H.264.
The head unit's own decoder takes H.265 only with its media libraries patched for it, which is a
package of its own.

Name probe (`debug.eg.name_probe`, not persistent): for filming how the cluster and HUD draw a
name while parked: line breaks (the cluster's road name takes one: two lines), how many lines and
characters fit, which characters the font has. While guidance is active, the names GPM sends carry
the probe's text instead. The value is `[TARGETS=]BODY`: TARGETS any of `r` (the cluster's road
name), `h` (the HUD list's road name, which GPM cuts at 39 characters), `d` (the destination name),
all three without it; BODY `ruler:L:C` (L lines, 1-8, of C characters, 1-80: the line's number,
then each column's last digit, with `A`, `B`, `C`... in place of 0 at 10, 20, 30...), `wide:L:C`
(the same with `W` between the markers), `words:C` (one line of C characters, 1-120, of two-digit
words, to see where a long name wraps or is cut), `glyphs:N` (set N, 1-3: two lines of arrows,
symbols and letters), or a text, `\n` a line break and `\\` a backslash. It is read with the cluster
probe's switch every 500 ms; a change sends the road and destination names again at once (the HUD
list with the frame), is written back to `debug.eg.name_probe_seen` (the targets, then the body as
parsed, a text as `text:<characters>`; `off` for a value it refused) and is a `name-probe-set`
line in the turn-by-turn log (the value as set, escaped, whatever `detailed_logs` says: it is the
operator's text). Held while moving, like the other probes.

Two lines at most: the cluster draws a line break as a second line and has room for two, so no
name goes out with more. Every name GPM sends to the cluster or the HUD (the road name, the HUD
list's road name, the destination name from both its senders, the turn list's names) comes last
out of `NameLines.atMostTwo`: a name with one break or none is sent as it is; with more, or with
another separator (CR, vertical tab, form feed, NEL, line or paragraph separator), the first line
stays and the others join the second with ` · `, blank lines dropped. The name probe's text goes
through it too. The turn list's exit number is not a name and is left alone.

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
checks once a second, then sets its night mode again and sends it to the phone. Each withheld turn
and its end is a `gpm-night-hold` line (`tunnel`, `tunnel-exit`, `shade`, then `released` or `over`),
each change of what decided (`theme`, `light` or `hand`) or of the night a `gpm-night-source` line
(with the light sensor's),
each tunnel state received a `car-tunnel-rx` line, when the log is on.

Driver-assist map feed (`debug.eg.adas_log`, and `persist.eg.ar_hud` for the forwarding): the navigation app's
`NativeCall.sendClusterADASUnited`, `sendClusterADAS20` and `sendClusterADASParser` each hand their
arguments to `LaneLogger` first thing; it copies each message into a ring allocated once (256 slots
of at most 64 bytes, the cap taken before the copy; for ints, 4 bytes each; doubles and strings only
counted), with no allocation or I/O on the engine's thread and nothing thrown. When `persist.eg.ar_hud=1`,
the logger thread drains
`0x31`-`0x33` horizon packets and forwards decoded junctions to GPM over `com.evergreen.CAR_LANES`
(`kind="adas"`) so the turn view shows the car's own freeway exits (`17`/`18`), multi-lane forks (`25`),
diverging branches past `STRAIGHT` (`13` + `SIDE`) and crossing side streets (`SIDE` on `13`). Setting
`debug.eg.adas_log=1` (not persistent; from a shell, `setprop debug.eg.adas_log 1`) additionally writes `evergreen_adas_navi.log` beside the navigation
log (4 MB, rotated the same way) as `adas-rx` and 10 s `adas-stat` lines (keep the log private, as it
may hold map positions).

While its log is on, GPM writes a `perf-stat` line once a minute while
guidance is active: the lane box's rebuilds (calls, builds, their time in µs,
total and the longest), waits for the junction verdict's lock over 0.1 ms, and
the sends to the cluster by kind (ours: `tbt`, `trap`, `lanes`, `remain`,
`hud`; GPM's own as its log hooks see them: `gpm-sub`, `gpm-crossroad`,
`gpm-turnlist`, `gpm-lanes`). The counters are primitives bumped where the
work is done; the line is made on the logger thread. The driver-assist log's
`adas-stat` line also gives the tap's time on the engine's threads (`put-ns`,
`put-ns-max`).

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
leaves the drop as it was. Each decision is one `media-resume` line in GPM's
log: `sent` or `skipped:<off|fresh|not-playing-at-drop|late|playing>`, with
the gap in ms and the two states (numbers only).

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
| `src/hud/gpm/src/` | `TurnFormat` (turn, roundabout, ahead and AR HUD formatting, smooth distance), `LaneLogger` (lane frames, car lanes, distance box, density override, logs), `MediaResume` (music back after a drop), `AaState` (the session line for the core's drop capture, with the loggers), `ConnectivityKey` (the custom key's pop-over), `AaLink` (the connection timing), `AaHevc` (the H.265 offer and its test), compiled into GPM |
| `src/hud/gpm/stubs/` | For javac only: `NavigationCluster` (the real class is in the car's `automotive.jar`), and `GalConnectionSession` and `sink/d/d` (GPM's own) |
| `src/hud/gpm/test/` | `TurnFormatTest`, `LaneLoggerTest`, `MediaResumeTest`, `TbtReplayTest`, `AaStateTest`, `ConnectivityKeyTest`, `AaLinkTest` and `AaHevcTest` with small `android.os` shims; `DriveReplayTest`, recorded callbacks in `test/fixtures` (numbers and lane strings only) replayed in virtual time; `ClusterBudgetTest` (the sends to the cluster through those drives, by kind and per minute, against the build before the lane box sequence, and no repeats but the named keep-alives); `PerfBudgetTest` (allocation and time of the lane box rebuild, the junction verdicts and the bar, on C1 only so every allocation counts); `sh src/hud/gpm/test/run.sh` |
| `src/hud/navi/src/`, `src/hud/navi/stubs/` | The navigation app's `LaneLogger` (its log, the car's lanes for GPM, the driver-assist feed's tap), and a `NaviConfig` stub |
| `src/hud/navi/test/` | `NaviLoggerTest`; `NaviPerfTest` (the tap allocates nothing over 100,000 calls, on and off); `adas_alloc_check.py` (the tap's path on the engine's threads allocates nothing, from `javap`); `patch_smali_test.py` (the tap's hooks: the first statement, the parameters in order, no result taken; the car-lanes hook inside the app's lane-frame drop (#42), refused without it); `sh src/hud/navi/test/run.sh` |
| `src/hud/lib/` | `patch_library_nav.py`: the EV library (or the turn-by-turn one) with the navigation channel's 0x8008 and 0x8009 logged and handled, the version request read from `gal-version`, and no reply to a message it doesn't handle in a session that asks for more than 1.7 (above); `navraw.s`, the code it appends; `emulate_nav.py`, the patched sites run in an emulator at any load address; `patch_library_hevc.py` on top of that: H.265 video when GPM offers it (switch `aa_hevc`, above), `hevcraw.s` the code it appends, `emulate_hevc.py` its tests (the library loaded and relocated as the linker would, each path run patched, as it was, and with each site put back) |
| `src/hud/patch_hud_smali.py` | Every hand edit to the apps' own smali (GPM: `GpmNaviTBTManager`, `VideoSink`, `NavigationStatus`, `SensorSource`, `sink/b/j`, `sink/b/l`, `GalReceiver`, `GalReceiverService`, `GalReceiverService$ConnectionHandler`, `GalConnectionSession`, `GalConnectionSession$3`, `GalReceiverService$3`, `$6`, `$13`; navigation: `sendClusterData`, cluster messages, status calls, the driver-assist feed's entries), as anchored edits |
| `src/hud/gpm/test/patch_smali_test.py` | The connection timing's three hooks only add the pass through `AaLink` (nothing of GPM's changes) and refuse other shapes; the `AaHevc` hooks (the codec type offered, between GPM's value and the native call; the Setup's type; the test after the service's `onCreate`); the `MediaResume` and `ConnectivityKey` hooks; the destination path and the roundabout hand-over to GPM's method; the name hooks, the turn list's names through `NameLines` and the check that every name sent is; the check of our calls and field references into GPM's classes (run by `src/hud/gpm/test/run.sh`) |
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
smali 2.5.2 release jars. A rebuild of the committed builds prints:

```
HKMC_GPM.tbt: dex 45c0fd9a2177b9f18e31cec323b46014 same
  universal/manifest same, neev23_260903 code line same
  apk on stock 66ceb9f7: 92859ebddd4426e488779cd09e829ed9, universal/results same
  lpd same, smali same
HKMC_GPM.ev: dex 80de45d5dac6ac2b176b502703f34d55 same
  neev23_260903 +ev code line same
  apk on stock 66ceb9f7: 19cd936b6bb75747f32be07ca4fd3022, universal/results same
  lpd same, smali same
HKMC_Navi_ExSL.tbt: dex 76ad5a8a96ceb08ffdea11b8c3d279b1 same
  universal/manifest same, neev23_260903 code line same
  apk on stock 98ed8950: 0b9b50944698caf8037ee5a954557397, universal/results same
  lpd same, smali same
all match the committed patches (results in <work dir>/out)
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
  differ on every run);
- update the expected lines above.

A smali anchor that no longer fits stops the script; fix the edit rather than
loosening the check.

### The library

This car set's EV library (`patches/neev23_260903/libautoreceiver_infobank.ev.lpd`, `75642c8b…`)
is the common EV library (`d83e9f44…`, `notes/ev-features.md`) with `src/hud/lib/patch_library_nav.py`
and then `src/hud/lib/patch_library_hevc.py` on top; the other sets keep the common one. The first
handles and logs the navigation channel's 0x8008 and 0x8009, and reads the version request from
`gal-version` (above). In a session whose request asks for more than 1.7 it keeps the router's
"unexpected message" reply from being sent: `MessageRouter::sendUnexpectedMessage` logs `Dropped
unexpected message on channel %d` and returns 0 without queueing the reply. At 1.7 and lower it
logs and queues as the stock library does. The library doesn't keep the version the phone reports
(it hands it to GPM), so the version request decides: it sets a byte just past `.bss` (the
writable segment grows by 4 bytes) for a request above 1.7 and clears it otherwise, once per
session. The second takes H.265 video when GPM offers it (switch `aa_hevc`, above). Each
docstring lists its sites. To rebuild it (Python with `capstone==5.0.1` and `unicorn`):

```
lpatch-host delta patches/common/libautoreceiver_infobank.ev.lpd <stock lib> <work>/lib-ev.so
python3 -I src/hud/lib/patch_library_nav.py <work>/lib-ev.so <work>/lib-ev-nav.so
python3 -I src/hud/lib/emulate_nav.py <work>/lib-ev-nav.so
python3 -I src/hud/lib/patch_library_hevc.py <work>/lib-ev-nav.so <work>/lib-ev-nav-hevc.so
python3 -I src/hud/lib/emulate_hevc.py <work>/lib-ev-nav-hevc.so
python3 tools/mkdelta.py <stock lib> <work>/lib-ev-nav-hevc.so patches/neev23_260903/libautoreceiver_infobank.ev.lpd
lpatch-host delta patches/neev23_260903/libautoreceiver_infobank.ev.lpd <stock lib> <work>/check.so
```

The stock library is `48ee793a…`. The patch refuses an input it doesn't know (md5, the bytes at each
site, the size, the last and the writable program header, the log line's place and that it is the
only one), checks the disassembly of the result, that the appended code reaches the byte, and both
log lines, and gives `510637a3…` (from the turn-by-turn library `afbfd0e6…`, `4d306345…`).
`emulate_nav.py` runs each reply case through a run of sessions at 1.6, 1.7 and later versions, on
the patched library, with the reply's three sites as they were, and with each put back alone, and
fails a write outside the writable segment or into its RELRO part. It prints `all ok` (on the
unpatched library
`FAILED: 113 checks`). `patch_library_hevc.py` takes only `510637a3…` and checks the same (and the
code its appended code branches to, Setup's vtable entry, and that `video/hevc` is not there yet);
it gives `75642c8b…`. `emulate_hevc.py` refuses a library without it, runs every case on the patched
library, on the same library with its sites as they were, and with each site put back alone, and
prints `all ok` (60 checks). Then the set's `2_tbt+ev file` line takes the new md5, and
`tools/compat-built.py` as above; in the mock install the library differs too. After a change to
`navraw.s` or `hevcraw.s`, `--assemble` (llvm-mc, ld.lld, llvm-objcopy) rebuilds the appended bytes
and compares them with the ones the script holds: put the new ones in `STUB`, and the disassembly in
`EXPECT`.
