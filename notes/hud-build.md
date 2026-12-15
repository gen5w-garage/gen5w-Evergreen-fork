# Android Auto directions on the cluster and HUD: sources and rebuild

The 260903 GPM and navigation app ship as universal deltas. `src/hud/`
rebuilds them from the car's stock files: the base build, then smali edits and
classes of our own on top, then the deltas, each checked against the committed
one. No stock or decompiled code is in the repo.

The deltas:
- `patches/universal/HKMC_GPM.tbt.b0a8811e.lpd` and
  `patches/universal/HKMC_Navi_ExSL.tbt.16e7883d.lpd`, keyed to the code in
  the stock `.odex`: the Ioniq 5 US and Canada 260903 set takes them through
  its `code` lines, and so would an unlisted car whose apps have that code.
  The Palisade (`lx2pe`) has the same code, and its set takes this GPM
  through a `code` line ahead of its own build.
- `patches/universal/HKMC_GPM.ev.b0a8811e.lpd`: the same GPM plus the EV build
  (`ev/`), keyed to the same code, which the 260903 sets with the EV features
  take (the Ioniq 5's and the EV6's) unless `EVERGREEN-NO-EV` is set.

There are no edits yet (`patch_hud_smali.py` has empty lists and `src/hud`
has no classes), so the build gives back the committed builds byte for byte.
The changes to the cluster and HUD come on top of this, as sources and
tests, and the deltas change once, at the end.

## What is where

| Path | What |
|---|---|
| `src/hud/build.sh` | The rebuild: stock files in, the three builds out, each compared with the committed one. |
| `src/hud/steps.sh` | Its steps (code out of the `.odex`, baksmali, compile, smali), shared with the test below. |
| `src/hud/patch_hud_smali.py` | The smali edits per app, and the checks that every edit and call fits the base. |
| `src/hud/<app>/src`, `stubs` | Our classes per app (`gpm`, `navi`) and the stubs they compile against (none yet). |
| `tools/test-hud-build.sh` | The steps on a made-up app, with no stock files (CI runs it). |

## Base

The base is the committed universal turn-by-turn build of each app at
`BASE_REV` (`34c338d`, `beta/1.5` with the cluster cards). `build.sh` takes the
code out of the stock `.odex` (`lpatch-host odexdex`), applies
`patches/universal/<App>.tbt.<code>.lpd` as it was at that commit (`git show`,
so the clone needs that commit: not a shallow one), checks that it gives
that build's dex (`23c0fa69` and `668e5383`), and disassembles it with
`baksmali d --api 18`.

For GPM and the navigation app this is a round trip of the committed build
through baksmali and smali 2.5.2, which is exact: the base's own changes (the
cluster cards, the roundabout fix) are in that build, and this script doesn't
make them from source. The EV build is made from source: this GPM tree plus
`ev/gpm-ev` and `ev/tools/patch_gpm_smali.py` (`notes/ev-features.md`), which
takes the tree as its argument.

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
sh tools/test-hud-build.sh
```

`build.sh` compiles our Java (javac `-source 8 -target 8` against
android-19, d8 `--min-api 19`, baksmali), applies `patch_hud_smali.py` to the
base trees, assembles with `smali a -j 1 --api 18` (one thread: more give a
different, equivalent dex each run), builds the EV tree, then runs
`lpatch-host zipadd` and `tools/mkdelta.py` (each delta from the code dex).
For each delta it compares the dex md5 with the target in the committed
`.lpd`, `patches/universal/manifest` and the set's `code` line, the APK md5 on
this stock APK with `patches/universal/results` (the EV build: with the set's
`+ev` line), the `.lpd` bytes, and the smali of our dex with the committed
one's. The `.lpd` bytes are reported but don't fail the check when the dex is
the same: bsdiff's output varies by platform (on Ubuntu 24.04 with Python 3.12
the committed deltas don't come back byte for byte; on Fedora with Python 3.15
they do). The dex, APK and smali are the same with JDK 17 and Ubuntu's
`libsmali-java` as with OpenJDK 25 and the smali 2.5.2 release jars. A
rebuild prints:

```
HKMC_GPM.tbt: dex 23c0fa695e118afe11bd46266bf4291e same
  universal/manifest same, neev23_260903 code line same
  apk on stock 66ceb9f7: 21b964ce7c468b7db0702e54b3be9cc3, universal/results same
  lpd same, smali same
HKMC_GPM.ev: dex 6312e94a049859e356455a10fc8371d3 same
  neev23_260903 +ev code line same
  apk on stock 66ceb9f7: d8fcc4b6ec99e5f231e7fb781d74f0d8, universal/results same
  lpd same, smali same
HKMC_Navi_ExSL.tbt: dex 668e53833f81ef72f98bbc6fe7b237be same
  universal/manifest same, neev23_260903 code line same
  apk on stock 98ed8950: 54e16b7f067c4924aa1422f59ca1b457, universal/results same
  lpd same, smali same
all match the committed patches (results in <work dir>/out)
```

The work dir holds decompiled trees (`*-base-smali`, `*-tbt-smali`,
`gpm-ev-smali`, `cmp/`): keep it private and delete it when done.

`tools/test-hud-build.sh` runs the same steps on a made-up app, with no
stock files: its code in an odex, a base delta, then the patcher with no
edits (the base dex back byte for byte) and with one edit calling a class of
ours (only that call and that class added), and the new delta, which rebuilds
the result from the app's code and refuses other code.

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
