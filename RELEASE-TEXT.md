# Public release 1.0 (build 38): text for him to paste

Nothing here is published. He does it from his own account.

## 1. Repository description (the one-line field)

```
Navigation app for the MG4 head unit (Android 9): offline map, routing, turn-by-turn. Free, no ads, no accounts. اتبنى بمساعدة Instinct
```

## 2. Release: title and notes

Put this in the release **title** field:

`1.0 - first stable release`

```
MG4 Navigator 1.0 (build 38). First stable release.

The navigation app for the MG4 head unit (SWI68 R67, Android 9). It works offline from your own Egypt map files, and
needs no account, no ads and no tracking.

APK: MG4Nav-1.0-38.apk
Size: 14853164 bytes
SHA-256: 8ddb5aebaf7bba0e6ec9895b4d5aeffdc0325cae141347668a5925463738a0fb

What it does
- Offline map, search and routing from the egypt data files, with the phone hotspot only needed for online search,
  online routing and area downloads.
- Turn-by-turn on the centre screen, with the next turn, distance, street name, arrival time and remaining distance.
- Voice prompts in Arabic or English, built into the app, so no voice engine is needed on the unit.
- Chargers from Open Charge Map, speed limits and speed cameras from OpenStreetMap data, both labelled as estimates.
- Day and night styles that follow the car's own lights, plus a satellite style.
- The cluster media page shows a live tilted mini-map with street names that follows the route, and it clears when
  guidance stops.
- Optional: paste your own TomTom key in Settings > Map to switch on TomTom online search and the live traffic layer.
  Optional: paste your own Open Charge Map key to refresh charger data weekly. Neither is needed for the app to work,
  and both keys stay on the device.

Install from a USB stick
1. FAT32 stick, copy the APK, open the head unit's Files app, tap and confirm.
2. If the unit says "There was a problem parsing the package", copy the APK to internal storage and install from there.
3. Updates install over the old version. To roll back: Settings > Apps > MG4 Navigator > Uninstall, then install the
   previous release.

Other countries
The app reads whatever map data it finds, so it is not tied to Egypt. This release includes the data builder that makes the
two files the app needs besides the map: data-builder/Builder.java turns any OpenStreetMap extract into the routing graph
and the search index, and BUILD-DATA.md walks through the whole pipeline, including the Planetiler command for the map
itself. What is still Egypt-only: the bundled speed-camera list and the bundled charger snapshot.

Licences and credits are in the README, including the voice prompts: Arabic voice trained on ClArTTS (CC BY 4.0), English
voice from the Piper voice datasets (CC0), both generated with Piper. اتبنى بمساعدة Instinct
```

## 3. Checks before he presses publish

- The APK he uploads is the one reported to him: it must show `versionName 1.0`, `versionCode 38`, package
  `com.mkilany.nav`, and the byte size and SHA-256 above must match the file.
- Assets inside: the voice clips are there, and so is `sat.json`, the satellite style.
- The repo tree he copies in has the data builder and BUILD-DATA.md, and no keys file and no APK.
- No key of his: the build was made with `-PnoKeys=1`, and both of his keys were searched for inside the APK and are
  not in it.
- Keep the previous public release (1.11) on the releases page so a rollback is one download away.

## 4. Repo steps, in order, from his account

```
# in a fresh clone of mkilany84-dev/MG4-Navigator
git rm --cached MG4Nav-0.8-offline-routing.apk
git rm -r --cached app build.gradle build.sh settings.gradle gradle.properties gradle gradlew gradlew.bat
# copy the new tree in (README.md, LICENSE, app/, build files), then:
git add -A
git commit -m "1.0: source, README and notices for the first stable release"
git push
```

- The tree now also contains `data-builder/Builder.java` and `BUILD-DATA.md`; both belong in the repo.
- `keys.local.properties` must never be committed. Before the push:
  `git status --porcelain | grep keys.local.properties` must print nothing, and
  `git log --all --oneline -- keys.local.properties` must print nothing.
- Deleting the old APK from the tree does not touch any published release.
- Then: Releases > Draft a new release > tag `v1.0` > title and notes from section 2 > attach `MG4Nav-1.0-38.apk` >
  publish.

## 5. Still open, and only he can decide

- Nothing blocking. The release text, description, README and notices are ready as above.
