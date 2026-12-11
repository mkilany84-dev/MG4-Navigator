/*
 * Builder.java: builds the two data files this app reads besides the map.
 *
 *   java -cp planetiler.jar:. Builder <region.osm.pbf> <region.mroute>
 *
 * args[0] is an OpenStreetMap extract in .osm.pbf form (Geofabrik, or any other OSM extract).
 * args[1] is the road graph to write; the search index is written next to it with the same name
 * and a .msearch extension, so "egypt.mroute" also produces "egypt.msearch".
 *
 * The .mroute file is the offline routing graph: nodes, road segments, highway class, oneway,
 * roundabout, names and turn restrictions. The .msearch file is the offline search index: places,
 * POIs and named streets, sorted by name, with a rank so cities come before streets.
 *
 * Both formats are this project's own and are read by OfflineRouter.java and SearchIndex.kt in the
 * app. The map itself is a normal .mbtiles in the OpenMapTiles schema, built with Planetiler; see
 * BUILD-DATA.md for the full pipeline.
 *
 * It needs Planetiler on the classpath for its OSM reader (com.onthegomap.planetiler), and the file
 * must be named Builder.java because the class is Builder.
 */

import com.onthegomap.planetiler.reader.osm.*;
import com.carrotsearch.hppc.LongArrayList;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

/** Builds the compact MG4 road graph (.mroute) from an OSM PBF. */
public class Builder {
  static class IL { int[] a = new int[1024]; int n;
    void add(int v) { if (n == a.length) a = Arrays.copyOf(a, n * 2); a[n++] = v; }
    int get(int i) { return a[i]; } }

  /** POIs and named streets for the offline search index. */
  static final LongArrayList poiIds = new LongArrayList();
  static final List<String> poiNames = new ArrayList<>(), poiEn = new ArrayList<>();
  static final IL poiTypes = new IL();

  static final Map<String,Integer> HWCLASS = new HashMap<>();
  static final int[] HWSPEED = {90, 80, 65, 55, 45, 40, 30, 20, 15, 40, 40, 40, 40, 30};
  static {
    String[] h = {"motorway","trunk","primary","secondary","tertiary","unclassified","residential","service","living_street","motorway_link","trunk_link","primary_link","secondary_link","tertiary_link"};
    for (int i = 0; i < h.length; i++) HWCLASS.put(h[i], i);
    HWCLASS.put("road", 5);
  }

  /** Rank for the search index: lower is more important. -1 means "not a searchable place". */
  static int poiType(Map<String,Object> t) {
    String place = tag(t, "place");
    if (place != null) {
      switch (place) {
        case "city": return 0;
        case "town": return 1;
        case "village": return 2;
        case "suburb": case "borough": return 3;
        case "neighbourhood": case "quarter": return 4;
        case "hamlet": case "locality": return 5;
        case "island": return 6;
        default: return 5;
      }
    }
    String hw = tag(t, "highway");
    if (hw != null) return -1;                       // street furniture, not a place
    String rail = tag(t, "railway");
    if (rail != null && (rail.equals("station") || rail.equals("halt"))) return 12;
    if (tag(t, "amenity") != null) return 20;
    if (tag(t, "shop") != null) return 24;
    if (tag(t, "tourism") != null) return 22;
    if (tag(t, "leisure") != null) return 26;
    if (tag(t, "healthcare") != null) return 21;
    if (tag(t, "office") != null) return 30;
    if (tag(t, "historic") != null) return 28;
    return -1;
  }

  /** Arabic/Latin key used for matching: no diacritics, alef/ya/ta-marbuta unified, lower case, single spaces. */
  static String normKey(String q) {
    if (q == null) return "";
    StringBuilder sb = new StringBuilder(q.length());
    for (int i = 0; i < q.length(); i++) {
      char c = q.charAt(i);
      if (c >= 0x064B && c <= 0x065F) continue;
      if (c == 0x0670 || c == 0x0640) continue;
      if (c == 0x0623 || c == 0x0625 || c == 0x0622) c = 0x0627;
      else if (c == 0x0649) c = 0x064A;
      else if (c == 0x0629) c = 0x0647;
      else if (c == 0x0624) c = 0x0648;
      else if (c == 0x0626) c = 0x064A;
      if (Character.isWhitespace(c)) { if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') sb.append(' '); continue; }
      sb.append(Character.toLowerCase(c));
    }
    return sb.toString().trim();
  }

  static String tag(Map<String,Object> t, String k) { Object o = t.get(k); return o == null ? null : o.toString(); }

  static int parseSpeed(String s) {
    if (s == null) return 0;
    try {
      String d = s.trim().toLowerCase();
      boolean mph = d.contains("mph");
      int i = 0; while (i < d.length() && Character.isDigit(d.charAt(i))) i++;
      if (i == 0) return 0;
      int v = Integer.parseInt(d.substring(0, i));
      if (mph) v = (int) Math.round(v * 1.609);
      return v;
    } catch (Exception e) { return 0; }
  }

  static double hav(int la1, int lo1, int la2, int lo2) {
    double p1 = Math.toRadians(la1 / 1e6), p2 = Math.toRadians(la2 / 1e6);
    double dl = Math.toRadians((lo2 - lo1) / 1e6), dp = p2 - p1;
    double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
    return 2 * 6371000.0 * Math.asin(Math.min(1, Math.sqrt(a)));
  }

  public static void main(String[] args) throws Exception {
    Path pbf = Path.of(args[0]); Path out = Path.of(args[1]);
    long t0 = System.currentTimeMillis();
    // ---- pass A: ways
    LongArrayList refs = new LongArrayList();
    IL wayOff = new IL(), wayHw = new IL(), wayOw = new IL(), wayRb = new IL(), wayName = new IL(), wayMax = new IL();
    LongArrayList wayIdList = new LongArrayList();
    LongArrayList rFrom = new LongArrayList(), rVia = new LongArrayList(), rTo = new LongArrayList();
    IL rOnly = new IL();
    Map<String,Integer> nameIds = new HashMap<>(); List<String> names = new ArrayList<>();
    names.add(""); nameIds.put("", 0);
    try (var src = OsmInputFile.readFrom(pbf)) {
      src.forEachBlock(block -> {
        for (OsmElement el : block.decodeElements()) {
          if (el instanceof OsmElement.Node) {
            OsmElement.Node n = (OsmElement.Node) el;
            Map<String,Object> nt = n.tags();
            if (nt.isEmpty()) continue;
            String pn = tag(nt, "name");
            if (pn == null || pn.isEmpty()) continue;
            int ty = poiType(nt);
            if (ty < 0) continue;
            synchronized (poiIds) {
              poiIds.add(n.id()); poiNames.add(pn);
              String pe = tag(nt, "name:en"); poiEn.add(pe == null ? "" : pe); poiTypes.add(ty);
            }
            continue;
          }
          if (el instanceof OsmElement.Relation) {
            OsmElement.Relation rel = (OsmElement.Relation) el;
            Map<String,Object> rt = rel.tags();
            if (!"restriction".equals(tag(rt, "type"))) continue;
            String res = tag(rt, "restriction");
            if (res == null) res = tag(rt, "restriction:motorcar");
            if (res == null) continue;
            long fromW = 0, viaN = 0, toW = 0; boolean viaWay = false;
            for (var mem : rel.members()) {
              String role = mem.role();
              if ("from".equals(role) && mem.type() == OsmElement.Type.WAY) fromW = mem.id();
              else if ("to".equals(role) && mem.type() == OsmElement.Type.WAY) toW = mem.id();
              else if ("via".equals(role)) { if (mem.type() == OsmElement.Type.NODE) viaN = mem.id(); else viaWay = true; }
            }
            if (fromW != 0 && toW != 0 && viaN != 0 && !viaWay) {
              synchronized (rFrom) {
                rFrom.add(fromW); rVia.add(viaN); rTo.add(toW); rOnly.add(res.startsWith("only_") ? 1 : 0);
              }
            }
            continue;
          }
          if (!(el instanceof OsmElement.Way)) continue;
          OsmElement.Way w = (OsmElement.Way) el;
          Map<String,Object> t = w.tags();
          String hw = tag(t, "highway");
          if (hw == null) continue;
          Integer cls = HWCLASS.get(hw);
          if (cls == null) continue;
          String acc = tag(t, "access"), mv = tag(t, "motor_vehicle"), veh = tag(t, "vehicle"), mc = tag(t, "motorcar");
          boolean yes = "yes".equals(mv) || "yes".equals(mc) || "designated".equals(mv) || "permissive".equals(mv);
          if (!yes && ("no".equals(acc) || "private".equals(acc) || "no".equals(mv) || "no".equals(veh) || "no".equals(mc))) continue;
          if ("parking_aisle".equals(tag(t, "service")) || "yes".equals(tag(t, "area"))) continue;
          if (w.nodes().size() < 2) continue;
          String junction = tag(t, "junction");
          boolean rb = "roundabout".equals(junction) || "circular".equals(junction);
          String ow = tag(t, "oneway");
          int o = 0;
          if ("yes".equals(ow) || "true".equals(ow) || "1".equals(ow)) o = 1;
          else if ("-1".equals(ow) || "reverse".equals(ow)) o = 2;
          else if ("no".equals(ow) || "false".equals(ow) || "0".equals(ow)) o = 0;
          else if (rb || cls == 0 || cls == 9) o = 1;
          String nm = tag(t, "name"), en = tag(t, "name:en"), ref = tag(t, "ref");
          if (nm == null || nm.isEmpty()) { nm = ref == null ? "" : ref; if (en == null || en.isEmpty()) en = nm; }
          if (en == null) en = "";
          String key = nm.isEmpty() && en.isEmpty() ? "" : nm + "\u0000" + en;
          int ms = parseSpeed(tag(t, "maxspeed"));
          synchronized (refs) {
            Integer nid = nameIds.get(key);
            if (nid == null) { nid = names.size(); names.add(key); nameIds.put(key, nid); }
            wayOff.add(refs.size());
            refs.add(w.nodes().toArray());
            wayHw.add(cls); wayOw.add(o); wayRb.add(rb ? 1 : 0); wayName.add(nid); wayMax.add(ms);
            wayIdList.add(w.id());
          }
        }
      });
    }
    int W = wayHw.n; wayOff.add(refs.size());
    System.err.println("ways=" + W + " refs=" + refs.size() + " names=" + names.size() + " t=" + (System.currentTimeMillis() - t0) / 1000);
    // unique node ids with usage counts (endpoints counted twice extra so they become junctions)
    long[] all = new long[refs.size() + 2 * W];
    int p = 0;
    for (int i = 0; i < W; i++) {
      int s = wayOff.get(i), e = wayOff.get(i + 1);
      for (int j = s; j < e; j++) all[p++] = refs.get(j);
      all[p++] = refs.get(s); all[p++] = refs.get(e - 1);
    }
    Arrays.sort(all);
    int U = 0; for (int i = 0; i < all.length; i++) if (i == 0 || all[i] != all[i - 1]) U++;
    long[] uniq = new long[U]; byte[] cnt = new byte[U];
    int u = -1;
    for (int i = 0; i < all.length; i++) {
      if (i == 0 || all[i] != all[i - 1]) { u++; uniq[u] = all[i]; }
      if (cnt[u] < 100) cnt[u]++;
    }
    all = null;
    System.err.println("unique nodes=" + U + " t=" + (System.currentTimeMillis() - t0) / 1000);
    // ---- pass B: node coordinates (graph nodes and search POIs)
    int[] ulat = new int[U], ulon = new int[U];
    int P = poiIds.size();
    long[] poiKey = new long[P];
    int[] poiLat = new int[P], poiLon = new int[P];
    for (int i = 0; i < P; i++) poiKey[i] = (poiIds.get(i) << 20) | i;
    Arrays.sort(poiKey);
    long lo = Math.min(uniq[0], P > 0 ? (poiKey[0] >>> 20) : Long.MAX_VALUE);
    long hi = Math.max(uniq[U - 1], P > 0 ? (poiKey[P - 1] >>> 20) : Long.MIN_VALUE);
    final long flo = lo, fhi = hi;
    try (var src = OsmInputFile.readFrom(pbf)) {
      src.forEachBlock(block -> {
        for (OsmElement el : block.decodeElements()) {
          if (!(el instanceof OsmElement.Node)) continue;
          OsmElement.Node n = (OsmElement.Node) el;
          long id = n.id();
          if (id < flo || id > fhi) continue;
          int la = (int) Math.round(n.lat() * 1e6), lo2 = (int) Math.round(n.lon() * 1e6);
          int k = Arrays.binarySearch(uniq, id);
          if (k >= 0) { ulat[k] = la; ulon[k] = lo2; }
          int pk = Arrays.binarySearch(poiKey, id << 20);
          if (pk >= 0) { int idx = (int) (poiKey[pk] & 0xfffff); poiLat[idx] = la; poiLon[idx] = lo2; }
        }
      });
    }
    System.err.println("coords done t=" + (System.currentTimeMillis() - t0) / 1000);
    int[] gIdx = new int[U]; int N = 0;
    for (int i = 0; i < U; i++) gIdx[i] = (cnt[i] >= 2 && ulat[i] != 0) ? N++ : -1;
    // ---- edges
    IL eA = new IL(), eB = new IL(), eLen = new IL(), eName = new IL(), eShOff = new IL(), eShCnt = new IL(), eMeta = new IL();
    int[] wayE0 = new int[W], wayE1 = new int[W];
    IL shapes = new IL();
    int[] seg = new int[64];
    for (int w = 0; w < W; w++) {
      int s = wayOff.get(w), e = wayOff.get(w + 1);
      int cls = wayHw.get(w);
      int speed = wayMax.get(w) > 0 ? (int) Math.max(5, Math.round(wayMax.get(w) * 0.85)) : HWSPEED[cls];
      if (speed > 130) speed = 130;
      wayE0[w] = eA.n;
      int posted = wayMax.get(w);
      int lim = posted > 0 ? Math.min(127, posted) : Math.min(127, HWSPEED[cls]);
      int limFlag = posted > 0 ? 1 : 0;
      int start = -1; int segN = 0; boolean bad = false;
      int prevU = -1;
      int[] idx = new int[e - s];
      boolean ok = true;
      for (int j = s; j < e; j++) { int k = Arrays.binarySearch(uniq, refs.get(j)); idx[j - s] = k; if (k < 0 || ulat[k] == 0) { ok = false; } }
      if (!ok) { // drop nodes without coordinates (outside extract)
        int c = 0; for (int x : idx) if (x >= 0 && ulat[x] != 0) c++;
        int[] nidx = new int[c]; c = 0; for (int x : idx) if (x >= 0 && ulat[x] != 0) nidx[c++] = x;
        idx = nidx;
        if (idx.length < 2) continue;
      }
      int startI = 0;
      for (int i = 1; i < idx.length; i++) {
        boolean last = i == idx.length - 1;
        if (gIdx[idx[i]] >= 0 && (cnt[idx[i]] >= 2) || last) {
          int a = gIdx[idx[startI]], b = gIdx[idx[i]];
          if (a >= 0 && b >= 0 && a != b) {
            double len = 0; int shOff = shapes.n / 2; int shCnt = 0;
            int pl = ulat[idx[startI]], po = ulon[idx[startI]];
            for (int k = startI + 1; k <= i; k++) {
              int la = ulat[idx[k]], lo2 = ulon[idx[k]];
              len += hav(pl, po, la, lo2); pl = la; po = lo2;
              if (k < i) { shapes.add(la); shapes.add(lo2); shCnt++; }
            }
            eA.add(a); eB.add(b); eLen.add((int) Math.round(len * 10)); eName.add(wayName.get(w));
            eShOff.add(shOff); eShCnt.add(shCnt);
            eMeta.add((speed & 0xff) | (wayOw.get(w) << 8) | (wayRb.get(w) << 10) | (cls << 12) | ((lim & 0x7f) << 16) | (limFlag << 23));
          }
          startI = i;
        }
      }
      wayE1[w] = eA.n;
    }
    int E0 = eA.n;
    System.err.println("graph nodes=" + N + " edges=" + E0 + " t=" + (System.currentTimeMillis() - t0) / 1000);
    // ---- components (keep big ones)
    int[] par = new int[N]; for (int i = 0; i < N; i++) par[i] = i;
    for (int e = 0; e < E0; e++) {
      int x = find(par, eA.get(e)), y = find(par, eB.get(e)); if (x != y) par[x] = y;
    }
    int[] csz = new int[N]; for (int i = 0; i < N; i++) csz[find(par, i)]++;
    int[] newIdx = new int[N]; int N2 = 0;
    for (int i = 0; i < N; i++) newIdx[i] = csz[find(par, i)] >= 300 ? N2++ : -1;
    int[] nLat = new int[N2], nLon = new int[N2];
    for (int i = 0; i < U; i++) if (gIdx[i] >= 0 && newIdx[gIdx[i]] >= 0) { nLat[newIdx[gIdx[i]]] = ulat[i]; nLon[newIdx[gIdx[i]]] = ulon[i]; }
    // keep edges
    int E = 0; int[] keep = new int[E0];
    for (int e = 0; e < E0; e++) if (newIdx[eA.get(e)] >= 0) keep[E++] = e;
    System.err.println("kept nodes=" + N2 + " edges=" + E);
    // ---- turn restrictions -> (node, fromEdge, toEdge) triples on kept edges
    int[] keepIdx = new int[E0]; Arrays.fill(keepIdx, -1);
    for (int k = 0; k < E; k++) keepIdx[keep[k]] = k;
    long[] wPack = new long[W];
    for (int i = 0; i < W; i++) wPack[i] = (wayIdList.get(i) << 22) | i;
    Arrays.sort(wPack);
    ArrayList<int[]> trip = new ArrayList<>();
    for (int i = 0; i < rFrom.size(); i++) {
      int wf = wayOf(wPack, rFrom.get(i)), wt = wayOf(wPack, rTo.get(i));
      if (wf < 0 || wt < 0) continue;
      int kk = Arrays.binarySearch(uniq, rVia.get(i));
      if (kk < 0) continue;
      int gn = gIdx[kk];
      if (gn < 0) continue;
      int node = newIdx[gn];
      if (node < 0) continue;
      for (int e = wayE0[wf]; e < wayE1[wf]; e++) {
        int kf = keepIdx[e];
        if (kf < 0) continue;
        int ow = (eMeta.get(e) >> 8) & 3;
        boolean fromOk = (newIdx[eB.get(e)] == node && ow != 2) || (newIdx[eA.get(e)] == node && ow != 1);
        if (!fromOk) continue;
        for (int e2 = wayE0[wt]; e2 < wayE1[wt]; e2++) {
          int kt = keepIdx[e2];
          if (kt < 0) continue;
          int ow2 = (eMeta.get(e2) >> 8) & 3;
          boolean toOk = (newIdx[eA.get(e2)] == node && ow2 != 2) || (newIdx[eB.get(e2)] == node && ow2 != 1);
          if (!toOk) continue;
          if (rOnly.get(i) == 1) {
            for (int j = fc[node]; j < fc[node + 1]; j++) {
              int ke = adj[j] >> 1;
              if (ke != kt) trip.add(new int[]{node, kf, ke});
            }
          } else trip.add(new int[]{node, kf, kt});
        }
      }
    }
    trip.sort((x, y) -> x[0] != y[0] ? Integer.compare(x[0], y[0]) : (x[1] != y[1] ? Integer.compare(x[1], y[1]) : Integer.compare(x[2], y[2])));
    ArrayList<int[]> trips = new ArrayList<>();
    for (int[] t : trip) {
      if (!trips.isEmpty()) {
        int[] l = trips.get(trips.size() - 1);
        if (l[0] == t[0] && l[1] == t[1] && l[2] == t[2]) continue;
      }
      trips.add(t);
    }
    System.err.println("turn restrictions=" + trips.size() + " from relations=" + rFrom.size());
    // ---- adjacency CSR
    int[] fc = new int[N2 + 1], rc = new int[N2 + 1];
    for (int k = 0; k < E; k++) {
      int e = keep[k]; int a = newIdx[eA.get(e)], b = newIdx[eB.get(e)]; int ow = (eMeta.get(e) >> 8) & 3;
      if (ow != 2) { fc[a + 1]++; rc[b + 1]++; }
      if (ow != 1) { fc[b + 1]++; rc[a + 1]++; }
    }
    for (int i = 0; i < N2; i++) { fc[i + 1] += fc[i]; rc[i + 1] += rc[i]; }
    int[] adj = new int[fc[N2]], radj = new int[rc[N2]];
    int[] fp = Arrays.copyOf(fc, N2), rp = Arrays.copyOf(rc, N2);
    for (int k = 0; k < E; k++) {
      int e = keep[k]; int a = newIdx[eA.get(e)], b = newIdx[eB.get(e)]; int ow = (eMeta.get(e) >> 8) & 3;
      if (ow != 2) { adj[fp[a]++] = (k << 1); radj[rp[b]++] = (k << 1); }
      if (ow != 1) { adj[fp[b]++] = (k << 1) | 1; radj[rp[a]++] = (k << 1) | 1; }
    }
    // ---- grid
    int minLat = Integer.MAX_VALUE, minLon = Integer.MAX_VALUE, maxLat = Integer.MIN_VALUE, maxLon = Integer.MIN_VALUE;
    for (int i = 0; i < N2; i++) { minLat = Math.min(minLat, nLat[i]); maxLat = Math.max(maxLat, nLat[i]); minLon = Math.min(minLon, nLon[i]); maxLon = Math.max(maxLon, nLon[i]); }
    final int CELL = 10000;
    minLat = Math.floorDiv(minLat, CELL) * CELL; minLon = Math.floorDiv(minLon, CELL) * CELL;
    int rows = (maxLat - minLat) / CELL + 1, cols = (maxLon - minLon) / CELL + 1;
    long cells = (long) rows * cols;
    int[] cellCnt = new int[(int) cells + 1];
    for (int pass = 0; pass < 2; pass++) {
      int[] fill = pass == 1 ? Arrays.copyOf(cellCnt, (int) cells) : null;
      int[] cellEdges = pass == 1 ? new int[cellCnt[(int) cells]] : null;
      for (int k = 0; k < E; k++) {
        int e = keep[k]; int a = newIdx[eA.get(e)], b = newIdx[eB.get(e)];
        int sc = eShCnt.get(e), so = eShOff.get(e);
        int[] px = new int[sc + 2], py = new int[sc + 2];
        px[0] = nLat[a]; py[0] = nLon[a]; px[sc + 1] = nLat[b]; py[sc + 1] = nLon[b];
        for (int q = 0; q < sc; q++) { px[q + 1] = shapes.get((so + q) * 2); py[q + 1] = shapes.get((so + q) * 2 + 1); }
        int[] seen = new int[16]; int sn = 0;
        for (int q = 0; q + 1 < px.length; q++) {
          int steps = Math.max(1, (int) (Math.max(Math.abs(px[q + 1] - px[q]), Math.abs(py[q + 1] - py[q])) / 3000) + 1);
          for (int z = 0; z <= steps; z++) {
            int la = px[q] + (int) ((long) (px[q + 1] - px[q]) * z / steps), lo2 = py[q] + (int) ((long) (py[q + 1] - py[q]) * z / steps);
            int r = (la - minLat) / CELL, c = (lo2 - minLon) / CELL;
            if (r < 0 || r >= rows || c < 0 || c >= cols) continue;
            int cell = r * cols + c;
            boolean dup = false; for (int s2 = 0; s2 < sn; s2++) if (seen[s2] == cell) { dup = true; break; }
            if (dup) continue;
            if (sn == seen.length) seen = Arrays.copyOf(seen, sn * 2);
            seen[sn++] = cell;
            if (pass == 0) cellCnt[cell + 1]++; else cellEdges[fill[cell]++] = k;
          }
        }
      }
      if (pass == 0) { for (int i = 0; i < cells; i++) cellCnt[i + 1] += cellCnt[i]; }
      else { writeAll(out, N2, E, keep, newIdx, nLat, nLon, adj, radj, fc, rc, eA, eB, eLen, eName, eShOff, eShCnt, eMeta, shapes, names, rows, cols, minLat, minLon, CELL, cellCnt, cellEdges, trips); }
    }
    // ---- search index: named POIs (nodes) and named streets (ways)
    IL stName = new IL(), stLat = new IL(), stLon = new IL();
    for (int w = 0; w < W; w++) {
      int nid = wayName.get(w);
      if (nid == 0 || wayE1[w] <= wayE0[w]) continue;
      int s0 = wayOff.get(w), e0 = wayOff.get(w + 1);
      int mid = (s0 + e0) / 2;
      int k = Arrays.binarySearch(uniq, refs.get(mid));
      if (k < 0 || ulat[k] == 0) continue;
      stName.add(nid); stLat.add(ulat[k]); stLon.add(ulon[k]);
    }
    Path sout = out.resolveSibling(out.getFileName().toString().replaceAll("\\.mroute$", ".msearch"));
    int sn = writeSearch(sout, names, stName, stLat, stLon, poiNames, poiEn, poiTypes, poiLat, poiLon);
    System.err.println("search entries=" + sn + " size=" + Files.size(sout));
    System.err.println("DONE t=" + (System.currentTimeMillis() - t0) / 1000 + " size=" + Files.size(out));
  }

  /** Writes the offline search index: every entry has a normalised key, a display name, a rank and a coordinate. */
  static int writeSearch(Path out, List<String> wayNames, IL stName, IL stLat, IL stLon,
                         List<String> poiNames, List<String> poiEn, IL poiTypes, int[] poiLat, int[] poiLon) throws IOException {
    int n = stName.n + poiNames.size();
    String[] keys = new String[n]; String[] disp = new String[n];
    int[] type = new int[n], la = new int[n], lo2 = new int[n];
    int p = 0;
    for (int i = 0; i < poiNames.size(); i++) {
      if (poiLat[i] == 0) continue;
      String nm = poiNames.get(i);
      String en = poiEn.get(i);
      String key = normKey(nm);
      if (key.isEmpty() && en.isEmpty()) continue;
      if (key.isEmpty()) key = normKey(en);
      keys[p] = key; disp[p] = nm; type[p] = poiTypes.get(i); la[p] = poiLat[i]; lo2[p] = poiLon[i]; p++;
      String ek = normKey(en);
      if (!ek.isEmpty() && !ek.equals(key)) { keys[p] = ek; disp[p] = en; type[p] = poiTypes.get(i); la[p] = poiLat[i]; lo2[p] = poiLon[i]; p++; }
    }
    for (int i = 0; i < stName.n; i++) {
      String full = wayNames.get(stName.get(i));
      int z = full.indexOf('\u0000');
      String nm = z < 0 ? full : full.substring(0, z);
      String en = z < 0 ? "" : full.substring(z + 1);
      String key = normKey(nm.isEmpty() ? en : nm);
      if (key.isEmpty()) continue;
      keys[p] = key; disp[p] = nm.isEmpty() ? en : nm; type[p] = 10; la[p] = stLat.get(i); lo2[p] = stLon.get(i); p++;
      String ek = normKey(en);
      if (!ek.isEmpty() && !ek.equals(key)) { keys[p] = ek; disp[p] = en; type[p] = 10; la[p] = stLat.get(i); lo2[p] = stLon.get(i); p++; }
    }
    n = p;
    Integer[] order = new Integer[n];
    for (int i = 0; i < n; i++) order[i] = i;
    final String[] fk = keys;
    Arrays.sort(order, (a, b) -> fk[a].compareTo(fk[b]));
    ByteArrayOutputStream kb = new ByteArrayOutputStream(), nb = new ByteArrayOutputStream();
    int[] kOff = new int[n], kLen = new int[n], nOff = new int[n], nLen = new int[n];
    for (int i = 0; i < n; i++) {
      int o = order[i];
      byte[] k = keys[o].getBytes("UTF-8"), d = disp[o].getBytes("UTF-8");
      kOff[i] = kb.size(); kLen[i] = k.length; kb.write(k);
      nOff[i] = nb.size(); nLen[i] = d.length; nb.write(d);
    }
    byte[] kbz = kb.toByteArray(), nbz = nb.toByteArray();
    try (FileChannel ch = FileChannel.open(out, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
      ByteBuffer h = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
      h.putInt(0x53454152); h.putInt(1); h.putInt(n); h.putInt(kbz.length); h.putInt(nbz.length); h.putInt(0); h.putInt(0); h.putInt(0);
      h.position(0); h.limit(32); ch.write(h);
      ByteBuffer rec = ByteBuffer.allocate(n * 7 * 4).order(ByteOrder.LITTLE_ENDIAN);
      for (int i = 0; i < n; i++) {
        int o = order[i];
        rec.putInt(kOff[i]); rec.putInt(kLen[i]); rec.putInt(nOff[i]); rec.putInt(nLen[i]);
        rec.putInt(type[o]); rec.putInt(la[o]); rec.putInt(lo2[o]);
      }
      rec.flip(); while (rec.hasRemaining()) ch.write(rec);
      ByteBuffer bb = ByteBuffer.wrap(kbz); while (bb.hasRemaining()) ch.write(bb);
      bb = ByteBuffer.wrap(nbz); while (bb.hasRemaining()) ch.write(bb);
    }
    return n;
  }

  static int wayOf(long[] wPack, long wayId) {
    int k = Arrays.binarySearch(wPack, wayId << 22);
    if (k < 0) return -1;
    return (int) (wPack[k] & 0x3fffff);
  }

  static int find(int[] p, int x) { while (p[x] != x) { p[x] = p[p[x]]; x = p[x]; } return x; }

  static void writeAll(Path out, int N, int E, int[] keep, int[] newIdx, int[] nLat, int[] nLon, int[] adj, int[] radj, int[] fc, int[] rc,
      IL eA, IL eB, IL eLen, IL eName, IL eShOff, IL eShCnt, IL eMeta, IL shapes, List<String> names, int rows, int cols, int minLat, int minLon, int CELL,
      int[] cellOff, int[] cellEdges, List<int[]> trips) throws IOException {
    // re-pack shapes for kept edges and names
    IL ns = new IL(); int[] shOff = new int[E];
    Map<Integer,Integer> nameRemap = new HashMap<>(); List<String> nn = new ArrayList<>(); nn.add("");
    int[] eNm = new int[E];
    for (int k = 0; k < E; k++) {
      int e = keep[k]; int c = eShCnt.get(e), o = eShOff.get(e);
      shOff[k] = ns.n / 2;
      for (int q = 0; q < c * 2; q++) ns.add(shapes.get(o * 2 + q));
      int old = eName.get(e);
      Integer m = nameRemap.get(old);
      if (m == null) { m = nn.size(); nn.add(names.get(old)); nameRemap.put(old, m); }
      eNm[k] = old == 0 ? 0 : m;
    }
    ByteArrayOutputStream nb = new ByteArrayOutputStream(); int[] nOff = new int[nn.size() + 1];
    for (int i = 0; i < nn.size(); i++) { nOff[i] = nb.size(); nb.write(nn.get(i).getBytes("UTF-8")); }
    nOff[nn.size()] = nb.size();
    byte[] nbytes = nb.toByteArray();
    try (FileChannel ch = FileChannel.open(out, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
      ByteBuffer h = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN);
      h.putInt(0x5234474D); h.putInt(2); h.putInt(N); h.putInt(E); h.putInt(adj.length); h.putInt(radj.length); h.putInt(ns.n / 2);
      h.putInt(nn.size()); h.putInt(nbytes.length); h.putInt(rows); h.putInt(cols); h.putInt(minLat); h.putInt(minLon); h.putInt(CELL); h.putInt(cellEdges.length);
      h.position(60); h.putInt(trips.size());   // turn restrictions, appended at the end of the file
      h.position(0); h.limit(80); ch.write(h);
      wi(ch, nLat, N); wi(ch, nLon, N); wi(ch, fc, N + 1); wi(ch, adj, adj.length); wi(ch, rc, N + 1); wi(ch, radj, radj.length);
      int[] ed = new int[E * 7];
      for (int k = 0; k < E; k++) { int e = keep[k];
        ed[k * 7] = newIdx[eA.get(e)]; ed[k * 7 + 1] = newIdx[eB.get(e)]; ed[k * 7 + 2] = eLen.get(e); ed[k * 7 + 3] = eNm[k];
        ed[k * 7 + 4] = shOff[k]; ed[k * 7 + 5] = eShCnt.get(e); ed[k * 7 + 6] = eMeta.get(e); }
      wi(ch, ed, ed.length); wi(ch, ns.a, ns.n); wi(ch, nOff, nOff.length);
      ByteBuffer nbb = ByteBuffer.allocate((nbytes.length + 3) / 4 * 4); nbb.put(nbytes); nbb.position(0); ch.write(nbb);
      wi(ch, cellOff, rows * cols + 1); wi(ch, cellEdges, cellEdges.length);
      // turn restrictions last, so the reader can find them from the end of the file
      if (!trips.isEmpty()) {
        ByteBuffer tb = ByteBuffer.allocate(trips.size() * 12).order(ByteOrder.LITTLE_ENDIAN);
        for (int[] t : trips) { tb.putInt(t[0]); tb.putInt(t[1]); tb.putInt(t[2]); }
        tb.flip(); while (tb.hasRemaining()) ch.write(tb);
      }
    }
  }
  static void wi(FileChannel ch, int[] a, int n) throws IOException {
    ByteBuffer b = ByteBuffer.allocate(1 << 20).order(ByteOrder.LITTLE_ENDIAN);
    int i = 0;
    while (i < n) { b.clear(); int c = Math.min(n - i, b.capacity() / 4); for (int j = 0; j < c; j++) b.putInt(a[i + j]); b.flip(); while (b.hasRemaining()) ch.write(b); i += c; }
  }
}
