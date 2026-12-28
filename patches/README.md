# Patch sets

One folder per car, plus `common/`. The head unit rebuilds the modified projection apps from its own stock files with these (see `packages/wireless-carplay-aa/scripts/build.sh`), so no modified app is shipped.

| Folder | Car | Firmware |
|---|---|---|
| `ev6/` | Kia EV6, US (`CVEV.USA.*`) | 260507 |
| `ev6_ca/` | Kia EV6, Canada (`CVEV.CAN.*`): same code as the US EV6, so its manifest uses the `ev6/` patches on Canada's own APKs | 260206 |
| `ev6_260903/` | Kia EV6, Canada 260903 (`CVEV.CAN.0000.V016.010.260903`, `CVEV.CAN.S5W_M.V016.010.260903`): its four apps run the same code as the Ioniq 5 US 260903 and its Android Auto library is the US one (#76), so its manifest is `neev23_260903`'s `code` lines and library line on its own stock files. Own menu fix. No EV lines yet | 260903 |
| `neev/` | Hyundai Ioniq 5, US (`NEEV.USA.*`, `NEEV23.USA.*`) | 260507 |
| `neev23_260903/` | Hyundai Ioniq 5, US (`NEEV23.USA.*`, `NEEV23SE.USA.*`, 2022 `NEEV.USA.*` and Canada `NEEV.CAN.0000.V016.010.260903` and `NEEV.CAN.S5W_M.V016.010.260903`, all with the same stock files): ported from `neev/`. EV build (`HKMC_GPM.ev.lpd`). Own menu fix (`HKMC_BtSettings.menu.2bf93271`) | 260903 |
| `neev_ca/` | Hyundai Ioniq 5, Canada 260206 (`NEEV.CAN.*`; on 260903 it takes `neev23_260903/`): its Android Auto library differs from the US one, so it carries its own library delta | 260206 |
| `nq5/` | Kia Sportage and Sportage Hybrid, US (`NQ5.USA.*`, `NQ5HEV.USA.*`; the hybrid's stock files are identical): ported with `tools/port.py` from an owner's kit, with the Ioniq 5 as reference; every class is identical, only the APK/odex wrappers differ. `patches/cars` maps only their 260507 firmware (V015) to it; on 260903 the installer tries the universal build | 260507 |
| `lx2pe/` | Hyundai Palisade, US (`LX2PE.USA.*`, 260903): CarPlay and Android Auto apps ported from the Ioniq 5 US 260507 build with `port.py`; its navigation app is the same code as the Ioniq 5's on 260903, so it takes that build (DiPO `service/q` merged by hand: accessor renames only around our fix). Own menu fix (`HKMC_BtSettings.menu.04adbc53`). |
| `cvev_kr/` | Kia EV6, Korea (`CVEV.KOR.*`): apps ported from the Ioniq 5 US 260507 with `port.py` (DiPO `service/q` merged by hand). No library line: its Android Auto library (`c4fbccdf`) is a Korean build the turn-by-turn library patch hasn't been ported to, so it stays stock and part 2 leaves it alone (`no-lib`). Own menu fix (`HKMC_BtSettings.menu.22363be5`). | 260902 |
| `dl3hev/` | Kia K5 Hybrid, Korea: kept, not in `cars` (no Wi-Fi hardware on the units checked) | 260902 |
| `neev_kr/` | Hyundai Ioniq 5, Korea: kept, not in `cars` (as above) | 260902 |
| `universal/` | For cars with no set of their own: patches keyed to the **code inside** each stock `.odex` (`lpatch odexdex`) rather than the `.odex` file, so they fit every car whose apps run that code, whatever its framework. `manifest`: `<part> app <App> <code md5> <patch> <result dex md5>` and `<part> file <library> <stock md5> <patch> <result md5>`. Made with `tools/mkuniversal.py <stock dir> <set>`; the installer (`scripts/universal.sh`) uses them only if every app and the library match, and then writes the car's own set to `patches/auto/` on the unit | any |
| `common/` | `libautoreceiver_infobank.so` for every car with the US stock library (a car with a different one has its own delta in its folder); `optional`: fixes applied wherever the stock file matches | |

`cars` maps a firmware product id prefix (`ro.build.product`) to a folder and a car name. The installer reads it, so adding a car needs no script changes.

## Files

- `<App>.tbt.lpd`: rebuilds the turn-by-turn version of the app's code from the stock `<App>.odex`.
- `<App>.bridge.lpd`: rebuilds the CarPlay-bridge version (turn-by-turn included).
- `stock`: md5 of each stock file this car must have (`<file name> <md5>`).
- `manifest`: one line per output: `<part> <app|file> <name> <patch> <md5 of the result>`. A `code` line (`<part> code <App> <patch> <md5 of the result dex>`) builds the app from the dex inside the car's own stock `.odex` (`lpatch odexdex`, as the universal build does), so a set can use a patch made from another car with the same app code without that car's stock APK here; the part's `stock` check still pins the exact `.odex` and APK. If the code doesn't match, the installer tries the next line for the same file, so a `code` line is always followed by a plain one. The EV6 sets use them for GPM (`universal/HKMC_GPM.{tbt,ev}.fcd92857.lpd`, the Ioniq 5 US 260507's code).

An `.lpd` holds the md5 of the exact stock file it needs and of the result. `lpatch delta` writes nothing unless both match.

## Adding a car

Have the owner run the **port** Leafia kit (`leafia-kit-port.zip`) on the new car and send its `LEAFIA/private` folder privately (`stock/` holds the projection apps and the framework), then:

```
tools/port.py --variant <name> --prefix <product prefix> --name "<car name>" --new-stock <dir> --new-fw <LEAFIA/private/stock/framework> --ref-stock <EV6 stock dir> --ref-fw <EV6 framework> --ref-builds <builds dir> --out-builds <dir>
```

`<dir>` holds the new car's `app/<App>.apk`, `app/<App>.odex` and `lib/libautoreceiver_infobank.so`.

It compares the new car's apps with the EV6's class by class:

- Classes that are identical, or that differ but carry none of our changes, are taken as they are.
- Classes that differ and carry our changes are merged automatically when the difference is only renamed members (obfuscation shifts between firmwares), or when our change applies cleanly as a 3-way patch.
- Anything else stops the port and is listed for a person to merge.

Every result is then checked: each reference inside the app must resolve, and every system call must exist in the new car's framework. If all checks pass, it writes `patches/<name>/` and adds the car to `cars`. The full builds in `--out-builds` stay private.

Ported this way, the Ioniq 5 comes out byte for byte identical to its hand-made set, and the K5 Hybrid class for class identical.

## The universal build (`universal/`)

A car's own set rebuilds each app from that car's exact stock `.odex`. An `.odex` is the app's optimised dex plus a header holding checksums of the framework it was made against, so cars whose apps run the same code have byte-identical dex inside different `.odex` files (the Ioniq 5 and Sportage on US 260507, for example). `lpatch odexdex` writes that dex out, and the universal patches rebuild the modified app from it.

On a unit whose product id isn't in `cars`, the installer takes the code md5 of each app the universal manifest names, and the library's md5. If every one has a line, it builds those apps (`odexdex` → `delta` → `zipadd` with the unit's own APK) and writes `patches/auto/{stock,manifest,product}`, this unit's own checksums in the usual set format, so the parts install and uninstall as for any car. One mismatch and nothing is generated: basic mode, as before.

After a new port, add its code to the universal list too: `tools/mkuniversal.py <stock dir> <set>` (lines for code already listed are replaced). EV builds (`+ev`) stay per car. The 260903 turn-by-turn GPM and navigation app (`2_tbt`, code `b0a8811e` and `16e7883d`) are built from source by `src/hud/build.sh`; `mkuniversal.py` keeps those two lines (`BUILT_ELSEWHERE`), so the Palisade, whose set builds the same code, keeps its own build in `lx2pe/`.

The list holds more than one version of an app: 260507 (from `neev`) and 260903 (DiPO from `lx2pe`, the GPM and the navigation app from `src/hud/build.sh`; iAP2 is the same code on both). Each app is matched on its own, so a car whose apps mix versions (as the Palisade's do: 260903 GPM, DiPO and navigation with the 260507 iAP2) still gets the full build, each app patched for its own code.

## Optional fixes (`common/optional`)

Fixes that aren't tied to one car's projection apps, listed in `common/optional` in the manifest's line format. The head unit applies each one only when its stock file is the exact one the `.lpd` was made from; otherwise it logs a skip and the install carries on.

- `HKMC_BtSettings.menu.<stock md5 prefix>.lpd` (part `5_menu`), one per stock version of the Bluetooth settings app: with our wireless features on, Settings > Phone Projection would open the wireless projection page, which has no CarPlay split-screen option and lists no phones paired through our bridge. On US/Canada units this keeps it on Device Connections, as on stock US firmware. Make one for a car with `tools/mkmenu.py <stock dir>` (it adds the line here); the unit uses the first line whose stock file it has.

## Making a set by hand

Needs the car's stock files (`app/<name>.apk`, `app/<name>.odex`, `lib/libautoreceiver_infobank.so`), the modified builds in the `2_tbt/<files>` and `3_bridge/<files>` layout, the host `lpatch` (`tools/lpatch/build.sh`) and `pip install --require-hashes -r tools/requirements.txt`:

```
tools/mkpatches.py <ev6|neev|dl3hev> <stock dir> <builds dir> patches
```

The installer's stock checksums (`comp/2_tbt`) and expected app checksums (`comp/3_bridge`) must match the new set.
