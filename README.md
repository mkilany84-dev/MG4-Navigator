# MG4 Navigator (M1 + M2 + M3)

Android navigation app for the MG4 head unit, built for Egypt, with turn-by-turn sent to the instrument cluster (IPK) navigation tab.

One APK, two launcher icons:

| Icon | What it is |
|---|---|
| **MG4 Cluster Test (M1)** | Bind SAIC MapService, play a fake 6-step route to the cluster, end guidance. Run this first. |
| **MG4 Navigator** | Full map screen (MapLibre + OpenFreeMap), search, routing, GPS follow, parked simulation, offline areas, cluster feed. |

## STATUS: NOT TESTED ON A CAR
Compiled and packaged here, and the routing/guidance logic was run on a PC against the live router
(Tahrir Square to the Giza Pyramids area, 15.2 km, 26 steps: every step reached, no false off-route, arrival detected).
The map screen UI, GPS, cluster calls and offline download have never run on a device. Expect to fix things.

## Install (adb)
```
adb connect <car-ip>:5555                    # however you already reach the car
adb shell getprop ro.product.cpu.abi         # arm64-v8a or armeabi-v7a: both are in the APK
adb install -r MG4-Navigator-debug.apk
adb shell pm grant com.mkilany.mg4nav android.permission.ACCESS_FINE_LOCATION
adb shell pm grant com.mkilany.mg4nav android.permission.ACCESS_COARSE_LOCATION
```
The APK is about 28 MB (MapLibre native libraries).
If the car has no internet, share your phone hotspot: routing, search and un-downloaded map tiles need it.

## Test order (park first)
1. Open **MG4 Cluster Test (M1)**. Press 1 Bind, then 2 Play fake route. Watch the cluster nav tab.
   Nothing happens? Change the two "guide START / FINISH" numbers (try 0, 1, 2) and play again. Values are saved and the map app uses them.
   Always press 3 END at the end.
2. Open **MG4 Navigator**. Check the blue dot appears (GPS). If not, it still works with Simulate.
3. Search a place (Egypt only) or long-press the map, then confirm. A blue route appears.
4. Press **Simulate x1** (or x5). The banner shows next turn and distance, the cluster should follow (Cluster: ON).
5. Press **Stop**. The cluster guidance must end.
6. On the road, the passenger sets the route, then **Start (GPS)**. The driver should not touch the screen.

Buttons: Search, Start (GPS), Simulate x1/x5, Stop, Recenter, Map style (bright / liberty / positron), Offline maps, Cluster ON/OFF, Language EN/AR (banner text), Help.

## Offline maps (limited, honest)
- Map tiles: "Offline maps" downloads an area from OpenFreeMap (Cairo centre, Greater Cairo low zoom, Giza + 6th October,
  New Cairo + Nasr City, Alexandria). Each download is capped at 2900 tiles (OpenFreeMap's rule is 3000 tiles / 50 MB per download,
  4 parallel requests, identifying User-Agent). The app lowers the max zoom automatically to fit, so big areas are less detailed.
  Download over wifi, with the same map style you will use. Each style is cached separately.
- NOT offline: routing and place search. They use public servers and need internet. Offline routing needs an on-device engine
  (for example Valhalla or GraphHopper with Egypt data). That is a possible next milestone.

## Data sources and fair use
- Map tiles and styles: OpenFreeMap (free, no key). Data: OpenStreetMap contributors. Attribution shows on the map.
- Routing: public OSRM servers `routing.openstreetmap.de/routed-car` then `router.project-osrm.org`. Fair use, no guarantee, road data may be dated.
  Change the list in `Net.kt` (`Config.ROUTERS`) to use your own server.
- Search: Nominatim (OpenStreetMap), Egypt only, only when you press Search.

## What goes to the cluster
`isMapNavigating`, `requestProjection`, `guideStatusChange`, then on changes `guideInfosChange(icon, distance m, text)`,
`roadInfoChange`, and every 5 s `remainingDistanceChange` (metres) and `remainingTimesChange` (minutes).
Icons are the EU/UK Telenav set (`ic_tbt_N`). Egypt may use another set on your firmware (check the `navigation_type` setting);
if icons look wrong, edit `Texts.icon()`. Unit assumptions (metres, minutes) and the guide start/finish values are unverified.
Arabic street names are sent as is. The cluster font may not show Arabic. Instruction text sent to the cluster is always English.
Source: the public README of https://github.com/jamakr4/MG4-AA-IPK-NavigationMapper.

## ROLLBACK / SAFETY
The app is an ordinary user app. It does not touch firmware, system files, settings, or the launcher.
1. Stop guidance: press **Stop** in the map app (or END in the M1 screen). Closing the app also sends the finish calls.
2. Force-stop: `adb shell am force-stop com.mkilany.mg4nav`
3. Cluster nav tab stuck: force-stop the app, switch the car off for about a minute, start again.
4. Uninstall: `adb uninstall com.mkilany.mg4nav`
   (fallback: `adb shell pm uninstall --user 0 com.mkilany.mg4nav`)
5. Verify gone: `adb shell pm list packages | grep mg4nav` (no output = removed).
6. Free the offline map storage without uninstalling: Offline maps > "Delete all downloaded maps", or `adb shell pm clear com.mkilany.mg4nav`.
7. If the head unit misbehaves after uninstalling, reboot it. Use the Rescue app only if the normal launcher is gone, which this app never changes.
Safety: do not operate it while driving. Use it parked, or with a passenger.

## Licence note
Original code, MIT (see LICENSE). jamakr4's Mapper repo has only a README, no source and no licence file, so only its documented
interface facts were used and no code was copied. MG4Dash and DiPlay/MG4Link are GPL/AGPL: do not copy their code in without accepting those licences.
Libraries: MapLibre Native (BSD-2), OkHttp (Apache-2.0), AndroidX (Apache-2.0).

## Build
JDK 17, Android SDK 34, Gradle 8.7, AGP 8.5.2: `gradle :app:assembleDebug`. Output: `app/build/outputs/apk/debug/app-debug.apk` (debug key).
Unit test (needs internet): `gradle :app:testDebugUnitTest` runs a live route and a full simulated drive.

## Known gaps
No lane guidance, no speed limits, no voice prompts, no traffic, no charging-station search (EV), no offline routing, no night mode.
Arabic labels on the map depend on the OpenFreeMap style. Reroute is simple (after 3 fixes more than 45 m off route, at most every 15 s).

## 0.5 additions
Chargers (Open Charge Map export for Egypt, 498 points incl. 11 from OSM; orange = DC/CCS2, green = AC/Type 2), "Nearest charger" button, country picker (Egypt has data; others only set the search country).
Release APKs are signed with the public AOSP platform test key (v2) because the MG4 SWI68 installer only accepts those (confirmed with a test app on the car).
Chargers are straight-line sorted, availability is not live, data is from the 2026-04-22 OCM export.
