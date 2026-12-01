# MG4 Navigator

An Android navigation app for the MG4 electric car's infotainment screen (SWI68 R67 head unit, Android 9). It shows a map on the centre screen and sends turn-by-turn instructions to the driver's instrument cluster.

Built for one car, shared in case it is useful for another one. Not affiliated with MG or SAIC.

- Version: 1.0 (build 20)
- Package: `com.mkilany.nav`
- Requires: Android 5.0 or newer (minSdk 21), confirmed working on an MG4 SWI68 R67 running Android 9
- Price: free, no ads, no accounts, no tracking

The APK is in the **Releases** section of this repository, not in the source tree. Install it from a USB stick (see below).

---

## What it does

**Map**
- OpenStreetMap data, with a clean day style and a night style built for reading at a glance in a car: white roads with a grey casing, wide main roads, amber motorways, bold street labels.
- Automatic day/night switching based on the sun's position at the car's location, or pin it to Day or Night from **More > Map style**.
- Street and place names prefer Arabic when the map data has an Arabic name, and fall back to the local name.
- Heading-up 3D view while driving, or flat north-up. The button on the right switches between them.

**Search**
- Type-ahead place search with suggestions as you type, results sorted nearest first with the distance to each one.
- Works with Arabic or English text.
- Search needs internet.

**Routing**
- Tap a result, or long-press the map, to get a route. A card shows the place name, distance, driving time and arrival time, with a big **Start** button.
- Online routing uses public OSRM-compatible servers.
- Offline routing uses an `egypt.mroute` file if you have one (see the offline section).
- The route is drawn with a blue line and a white casing, and it is redrawn automatically after a style change.

**Guidance**
- Green banner at the top left with the next turn arrow, the distance to it, the street name and a "then" hint for the turn after it.
- Bottom strip with minutes left, distance left, arrival time, and **Overview**, **Charger** and **Stop** buttons.
- When guidance starts, every control hides after 7 seconds so only the map and the direction banner remain. Tap the map to bring the controls back for another 7 seconds.
- The car is a purple arrow that turns with the heading, so it is never confused with the charger markers.
- If the head unit's Home button restarts the app, the active route comes back when you reopen it.

**Driver's cluster (IPK)**
- Turn arrow, distance, street name and remaining time are mirrored to the instrument cluster through the car's own map service.
- **MG4 Cluster Test (M1)** is a separate launcher icon for finding the guide start/finish values your unit accepts, if the cluster does not react.
- The cluster keeps the last instruction after you press Stop until it is refreshed by the next guidance, a force-stop, or an ignition cycle.

**Charging**
- Charger locations from Open Charge Map, drawn as bolt icons: orange ring for DC fast charging (CCS2), green ring for AC (Type 2). The nearest ones are drawn larger.
- Chargers appear from zoom 12.5 and up, and the **Nearest charger** button lists the closest ones with straight-line distance.
- Availability is not live: a charger shown here may be busy or out of service.

**Other**
- **Where am I** recentres the map and names the street you are on.
- **Saved** stores a Home and a Work place for one-tap routing.
- **More** holds the map style, the country for chargers, offline maps, the cluster on/off switch, the Arabic/English interface toggle and a short help screen.
- **Simulate x1 / x5** drives a fake route while parked, so guidance and the cluster can be tested without moving.

**Not included**
- No satellite imagery. It needs a commercial imagery key, so it is not part of this build.
- No live traffic, no speed cameras, no lane guidance, no speed limits.
- No iOS version, no phone app.

---

## Install from a USB stick

1. Use a USB stick formatted FAT32. This unit reads FAT32 reliably; exFAT is not guaranteed.
2. Copy `MG4Nav-v1.0.apk` to the root of the stick.
3. Plug the stick into the car's USB port and open the head unit's **Files** app (or whichever installer the unit provides), then tap the APK and confirm the install.
4. If the unit says **"There was a problem parsing the package"**, copy the APK to the head unit's internal storage first and install it from there. This unit has refused installs straight from some sticks even when the file is intact.
5. If an older MG4 Navigator with a different package name is already installed, the two can coexist; this one shows as **MG4 Navigator**.

Notes
- The APK is signed with the platform key of this head unit family. That is what makes the unit accept it; a normal debug signature is rejected.
- The app changes nothing in the system. It is an ordinary app with its own data folder.
- **Rollback:** Settings > Apps > MG4 Navigator > Uninstall. Nothing else is touched.

## First run

1. **Location permission.** If the app opens with no position, grant it by hand: Settings > Apps > MG4 Navigator > Permissions > Location > Allow. On this firmware the app cannot always ask again on its own, and without the permission GPS never starts. Open the app afterwards; the status line at the bottom left reports the GPS state.
2. **Internet.** Search, online routing and map downloads need internet. The car has no SIM, so use a phone hotspot. Without internet the app still opens, but the map stays blank until you add an offline map file.
3. **Offline map (recommended).** See the next section. With an offline map file the map itself needs no internet at all.
4. Check the small status line at the bottom left. It says either **"Map ready (offline tiles)"** or **"Map ready (online tiles)"**. That tells you which mode you are in.

## Offline maps for Egypt

Two files make the app fully usable without internet:

| File | Size | What it is |
| --- | --- | --- |
| `egypt.mbtiles` | about 185 MB | Map tiles for all of Egypt |
| `egypt.mroute` | about 260 MB | Road graph for offline routing |

They are not in this repository: GitHub rejects files over 100 MB, so they belong on the **Releases** page as separate assets. Download both from there.

**Where to put them**

1. Create a folder called `MG4Nav` in the root of the USB stick, or in the head unit's internal storage.
2. Copy both files into it, keeping the exact names `egypt.mbtiles` and `egypt.mroute`.
3. The app also looks in the root of the stick, in `Download`, and in its own app folder, so any of those works. It uses the largest `.mbtiles` and the largest `.mroute` it finds.

**How to check it worked**

1. Open **More > Offline maps**. The dialog title shows the file it opened and its size, plus the routing file.
2. If it says "No *.mbtiles file found", the file is not where the app is looking: rescan with the first entry, or use the second entry to pick the file by hand, which copies it into the app.
3. The status line should read **"Map ready (offline tiles)"**, and a route computed offline reports **"Route (offline)"**.

**Limits of the offline data**
- The offline map is served up to zoom 14; zooming further in over-zooms the same tiles, so very close detail is soft.
- Offline routing ignores turn restrictions, has no traffic data and its times are estimates. It is good enough to get a route and follow it, not to plan around congestion.
- The offline files cover Egypt only. Outside Egypt the app falls back to online tiles and online routing.

**Smaller downloads, if you do not want the full files**

**More > Offline maps** also lists a few areas (Cairo centre, Greater Cairo, Giza and 6th of October, New Cairo and Nasr City, Alexandria) that can be downloaded over the internet at low zoom. This is a convenience for a quick test, not a replacement for the full Egypt file.

---

## Known issues and limits

- **First run without internet** shows an empty map until tiles arrive, and the app looks broken. Add an offline map or connect a hotspot first.
- **GPS does not start** if the location permission was never granted. Grant it in Settings as described above.
- **Public routing and search servers are slow** at peak times, often 5 to 10 seconds, and have no service guarantee. Search results can take a few seconds to appear on a hotspot.
- **The Home button** on this head unit can destroy and reopen the app. The route is restored, but the cluster may keep showing the last instruction.
- **Charger availability is not live.** The list is a static snapshot from Open Charge Map.
- **Only one car has been tested:** an MG4 SWI68 R67 on Android 9. Other head units, other Android versions and other MG4 model years are untested.
- **The interface is sized in raw pixels** for this unit's screen. On a screen with a different resolution the buttons may look too large or too small.

## Build from source

```bash
./gradlew :app:assembleUniversalRelease
```

Then align and sign the unsigned APK with `zipalign -p 4` and `apksigner`, using a key the head unit accepts. A debug key will not install on the car.

## Data sources and credits

- Map data: © OpenStreetMap contributors, available under the Open Database License (ODbL).
- Vector tiles and styles: OpenFreeMap and OpenMapTiles.
- Place search: Photon, using OpenStreetMap data.
- Routing: public OSRM-compatible servers, plus a local routing graph for offline use.
- Chargers: Open Charge Map, CC BY 4.0, with per-point data from its contributors.
- Map rendering: MapLibre Native for Android.

---

# النسخة العربية

تطبيق ملاحة لشاشة MG4 (وحدة SWI68 R67، أندرويد 9): خريطة على شاشة الوسط، وإرشاد اللفات على شاشة العدادات.

- الإصدار 1.0 (بناء 20)، اسم الحزمة `com.mkilany.nav`
- مجاني، بدون إعلانات أو حسابات
- ملف الـ APK موجود في صفحة **Releases** وليس داخل الكود

## التثبيت من الفلاشة

1. فلاشة FAT32، وانقل ملف `MG4Nav-v1.0.apk` إلى أول الفلاشة.
2. ركّب الفلاشة في العربية وافتح تطبيق الملفات، اضغط على الملف ووافق على التثبيت.
3. لو ظهرت رسالة "There was a problem parsing the package"، انقل الملف إلى ذاكرة العربية الداخلية وثبّته من هناك.
4. للتراجع: الإعدادات > التطبيقات > MG4 Navigator > إزالة التثبيت. التطبيق لا يغيّر أي ملف في النظام.

## أول تشغيل

1. **إذن الموقع:** لو الخريطة فتحت بدون موقعك، فعّل الإذن يدويًا: الإعدادات > التطبيقات > MG4 Navigator > الأذونات > الموقع > السماح. من غيره الـ GPS لا يعمل.
2. **الإنترنت:** البحث والمسارات أونلاين وتحميل الخرايط تحتاج إنترنت. العربية بدون شريحة، فاستخدم هوت سبوت الموبايل.
3. **خريطة أوفلاين (الأفضل):** انسخ `egypt.mbtiles` و`egypt.mroute` في فولدر اسمه `MG4Nav` في أول الفلاشة أو في ذاكرة العربية.
4. تأكد من الشريط أسفل الشاشة: المفروض يكتب "Map ready (offline tiles)" لو الملف مقروء، و"Route (offline)" لو المسار اتحسب من غير إنترنت.
5. من **More > Offline maps** تقدر تتأكد من اسم الملف وحجمه، أو تختار الملف يدويًا.

## حدود معروفة

- أول تشغيل بدون إنترنت = خريطة فاضية.
- البحث والمسارات الأونلاين على سيرفرات عامة، ممكن تاخد من 5 لـ 10 ثواني ومفيش ضمان للخدمة.
- بيانات الشواحن مش حية، وممكن يكون الشاحن مشغول أو خارج الخدمة.
- المسار الأوفلاين مش بيعرف الممنوع يسار، ومفيش زحمة، والوقت تقريبي.
- مفيش ستالايت ولا زحمة حية ولا كاميرات سرعة.
- التطبيق متجرب على عربية واحدة بس (MG4 SWI68 R67، أندرويد 9).

## الشكر والمصادر

بيانات الخرايط من © OpenStreetMap contributors تحت رخصة ODbL. البلاطات والستايل من OpenFreeMap وOpenMapTiles. البحث من Photon. المسارات من سيرفرات OSRM عامة. الشواحن من Open Charge Map تحت رخصة CC BY 4.0. الرسم بمكتبة MapLibre.
