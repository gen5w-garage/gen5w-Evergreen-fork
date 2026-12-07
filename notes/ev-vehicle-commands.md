# Review: car-facing calls in the EV features (ev/)

Required by `CLAUDE.md`: "Vehicle commands only through the stock services, and
each new one gets its own review." This covers every binder call `ev/` makes
from inside GPM, as imported from egmp-aa-ev-feat v0.2.1 (commit `698cf3b`).

**Verdict:** the three preconditioning **commands are approved as they are.**
Evergreen needs **three changes before release**, all about the reads and the
logs, not the commands. They're listed under "Required changes".

## Commands (writes)

All in `ev/gpm-ev/src/.../Precond.java` (`HkmcVehicle.write`), sent to the stock
HEV service `com.hkmc.micom.hev` (`com.hkmc.hev.IHEVService`). These are the
same calls the car's own navigation makes when routing to a charger, and the
same ones the Precondition app (paytondevs/gen5w-preconditioning) sends.

| Txn | Method (from the car's framework) | Values sent | Effect |
|---|---|---|---|
| 65 | `setBattCondRouteDis(km)` | live distance to the charger, 0–2046; **2047** = invalid (cancel) | the BMS's "charger N km ahead" input |
| 66 | `setBattCondRemainTime(min)` | live time to the charger, 0–1022; **1023** = invalid (cancel) | "charger M min ahead" |
| 62 | `setBattCondEvStation(flag, type)` | **(2, 3)** once to start, **(0, 0)** to cancel | station event. The service resets it to (7,7) by itself after 120 ms, so it's a pulse |

The car's BMS decides whether and when to heat. These calls only describe the
route, and nothing overrides the car's own logic.

### Guards (checked in the code)

- **Allowlist:** `write()` rejects anything except txn 62 with two values, or
  65/66 with one value.
- **Firmware match:** writes are sent only when `automotive.odex` and
  `automotive-service.odex` (the files that define these numbers) match the
  SHA-256 of a verified Ioniq 5 US pair (260507 or 260903), and the SDK is
  19. On any other firmware the feature never sends a command.
- **Right service:** every call checks the binder's interface descriptor
  first.
- **Car-side off switch:** Start needs the car's own *battery conditioning*
  setting on (HEV flag 94 = 2), READY (flag 44 = 1), and the car's indicator
  Off (BCM 109 = 0). Turning the setting off cancels a live request.
- **Cancel on everything that ends a route:** route ended, target gone or no
  longer a DC charger over 50 kW, arrival (< 200 m), AA session end, GPM
  shutdown, READY lost, setting off, car status unreadable for 5 minutes,
  car Active → Off.
- **Crash safety:** an ownership journal is written and fsynced before the
  first command. After a crash, the next start only ever **cancels**. A failed
  cancel is retried 12 times, 5 s apart, and the journal stays until the car
  reads Off.
- **Limits:** at most 3 starts per route. If the indicator is already Active
  and Evergreen didn't start it (the car's own navigation, or the Precondition
  app), it stays hands-off.
- **Testing:** 82 host checks (`ev/gpm-ev/test/PrecondTest.java`). Verified on
  a 2022 Ioniq 5 on 260507: Off → Active → Off, and cancel within ~2.5 s when
  the route ends.

**Conflict to handle:** the Precondition app sends the same commands for
manual preconditioning. The hands-off rule covers "it's already Active". But
if both start within the same moment, each could see Off. That's low risk,
because both send the same profile and the BMS treats them as one request.
Add it to the car test list: start manual preconditioning in the Precondition
app, then route to a charger in Maps. Evergreen should stay hands-off.

## Reads

All in `ev/gpm-ev/src/.../EvCar.java` and `Precond.java`. All are getters.

| Service | Txn | Method | Used for |
|---|---|---|---|
| HEV `com.hkmc.micom.hev` | 3 | `getHEVStatus(flag)` | energy, SOC, READY, the conditioning setting, charging state, trip energy |
| BCM `com.hkmc.micom.bcm` | 109 | conditioning indicator | Precond state |
| BCM | 1 | `registerBCMListener` | a passive listener for drive mode. It deliberately never calls `getDriveMode()` (txn 0xc), which would send a MICOM request and can pop up the drive-mode screen |
| hscan `tm_hscan_service` | 0x0b, 0xd6, 0x2f | `getCarSpeed`, `getXEV_Bms_GDS_SOH`, `getVIN` | speed, health, and the VIN model part (see below) |
| DATC `com.hkmc.micom.datc` | 0x29, 0x06 | `getVRClimateStatus(flag)`, `isUnitCelsius` | climate state for the energy model and logs |
| Cluster | n/a | `NavigationCluster.requestBatteryInfoReq()` | the nav battery packet (pack temp, outside temp, available energy, range) |
| Android | n/a | `LocationManager.getLastKnownLocation("gps")` | **altitude change only**. Position and time are never logged |

## Required changes (before an Evergreen release)

All three are done on branch `ev-import` (2026-11-04); details after each.

1. **Gate the reads like the writes.** `EvCar` calls HEV, BCM, hscan and DATC by
   number with only a descriptor check. On a firmware where the numbers moved,
   a "getter" number could land on a different method, maybe a setter, which
   is the risk Battery Watchdog's lookup-by-name exists for. Evergreen only
   installs the EV build where the stock GPM matches, so today it can't reach
   another firmware. But GPM matching doesn't prove the framework matches.
   - **Fix:** run the same SHA-256 check (`automotive.odex`,
     `automotive-service.odex`) before any HEV, BCM or DATC call, plus
     `com.hkmc.ext.hcan.odex` (where hscan is defined) before hscan calls, or
     look the hscan getters up by name. With no match, EV routing still works
     from the cluster packet, with fewer inputs.
   - **Done:** `EvCar` looks every number up by method name in the car's own
     interface classes (`IHEVService$Stub.TRANSACTION_getHEVStatus`, the same
     for `IDATCService`, `IBCMService` and `IBCMListener`), so the reads need no
     hash: on any framework they reach the method they name, or read "unknown"
     if it isn't there. The telematics interface (hscan) lives in
     `com.hkmc.ext.hcan`, which GPM may not load. If it can't be found by name,
     the verified numbers are used only when that library's md5 is a verified
     Ioniq 5 US one (`c4638b2b…` on 260507, from HMG-API's map; `1cab9265…` on
     260903). `Precond`'s own reads (HEV 3,
     BCM 109) now go through its firmware check, like its commands.
2. **No VIN.** `EvCar` reads the VIN (`getVIN`, hscan 0x2f) and logs characters
   1–8 and 10. Those identify the model and year, not the car, and the serial
   is never stored. But Evergreen's rules say never collect the VIN.
   - **Fix:** remove the `getVIN` call, and take `vin_model` from the firmware
     product id (`ro.build.product`, already in the log header), or drop the
     field. The log format version and `tools/evlog.py` change with it.
   - **Done:** no `getVIN` call; the header has no `vin_model` (the product id
     already names the car). `tools/evlog.py` still reads older files that
     have it. The format stays v2: the key was always optional.
3. **One log-offload service for Evergreen.** `evlog-offload.sh` becomes
   Evergreen's `[service.0]`, using names from Evergreen's package
   (`wireless.carplay.aa`) rather than `aa.ev.model`. It copies only
   `egmp-*.csv` logs to a drive folder named `egmp-aa-ev-logs/` (name kept, as
   users know it).
   - **Done:** `packages/wireless-carplay-aa/svc/evlog-offload.sh`, declared as
     `[service.0]` (`wireless.carplay.aa/evlog-offload`). Without an EV log
     folder it touches nothing and shows no pop-up; it idles rather than
     exiting, since NEMESIS gives up on a service that exits five times.

## Not changed (noted)

- **GPS:** the last known position is read only to compute an altitude change.
  Position and fix time never leave `EvCar`, and the log has no location.
  That's acceptable; it can be dropped later if anyone objects.
- **Energy model sent to the phone:** `EvModelSender` sends a vehicle energy
  model to Google Maps over Android Auto (sensor 23). That isn't a car command.
  It carries battery capacity, energy and outside temperature, which Maps uses
  for EV routing.

## The Ioniq 5 US 260903 framework

Deodexed from a US 260903 unit's framework (`baksmali x -a 18`, the full
BOOTCLASSPATH plus the other framework odex files), checked against what the
EV code uses:

- **Hashes** (`Precond`'s pair and `EvCar.HCAN_260903_MD5`):
  `automotive.odex` SHA-256 `c52e0825956880d627b32979022705a618200f059476c094d729133d1ff6a3be`,
  `automotive-service.odex` SHA-256 `bf17e682d1beb349ae8ef2acaae6d6e908fe42e88853d7145ee16b29bb4d9ec1`,
  `com.hkmc.ext.hcan.odex` md5 `1cab9265954bbf48a5dddb67a1e6f2bc`.
- **Transaction numbers, the same as on 260507:** `IHEVService` getHEVStatus 3,
  setBattCondEvStation 62, setBattCondRouteDis 65, setBattCondRemainTime 66;
  `IBCMService` registerBCMListener 1, getBattCondIndSta 109; `IBCMListener`
  onDriveModeChanged 0x11; `IDATCService` isUnitCelsius 6, getVRClimateStatus
  0x29; `ITM_HSCANService` getCarSpeed 0x0b, getXEV_Bms_GDS_SOH 0xd6. Each
  interface's descriptor is the string the code checks.
- **Flags and packet layout, the same:** every `HEVFlag` the EV code reads
  (EV_RDY 44, EV_BATTERYCONDITIONING 94, DISPLAY_SOC 0x19, ENERGYMAP_1000MS 0x31,
  ODOMETER, VCMS_PWRDIS and the log's trip and charge flags), the `DATCFlag`
  values, and the `Navigation$BATTERY_INFO_RX` indices 1, 2, 4, 6 and 7.

## The Kia EV6 US 260507 framework (signed off from another project's review)

We have no EV6 stock files, so this one was **not** deodexed here. The check was
done in KSubedi's Ultimate Wireless Projection fork of Evergreen (GPL-3.0,
`notes/ev-vehicle-commands.md` there, 2026-11-22), from a US EV6's own framework
deodexed the same way: the same three preconditioning commands with the same
arguments and the same reads as on the Ioniq 5, namely `IHEVService` 3 / 0x3e /
0x41 / 0x42; `HEVService.setBattCondEvStation` MICOM 0xc68 with two bytes `& 0xf`,
reset to (7,7) after 120 ms; `setBattCondRouteDis` / `setBattCondRemainTime` MICOM
0xc66 / 0xc65; `IBCMService` 1 and BCM 109 a getter; `IBCMListener` 0x11;
`IDATCService` 6 / 0x29; hscan 0x0b / 0xd6. Its GPM app code (`fcd92857…`, the dex
inside `HKMC_GPM.odex`) and Android Auto library (`48ee793a…`) are the Ioniq 5 US
260507's. egmp-aa-ev-feat's original field tests of these commands were on an EV6 of
the same 260507 family.

The maintainer signed off on using that review (2026-11-23): the gates now also
accept the EV6's files, and nothing else.

- **Hashes** (`Precond`'s `*_EV6_SHA256` pair and `EvCar.HCAN_EV6_MD5`):
  `automotive.odex` SHA-256 `b9e7e02b81e1a8cfcf767c6b8bbb28bcf1d2c411a208fbf6a465e7f0c662774a`,
  `automotive-service.odex` SHA-256 `8af745b41aa28f490953d61531215cd94e059f104b31f6236a8f6c7af23b8062`,
  `com.hkmc.ext.hcan.odex` md5 `b9ed02d077649b7c2a589d665f33e2e0`. On any other file
  set the EV code still reads and sends nothing.
- **Still to do when an EV6 port kit comes in:** deodex its framework here and
  confirm the numbers above; build the EV6's own GPM patch instead of the code line.

## The Kia EV6 Canada 260206 framework (checked by an owner, #48)

Its own framework build, so its three files have their own hashes. An owner
(plmelancon, issue #48, 2026-11-24) read the numbers straight from the car's odex
files (dex extracted, `Stub.TRANSACTION_*`, flag and packet-index fields, with
androguard; a check of numbers and names, not a full deodex and review) and every
one the EV code uses is the Ioniq 5 US 260903 framework's: `IHEVService` getHEVStatus 3,
setBattCondEvStation 62, setBattCondRouteDis 65, setBattCondRemainTime 66;
`IBCMService` 1 and getBattCondIndSta 109, `IBCMListener` onDriveModeChanged 0x11;
`IDATCService` 6 / 0x29; hscan (in `com.hkmc.ext.hcan`) getCarSpeed 0x0b and
getXEV_Bms_GDS_SOH 0xd6; every descriptor string; `HEVManager$HEVFlag`, `DATCFlag`
and `Navigation$BATTERY_INFO_RX` fields (`EvDriveLog`'s flags included); and
`NavigationCluster.requestBatteryInfoReq()` / `onHandleBatteryInfoResp(int[])`.
Live evidence: another package's preconditioning (Tilepad, the same HEV 65/66
calls) runs on that car: `EV_BATTERYCONDITIONING` 2, battery heater on, pack from
0 °C to 11 °C in 27 minutes. Its GPM code and Android Auto library are the US
EV6's, so it gets the same EV build (code line in `patches/ev6_ca/manifest`).

The maintainer signed off on that check (2026-11-26): the gates also accept these
files, and nothing else.

- **Hashes** (`Precond`'s `*_EV6_CA_SHA256` pair and `EvCar.HCAN_EV6_CA_MD5`):
  `automotive.odex` SHA-256 `347d05034e6b25e38f8d0446a6e9f02f4c8f5b786c09e583a500235613514c18`
  (md5 `a0de8ed6…`), `automotive-service.odex` SHA-256
  `80bc04d04822464cfedb8878592f04eab8b16351be7aef6c70ff1ec9aa14d021` (md5 `1da6ac14…`),
  `com.hkmc.ext.hcan.odex` md5 `e3928a78928b75949a639af6b8ee0c0d`.
- **On the test list:** the owner also runs Tilepad's manual preconditioning and
  "keep warm", which send the same commands; Evergreen leaves preconditioning alone
  when it's already on and Evergreen didn't start it.
- The car's own *battery conditioning* setting stays the off switch.

## The Kia EV6 US and Canada 260903 framework (deodexed from the firmware package)

The US and Canadian EV6 on 260903 run one system image (`ECOKMC.USA`), so both have
the same three framework files. Taken from the firmware package (its files match an
owner's kit report byte for byte, #76) and compared with the Ioniq 5 US 260903
framework above (`lpatch odexdex`, then `baksmali d --api 18` on each dex):

- `com.hkmc.ext.hcan`: the dex inside is identical to the Ioniq 5 US 260903's (only
  the odex header, the framework checksums, differs).
- `automotive` and `automotive-service`: the same 2359 and 1069 classes; 2 and 5
  classes differ (`com/hkmc/app/ProgressDialog`, `com/hkmc/internal/app/NormalPopupController`;
  `com/hkmc/micom/BlackScreenService`, `MicomVolumePanel`, `OsdManager`,
  `ScreenSaverClockController`, `SystemService`), and every differing line is a
  framework resource id constant (`const vN, 0x0102xxxx`). None of these classes is
  one the EV code calls or reads, so every transaction number, descriptor, flag and
  packet index above is the same.

The maintainer asked for these files to be added after this check (2026-12-07): the
gates also accept them, and nothing else.

- **Hashes** (`Precond`'s `*_EV6_260903_SHA256` pair, `EvCar.HCAN_EV6_260903_MD5`,
  `LeafiaCarPlayEv.FRAMEWORKS`): `automotive.odex` SHA-256
  `bb996960b89e37ebe8cc206841c70e5f53aa8121e9ccb46c8c433c01fe727bbb` (md5 `fd4b7206…`),
  `automotive-service.odex` SHA-256
  `9b8bee4f7a8111c78d89c93186f2bcdf4e7175115a8895ce62251319b0cc6190` (md5 `cce9606d…`),
  `com.hkmc.ext.hcan.odex` md5 `ea1d94427d0f9f5dc48ec5c26b1161d1`.
- Its GPM code is the Ioniq 5 US 260903's (`b0a8811e`), so it takes the same EV GPM
  build (`universal/HKMC_GPM.ev.b0a8811e.lpd`), with the EV6's road load (product
  prefix `CVEV.`). Not yet tested on a car.
