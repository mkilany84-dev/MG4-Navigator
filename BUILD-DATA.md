# Building the data files for your own country

The app reads three files. Two of them are this project's own formats; the third is a normal OpenMapTiles map. This
page is the whole pipeline, enough to do it for any country.

| File | What it is | Built by |
| --- | --- | --- |
| `<region>.mbtiles` | vector map tiles in the OpenMapTiles schema | Planetiler |
| `<region>.mroute` | the offline routing graph (nodes, road segments, highway class, oneway, roundabout, turn restrictions) | `data-builder/Builder.java` |
| `<region>.msearch` | the offline search index (places, POIs and named streets, sorted by name, with a rank) | the same program, written next to the `.mroute` |

The app does not care about the file names. It scans its own folder and the usual USB paths and takes the largest
`.mbtiles` it finds, then the `.msearch` and `.mroute` beside it. Keep the same base name for all three so it is
obvious which belong together, for example `germany.mbtiles`, `germany.msearch`, `germany.mroute`.

## 1. Get an OpenStreetMap extract

Any `.osm.pbf` works. Geofabrik publishes one per country and per continent: <https://download.geofabrik.de/>. For a
single country that is usually a few hundred MB; Egypt is 179 MB.

## 2. Build the map (`<region>.mbtiles`) with Planetiler

Planetiler is a free Java tool. Use its **OpenMapTiles profile**: the app's styles reference exactly these source layers,
and a different schema gives an empty map with no error message:

```
aeroway, boundary, building, landcover, landuse, park, place, transportation,
transportation_name, water, water_name, waterway
```

Planetiler can download the extract itself:

```
java -Xmx8g -jar planetiler.jar --download --area=egypt --profile=openmaptiles --output=egypt.mbtiles
```

or use a file you already have:

```
java -Xmx8g -jar planetiler.jar --osm-path=egypt.osm.pbf --profile=openmaptiles --output=egypt.mbtiles
```

The deepest zoom in the file is what the app will report and use; more zoom means a much bigger file. Zoom 14 to 15 is
enough for a country-wide map, 16 or 17 for close detail.

## 3. Build the routing graph and the search index

`data-builder/Builder.java` reads the same `.osm.pbf` and writes both files. It needs Planetiler on the classpath for
its OSM reader, and the file must be named `Builder.java` because the class is `Builder`.

```
javac -cp planetiler.jar Builder.java
java -Xmx6g -cp planetiler.jar:. Builder egypt.osm.pbf egypt.mroute
```

The second argument is the routing graph; the search index is written next to it as `egypt.msearch`. Use a JDK at least
as new as the Planetiler jar you download. If `javac` complains that `Member` has no `id()`, the Planetiler jar is too
old: take the current release.

What it prints while it runs, for Egypt, as a sanity check:

```
ways=1449562 refs=12212243 names=112450
graph nodes=2341949 edges=3171795
turn restrictions=351
search entries=543217 size=41132125
DONE size=260365888
```

So for Egypt: a 260 MB `.mroute`, a 41 MB `.msearch`, about 40 seconds of work.

## 4. Put the files on the head unit

- Copy the three files into a folder named `MG4Nav` in the head unit's own storage, or on a FAT32 USB stick.
- Or use the app's **Copy data to the car** button (Settings > Advanced), which copies only `*.mbtiles`, `*.msearch` and
  `*.mroute` from the `MG4Nav` folder of the stick.
- Then open the app and read the status line: it names the map file it picked and the deepest zoom it holds, and says
  whether the routing graph and the search index were found.

## 5. What the country setting does, and does not do

Settings > Map > Country only changes the country filter for online search and which charger list is used. It does not
gate the map, the routing or the offline search, so a data set for any country works without touching it. The list holds
Egypt, Saudi Arabia, the UAE, Jordan and Libya; adding another is a one-line change in the app's source.

## 6. What is still Egypt-specific

- Speed cameras: the bundled camera list is Egypt only. Speed limits come from the map data (`maxspeed`), so those work
  anywhere.
- Chargers: the bundled snapshot is Egypt only, and the weekly refresh asks Open Charge Map for one of the five country
  codes.
- Routing times use a fixed table per road class, not local speeds, so they are estimates everywhere.
- Offline routing ignores turn restrictions.
- Labels prefer an Arabic name when the map data has one, then the local name.
