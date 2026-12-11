# MG4 Navigator

An Android navigation app for the MG4 electric car's head unit (SWI68 R67, Android 9). It shows a map on the centre
screen and sends turn-by-turn instructions to the driver's instrument cluster.

Built for one car, shared in case it is useful for another one. Not affiliated with MG or SAIC.

- Version: 1.0 (build 39), the first stable public release. The source tree builds the same app as a personal variant
  too; the only difference is that the public build carries no API keys and each user enters their own.
- Package: `com.mkilany.nav`
- Requires: Android 5.0 or newer (minSdk 21), confirmed working on an MG4 SWI68 R67 running Android 9
- Price: free, no ads, no accounts, no tracking

The APK is in the **Releases** section of this repository, not in the source tree. Install it from a USB stick (see below).

اتبنى بمساعدة Instinct

---

## What it does

**Map**
- OpenStreetMap data, with a clean day style and a night style built for reading at a glance in a car, plus a
  satellite style (needs internet).
- Automatic day/night switching from the car's own light reading, or pinned to Day or Night in the settings.
- Street and place names prefer Arabic when the map data has an Arabic name, and fall back to the local name.
- Heading-up 3D view while driving, or flat north-up.

**Search**
- Type-ahead search over a local index of Egypt, nearest first, with the distance to each result.
- Arabic or English. The keyboard goes away when you press Enter so the results are readable.
- Falls back to online search (Photon, then Nominatim) when the local data has no match and the car has internet.

**Routing**
- Tap a result, or long-press the map, to get a route: distance, driving time, arrival time, and a big **Start** button.
- Offline routing from an `egypt.mroute` file when you have one; online routing through public OSRM servers otherwise.
- Fastest or shortest, avoid highways, avoid tolls.
- The route is redrawn after a style change and comes back if the head unit restarts the app.

**Guidance**
- Green banner with the next turn arrow, the distance to it, the street name and a "then" hint.
- Bottom strip with minutes left, distance left, arrival time, and **Overview**, **Charger** and **Stop**.
- Speed-limit chip and speed-camera warnings from OpenStreetMap data. Both are estimates from map data, not the
  car's own sign reading: the car shows the posted limit on its cluster but never publishes it to apps.

**Driver's cluster (IPK)**
- Turn arrow, distance, street name and remaining time are mirrored to the instrument cluster through the car's own
  map service, including after leaving the app with Home and coming back.
- The cluster media page can show a live mini-map that follows the route, with street names, and clears itself when
  guidance stops.
- **MG4 Cluster Test (M1)** is a second launcher icon for finding the guide start/finish values your unit accepts, if
  the cluster does not react.

**Charging**
- Charger locations from Open Charge Map as bolt icons, DC and AC told apart by ring colour, nearest drawn larger.
- Availability is not live: a charger shown may be busy or out of service.

**Other**
- **Where am I**, **Saved** Home and Work, recent places, and a settings screen with big rows built for use in a car.
- Offline map: `egypt.mbtiles` served from the app itself, so no internet is needed to draw the map.
- **Copy data to the car** copies the `MG4Nav` folder with its map files from a USB stick to the head unit.

---

## Install from a USB stick

1. Use a USB stick formatted FAT32. This unit reads FAT32 reliably; exFAT is not guaranteed.
2. Copy the APK from the release page to the root of the stick.
3. Plug the stick in, open the head unit's **Files** app, tap the APK and confirm the install. Updates install over the
   old version; you never uninstall.
4. If the unit says **"There was a problem parsing the package"**, copy the APK to the head unit's internal storage and
   install it from there. This unit has refused installs straight from some sticks even when the file is intact.
5. Verify the file first: the byte size and SHA-256 of every release are on its release page.
   On Windows: `certutil -hashfile MG4Nav-1.0-39.apk SHA256`.

Notes
- The APK is signed with the platform key of this head unit family. That is what makes the unit accept it; a normal
  debug signature is rejected.
- The app changes nothing in the system. It is an ordinary app with its own data folder.
- **Rollback:** Settings > Apps > MG4 Navigator > Uninstall. Nothing else is touched.

## First run

1. **Location permission:** if the map opens without your position, allow it by hand in Settings > Apps > MG4 Navigator
   > Permissions > Location. GPS does not start without it.
2. **Internet:** online search, online routing and area downloads need it. The head unit has no SIM, so use a phone
   hotspot.
3. **Offline map (best):** copy `egypt.mbtiles` and `egypt.mroute` into a folder called `MG4Nav` on the stick or in the
   head unit's storage, then use **Copy data to the car** or point the app at them in the settings.
4. Check the status line: it names the offline map file and the deepest zoom it holds, or says that no file was found.

---

## Known issues and limits

- **First run without internet** shows an empty map until tiles arrive. Add an offline map or connect a hotspot first.
- **The offline map is as deep as the file you supply.** The app reads the real maximum zoom from the file and reports
  it on the status line; zooming past it over-zooms the same tiles, so very close detail is soft.
- **Offline routing** ignores turn restrictions, has no traffic data and its times are estimates.
- **The bundled data is Egypt only.** The app itself works with any country's data; see "Other countries" below for how
  to build the three files. Without them, outside Egypt the app falls back to online tiles and online routing.
- **Public routing and search servers are slow** at peak times, often 5 to 10 seconds, and have no service guarantee.
- **Speed limits and cameras come from map data** and can be wrong, missing or out of date. They are a hint, not the law.
- **The Home button** can destroy and reopen the app. The route is restored, but the cluster may keep the last
  instruction until the next guidance or an ignition cycle.
- **Only one car has been tested:** an MG4 SWI68 R67 on Android 9. Other head units, Android versions and model years
  are untested.
- **The interface is sized in raw pixels** for this unit's screen. On a different resolution the buttons may look too
  large or too small.
- **The satellite style needs internet.** It draws Sentinel-2 cloudless imagery from EOxCloudless, which is not stored
  offline, so it is blank without a hotspot. The offline vector map does not need it. The imagery is about 10 m per
  pixel, so it is for orientation, not street detail: use the vector styles for streets and turns.
- **Live traffic and TomTom search need your own TomTom key.** Paste one in Settings > Map and the traffic layer and
  TomTom online search switch on; without a key the app searches the local index, then Photon, then Nominatim, and draws
  no traffic. The key stays on the device.
- **Charger refresh needs your own Open Charge Map key.** Without a key the app shows its built-in snapshot of Egyptian
  chargers; with a key typed into the settings it refreshes weekly.

## Other countries, and building your own map data

The app is built for Egypt, but it is not tied to it: it reads whatever map data it finds in the `MG4Nav` folder on the
head unit or on a USB stick. For another country you need three files:

- `<country>.mbtiles`: a vector map in the **OpenMapTiles** schema. Planetiler with its `openmaptiles` profile builds
  one from any OpenStreetMap extract; a different schema gives an empty map with no error.
- `<country>.msearch`: the offline search index, in this project's own format.
- `<country>.mroute`: the offline routing graph, in this project's own format.

The last two are built by `data-builder/Builder.java` from the same `.osm.pbf`, and the whole pipeline, with the exact
commands and the numbers for Egypt, is in **[BUILD-DATA.md](BUILD-DATA.md)**.

Settings > Map > Country only changes the country filter for online search and which charger list is used; the map,
routing and offline search do not depend on it. What is still Egypt-only: the bundled speed-camera list and the bundled
charger snapshot (speed limits come from the map data itself, so those work anywhere).

## Build from source

```bash
# optional: put your own API keys in keys.local.properties (never committed)
#   tomtom=YOUR_KEY
#   ocm=YOUR_KEY
./gradlew :app:assembleUniversalRelease
```

A build with no keys at all is fine: `./gradlew -PnoKeys=1 :app:assembleUniversalRelease`. Traffic, TomTom search and
charger refresh are then simply off, and the app still works offline. This is how the public release is built: it
carries no key of anybody's, and each user who wants those features enters their own in the settings.

To reproduce the 1.0 public release exactly, use the script in the tree:

```bash
./build.sh public     # versionName 1.0, versionCode 39, no keys, applicationId com.mkilany.nav
```

and for the personal variant, with your own keys from `keys.local.properties`:

```bash
./build.sh            # the version in app/build.gradle (1.52 / 63)
```

Both write an unsigned APK; sign it with the platform key your head unit trusts before installing (see the end of this
section).

Then align and sign the unsigned APK with `zipalign -p 4` and `apksigner`, using a key the head unit accepts. A debug
key will not install on the car.

---

## Data sources and credits

- Map data: © OpenStreetMap contributors, under the Open Database License (ODbL).
- Vector tiles and styles: OpenFreeMap and OpenMapTiles.
- Place search: Photon, using OpenStreetMap data, with Nominatim as a fallback. Both are used within their public
  usage policies.
- Routing: public OSRM-compatible servers, plus a local routing graph for offline use.
- Satellite imagery: EOxCloudless https://cloudless.eox.at by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2025), served by EOX IT Services GmbH as a WMTS tile layer. That layer is licensed
  **CC BY-NC-SA 4.0**, which allows non-commercial use only: this app is free, with no ads and no payment of any kind.
  It is a cloudless Sentinel-2 mosaic of about 10 m per pixel, so it is for orientation, not street detail.
- Chargers: Open Charge Map, CC BY 4.0, with per-point data from its contributors.
- Speed cameras and speed limits: derived from OpenStreetMap data.
- Map rendering: MapLibre Native for Android (BSD-2-Clause).
- HTTP: OkHttp (Apache License 2.0). TLS on Android 9: Conscrypt (Apache License 2.0).
- Cluster turn-by-turn protocol: documented publicly by the `jamakr4/MG4-AA-IPK-NavigationMapper` project. The turn
  icons follow the Telenav EU/UK icon set used by that protocol.
- TomTom (optional, only if you enter your own key): online place search and the live traffic layer, under TomTom's
  own terms.
- Voice prompts: Arabic voice trained on ClArTTS (CC BY 4.0, clartts.com); English voice from the Piper voice
  datasets (CC0); both generated with Piper (github.com/OHF-Voice/piper1-gpl). The same line appears in the app's Help
  screen.

---

# النسخة العربية

تطبيق ملاحة لشاشة MG4 (وحدة SWI68 R67، أندرويد 9): خريطة على شاشة الوسط، وإرشاد اللفات على شاشة العدادات.

- الإصدار 1.0 (بناء 39)، أول إصدار مستقر، اسم الحزمة `com.mkilany.nav`
- مجاني، بدون إعلانات أو حسابات
- ملف الـ APK موجود في صفحة **Releases** وليس داخل الكود

اتبنى بمساعدة Instinct

## التثبيت من الفلاشة

1. فلاشة FAT32، وانقل ملف الـ APK من صفحة الإصدارات إلى أول الفلاشة.
2. ركّب الفلاشة في العربية وافتح تطبيق الملفات، اضغط على الملف ووافق على التثبيت. التحديث بيتثبت فوق القديم، مش محتاج تمسح حاجة.
3. لو ظهرت رسالة "There was a problem parsing the package"، انقل الملف إلى ذاكرة العربية الداخلية وثبّته من هناك.
4. للتراجع: الإعدادات > التطبيقات > MG4 Navigator > إزالة التثبيت. التطبيق لا يغيّر أي ملف في النظام.

## أول تشغيل

1. **إذن الموقع:** لو الخريطة فتحت بدون موقعك، فعّل الإذن يدويًا: الإعدادات > التطبيقات > MG4 Navigator > الأذونات > الموقع.
2. **الإنترنت:** البحث والمسارات أونلاين وتحميل الخرايط تحتاج إنترنت. العربية بدون شريحة، فاستخدم هوت سبوت الموبايل.
3. **خريطة أوفلاين (الأفضل):** انسخ `egypt.mbtiles` و`egypt.mroute` في فولدر اسمه `MG4Nav` في أول الفلاشة أو في ذاكرة العربية، وبعدين استخدم زر "نسخ البيانات للعربية".
4. شوف سطر الحالة: بيقول اسم ملف الخريطة وأقصى تفصيل (zoom) اللي الملف فيه، أو إنه مفيش ملف.

## حدود معروفة

- أول تشغيل بدون إنترنت = خريطة فاضية.
- تفصيل الخريطة الأوفلاين على قد الملف اللي انت حاطه، والتطبيق بيقرأ أقصى تفصيل من الملف نفسه.
- المسار الأوفلاين مش بيعرف الممنوع يسار، ومفيش زحمة، والوقت تقريبي.
- حدود السرعة والكاميرات من بيانات الخرايط، وممكن تكون غلط أو ناقصة. دي مساعدة مش حكم.
- مفيش ستالايت ولا زحمة حية في النسخة دي.
- البحث والمسارات الأونلاين على سيرفرات عامة، ممكن تاخد من 5 لـ 10 ثواني ومفيش ضمان للخدمة.
- التطبيق متجرب على عربية واحدة بس (MG4 SWI68 R67، أندرويد 9).

## الشكر والمصادر

بيانات الخرايط من © OpenStreetMap contributors تحت رخصة ODbL. البلاطات والستايل من OpenFreeMap وOpenMapTiles. البحث من
Photon وNominatim. المسارات من سيرفرات OSRM عامة. الشواحن من Open Charge Map تحت رخصة CC BY 4.0. الرسم بمكتبة MapLibre.
بروتوكول العدادات موثّق في مشروع jamakr4/MG4-AA-IPK-NavigationMapper.
