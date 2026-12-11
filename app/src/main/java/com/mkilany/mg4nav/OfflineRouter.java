package com.mkilany.mg4nav;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Offline car router over the compact .mroute graph (see tools Builder). Pure Java, no Android APIs. */
public class OfflineRouter {
    public static class Result {
        public double[] lat, lon, cum;
        public String[] type, mod, nameLocal, nameEn;
        public int[] exit;
        public double[] sDist, sDur, sAlong, sLat, sLon;
        public double distance, duration;
    }

    private static class Snap { int edge; double along, lat, lon, dist; }
    private static class Seg { int code; double[] la, lo; double len; double sec; int name; boolean rb; int cls; int edge; boolean fwd; }

    private static final int INF = Integer.MAX_VALUE / 2;
    private static final int SEED = Integer.MIN_VALUE;

    private final int N, E, rows, cols, minLat, minLon, cell;
    private final IntBuffer nLat, nLon, fOff, adj, rOff, radj, ed, sh, nameOff, cellOff, cellEdges;
    private final ByteBuffer nameBytes;
    private final RandomAccessFile raf;
    private int[] distF, distB, predF, predB;
    private int[] touchedF, touchedB; private int nF, nB;
    private int resCount = 0; private int[] resNode = new int[0], resFromE = new int[0], resToE = new int[0];
    private final int[] pen;
    private int[] lastEdges = new int[0];

    public OfflineRouter(File f) throws Exception {
        raf = new RandomAccessFile(f, "r");
        FileChannel ch = raf.getChannel();
        MappedByteBuffer mb = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size());
        mb.order(ByteOrder.LITTLE_ENDIAN);
        if (mb.getInt(0) != 0x5234474D) throw new IllegalArgumentException("Not a route file");
        N = mb.getInt(8); E = mb.getInt(12);
        int A = mb.getInt(16), RA = mb.getInt(20), S = mb.getInt(24), NC = mb.getInt(28), NB = mb.getInt(32);
        rows = mb.getInt(36); cols = mb.getInt(40); minLat = mb.getInt(44); minLon = mb.getInt(48); cell = mb.getInt(52);
        int CE = mb.getInt(56);
        long pos = 80;
        nLat = sec(mb, pos, N); pos += 4L * N;
        nLon = sec(mb, pos, N); pos += 4L * N;
        fOff = sec(mb, pos, N + 1); pos += 4L * (N + 1);
        adj = sec(mb, pos, A); pos += 4L * A;
        rOff = sec(mb, pos, N + 1); pos += 4L * (N + 1);
        radj = sec(mb, pos, RA); pos += 4L * RA;
        ed = sec(mb, pos, E * 7); pos += 4L * E * 7;
        sh = sec(mb, pos, S * 2); pos += 8L * S;
        nameOff = sec(mb, pos, NC + 1); pos += 4L * (NC + 1);
        mb.position((int) pos); mb.limit((int) (pos + NB)); nameBytes = mb.slice(); mb.limit(mb.capacity());
        pos += (NB + 3) / 4 * 4;
        long cells = (long) rows * cols;
        cellOff = sec(mb, pos, (int) cells + 1); pos += 4L * (cells + 1);
        cellEdges = sec(mb, pos, CE);
        if (mb.getInt(4) >= 2) {
            resCount = mb.getInt(60);
            if (resCount > 0) {
                long off = ch.size() - 12L * resCount;
                ByteBuffer rb = mb.duplicate(); rb.order(ByteOrder.LITTLE_ENDIAN);
                rb.position((int) off); rb.limit((int) (off + 12L * resCount));
                IntBuffer ib = rb.asIntBuffer();
                resNode = new int[resCount]; resFromE = new int[resCount]; resToE = new int[resCount];
                for (int i = 0; i < resCount; i++) { resNode[i] = ib.get(i * 3); resFromE[i] = ib.get(i * 3 + 1); resToE[i] = ib.get(i * 3 + 2); }
            }
        }
        distF = new int[N]; distB = new int[N]; predF = new int[N]; predB = new int[N];
        Arrays.fill(distF, INF); Arrays.fill(distB, INF);
        touchedF = new int[1 << 16]; touchedB = new int[1 << 16];
        pen = new int[E];
        int tc = 0;
        for (int e = 0; e < E; e++) if (((ed.get(e * 7 + 6) >> 24) & 1) != 0) tc++;
        tollEdges = tc;
    }

    // ---- item 21/22: route options (set by the UI before routing)
    /** 0 = fastest, 1 = shortest distance. */
    public static volatile int mode = 0;
    public static volatile boolean avoidHighways = false;
    public static volatile boolean avoidTolls = false;
    /** Edges flagged as toll in the loaded file; 0 means the file predates toll data (avoid-tolls then does nothing). */
    public int tollEdges = 0;
    private boolean toll(int e) { return ((eMeta(e) >> 24) & 1) != 0; }

    private static IntBuffer sec(MappedByteBuffer mb, long pos, int n) {
        ByteBuffer d = mb.duplicate(); d.order(ByteOrder.LITTLE_ENDIAN);
        d.position((int) pos); d.limit((int) (pos + 4L * n));
        return d.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
    }

    public void close() { try { raf.close(); } catch (Exception ignored) {} }

    // ---- edge accessors
    private int eA(int e) { return ed.get(e * 7); }
    private int eB(int e) { return ed.get(e * 7 + 1); }
    private int eLen(int e) { return ed.get(e * 7 + 2); }
    private int eName(int e) { return ed.get(e * 7 + 3); }
    private int eShOff(int e) { return ed.get(e * 7 + 4); }
    private int eShCnt(int e) { return ed.get(e * 7 + 5); }
    private int eMeta(int e) { return ed.get(e * 7 + 6); }
    private int speed(int e) { return Math.max(5, eMeta(e) & 0xff); }
    private int oneway(int e) { return (eMeta(e) >> 8) & 3; }
    private boolean roundabout(int e) { return ((eMeta(e) >> 10) & 1) != 0; }
    private int cls(int e) { return (eMeta(e) >> 12) & 15; }

    /** Cost in seconds: free-flow time weighted by road class, plus a junction delay. */
    /** True when turning from edge [from] into edge [to] at [node] is banned by an OSM turn restriction. */
    private boolean forbidden(int node, int from, int to) {
        int lo = 0, hi = resCount - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int c = resNode[mid] != node ? Integer.compare(resNode[mid], node)
                  : (resFromE[mid] != from ? Integer.compare(resFromE[mid], from) : Integer.compare(resToE[mid], to));
            if (c == 0) return true;
            if (c < 0) lo = mid + 1; else hi = mid - 1;
        }
        return false;
    }

    private int cost(int e) {
        int c;
        if (mode == 1) c = (int) Math.round(eLen(e) / 10.0 / 13.9);   // shortest: distance at a flat 50 km/h, ignores speed and class
        else c = (int) Math.round(seconds(eLen(e) / 10.0, e) * classFactor(e));
        if (avoidHighways) { int k = cls(e); if (k == 0 || k == 1 || k == 9 || k == 10) c = c * 5; }
        if (avoidTolls && toll(e)) c = c * 20 + 600;
        if (pen[e] != 0) c = c * pen[e] / 100;   // alternative-route search: make the chosen path expensive
        return c + JUNCTION_SEC;
    }
    /** Long trips should stay on the big roads instead of rat-running through service lanes. */
    private static final double[] CLASS_COST = {0.92, 0.94, 0.96, 1.00, 1.04, 1.10, 1.18, 1.35, 1.45, 0.95, 0.96, 0.97, 1.00, 1.04};
    private double classFactor(int e) { int c = cls(e); return (c >= 0 && c < CLASS_COST.length) ? CLASS_COST[c] : 1.10; }
    private static final int JUNCTION_SEC = 5;
    /** Turning back onto the edge you came from costs this much: kills the silly U-turns. */
    private static final int UTURN_SEC = 120;
    private double seconds(double meters, int e) { return meters / (speed(e) / 3.6); }

    private String name(int id, boolean en) {
        if (id <= 0) return "";
        int s = nameOff.get(id), t = nameOff.get(id + 1);
        byte[] b = new byte[t - s];
        for (int i = 0; i < b.length; i++) b[i] = nameBytes.get(s + i);
        String full = new String(b, Charset.forName("UTF-8"));
        int z = full.indexOf('\u0000');
        String local = z < 0 ? full : full.substring(0, z);
        String english = z < 0 ? "" : full.substring(z + 1);
        return en && !english.isEmpty() ? english : local;
    }

    /** Geometry of edge in direction a->b. */
    private void geom(int e, double[] la, double[] lo) {
        int c = eShCnt(e), so = eShOff(e);
        la[0] = nLat.get(eA(e)) / 1e6; lo[0] = nLon.get(eA(e)) / 1e6;
        for (int i = 0; i < c; i++) { la[i + 1] = sh.get((so + i) * 2) / 1e6; lo[i + 1] = sh.get((so + i) * 2 + 1) / 1e6; }
        la[c + 1] = nLat.get(eB(e)) / 1e6; lo[c + 1] = nLon.get(eB(e)) / 1e6;
    }

    private static double d(double la1, double lo1, double la2, double lo2) {
        double kx = Math.cos(Math.toRadians((la1 + la2) / 2)) * 111320.0;
        double dx = (lo2 - lo1) * kx, dy = (la2 - la1) * 110574.0;
        return Math.sqrt(dx * dx + dy * dy);
    }

    // ---- snapping
    private Snap snap(double lat, double lon) {
        int r0 = (int) Math.floor((lat * 1e6 - minLat) / cell), c0 = (int) Math.floor((lon * 1e6 - minLon) / cell);
        Snap best = null; int foundRing = -1;
        for (int ring = 0; ring <= 8; ring++) {
            if (best != null && ring > foundRing + 1) break;
            for (int r = r0 - ring; r <= r0 + ring; r++) for (int c = c0 - ring; c <= c0 + ring; c++) {
                if (Math.max(Math.abs(r - r0), Math.abs(c - c0)) != ring) continue;
                if (r < 0 || r >= rows || c < 0 || c >= cols) continue;
                int cellId = r * cols + c;
                for (int i = cellOff.get(cellId); i < cellOff.get(cellId + 1); i++) {
                    int e = cellEdges.get(i);
                    Snap s = snapEdge(e, lat, lon);
                    if (best == null || s.dist < best.dist) { if (best == null) foundRing = ring; best = s; }
                }
            }
        }
        if (best == null) throw new RuntimeException("No road within 8 km of " + lat + "," + lon);
        return best;
    }

    private Snap snapEdge(int e, double lat, double lon) {
        int n = eShCnt(e) + 2;
        double[] la = new double[n], lo = new double[n];
        geom(e, la, lo);
        double kx = Math.cos(Math.toRadians(lat)) * 111320.0, ky = 110574.0;
        double bestD = Double.MAX_VALUE, bestAlong = 0, bl = la[0], bo = lo[0], acc = 0, geomLen = 0;
        double[] segLen = new double[n - 1];
        for (int i = 0; i + 1 < n; i++) { segLen[i] = d(la[i], lo[i], la[i + 1], lo[i + 1]); geomLen += segLen[i]; }
        for (int i = 0; i + 1 < n; i++) {
            double bx = (lo[i + 1] - lo[i]) * kx, by = (la[i + 1] - la[i]) * ky;
            double px = (lon - lo[i]) * kx, py = (lat - la[i]) * ky;
            double l2 = bx * bx + by * by;
            double t = l2 < 1e-9 ? 0 : Math.max(0, Math.min(1, (px * bx + py * by) / l2));
            double dx = px - t * bx, dy = py - t * by, dist = Math.sqrt(dx * dx + dy * dy);
            if (dist < bestD) { bestD = dist; bestAlong = acc + t * segLen[i]; bl = la[i] + t * (la[i + 1] - la[i]); bo = lo[i] + t * (lo[i + 1] - lo[i]); }
            acc += segLen[i];
        }
        Snap s = new Snap(); s.edge = e; s.dist = bestD; s.lat = bl; s.lon = bo;
        double L = eLen(e) / 10.0;
        s.along = geomLen < 1e-6 ? 0 : bestAlong * L / geomLen;
        return s;
    }

    // ---- heap of longs (cost<<32 | node)
    private static class Heap {
        long[] a = new long[1024]; int n;
        void push(long v) { if (n == a.length) a = Arrays.copyOf(a, n * 2); int i = n++; while (i > 0) { int p = (i - 1) >> 1; if (a[p] <= v) break; a[i] = a[p]; i = p; } a[i] = v; }
        long pop() { long top = a[0]; long v = a[--n]; int i = 0; while (true) { int c = 2 * i + 1; if (c >= n) break; if (c + 1 < n && a[c + 1] < a[c]) c++; if (a[c] >= v) break; a[i] = a[c]; i = c; } if (n > 0) a[i] = v; return top; }
        long peek() { return n == 0 ? Long.MAX_VALUE : a[0]; }
    }

    private void touchF(int v) { if (nF == touchedF.length) touchedF = Arrays.copyOf(touchedF, nF * 2); touchedF[nF++] = v; }
    private void touchB(int v) { if (nB == touchedB.length) touchedB = Arrays.copyOf(touchedB, nB * 2); touchedB[nB++] = v; }
    private void reset() { for (int i = 0; i < nF; i++) distF[touchedF[i]] = INF; for (int i = 0; i < nB; i++) distB[touchedB[i]] = INF; nF = 0; nB = 0; }

    /** Up to k nearest distinct snapped edges, best first. Throws like snap() when no road is in range. */
    private List<Snap> snapK(double lat, double lon, int k) {
        int r0 = (int) Math.floor((lat * 1e6 - minLat) / cell), c0 = (int) Math.floor((lon * 1e6 - minLon) / cell);
        ArrayList<Snap> best = new ArrayList<Snap>();
        int foundRing = -1;
        for (int ring = 0; ring <= 8; ring++) {
            if (!best.isEmpty() && ring > foundRing + 3) break;
            for (int r = r0 - ring; r <= r0 + ring; r++) for (int c = c0 - ring; c <= c0 + ring; c++) {
                if (Math.max(Math.abs(r - r0), Math.abs(c - c0)) != ring) continue;
                if (r < 0 || r >= rows || c < 0 || c >= cols) continue;
                int cellId = r * cols + c;
                for (int i = cellOff.get(cellId); i < cellOff.get(cellId + 1); i++) {
                    int e = cellEdges.get(i);
                    boolean dup = false;
                    for (Snap b : best) if (b.edge == e) { dup = true; break; }
                    if (dup) continue;
                    Snap s = snapEdge(e, lat, lon);
                    if (best.size() < k) { if (best.isEmpty()) foundRing = ring; insertSorted(best, s); }
                    else if (s.dist < best.get(best.size() - 1).dist) { best.remove(best.size() - 1); insertSorted(best, s); }
                }
            }
        }
        if (best.isEmpty()) throw new RuntimeException("No road within 8 km of " + lat + "," + lon);
        return best;
    }

    private static void insertSorted(ArrayList<Snap> a, Snap s) {
        int i = a.size();
        while (i > 0 && a.get(i - 1).dist > s.dist) i--;
        a.add(i, s);
    }

    /** Routes between two coordinates. Throws if no route. */
    /** Speed limit of the edge under a position: [limit km/h, 1 when posted in OSM / 0 when it is a road-class default]. */
    public int[] limitAt(double lat, double lon) {
        Snap s = snap(lat, lon);
        if (s == null) return null;
        int lim = (eMeta(s.edge) >> 16) & 0x7f;
        if (lim <= 0) return null;
        return new int[]{lim, (eMeta(s.edge) >> 23) & 1};
    }

    private Snap lastS, lastT;

    /**
     * Routes between two coordinates. The nearest snapped road can be a small disconnected
     * island (mall or compound service roads), so when the search finds no connection the
     * next nearest start/destination roads are tried before giving up.
     */
    public synchronized Result route(double fLat, double fLon, double tLat, double tLon) {
        List<Snap> ss = snapK(fLat, fLon, 3), ts = snapK(tLat, tLon, 3);
        int[][] order = {{0, 0}, {0, 1}, {1, 0}, {0, 2}, {1, 1}, {2, 0}};
        RuntimeException lastFail = null;
        for (int[] o : order) {
            if (o[0] >= ss.size() || o[1] >= ts.size()) continue;
            Snap S = ss.get(o[0]), T = ts.get(o[1]);
            try {
                Result r = route(S, T);
                lastS = S; lastT = T;
                return r;
            } catch (RuntimeException e) {
                if (!"No route found".equals(e.getMessage())) throw e;
                lastFail = e;
            }
        }
        throw lastFail != null ? lastFail : new RuntimeException("No route found");
    }

    private Result route(Snap S, Snap T) {
        reset();
        Heap hf = new Heap(), hb = new Heap();
        int best = INF, meet = -1;
        int sA = eA(S.edge), sB = eB(S.edge), tA = eA(T.edge), tB = eB(T.edge);
        double sL = eLen(S.edge) / 10.0, tL = eLen(T.edge) / 10.0;
        // forward seeds
        int sOw = oneway(S.edge);
        if (sOw != 2) seedF(hf, sB, (int) seconds(sL - S.along, S.edge));
        if (sOw != 1) seedF(hf, sA, (int) seconds(S.along, S.edge));
        // backward seeds
        int tOw = oneway(T.edge);
        if (tOw != 2) seedB(hb, tA, (int) seconds(T.along, T.edge));
        if (tOw != 1) seedB(hb, tB, (int) seconds(tL - T.along, T.edge));
        for (int i = 0; i < nF; i++) { int v = touchedF[i]; if (distB[v] < INF && distF[v] + distB[v] < best) { best = distF[v] + distB[v]; meet = v; } }
        int direct = INF; boolean directFwd = true;
        if (S.edge == T.edge) {
            if (T.along >= S.along && sOw != 2) { direct = (int) seconds(T.along - S.along, S.edge); directFwd = true; }
            else if (T.along < S.along && sOw != 1) { direct = (int) seconds(S.along - T.along, S.edge); directFwd = false; }
        }
        while (hf.n > 0 || hb.n > 0) {
            long tf = hf.peek() >>> 32, tb = hb.peek() >>> 32;
            if (hf.n > 0 && hb.n > 0 && tf + tb >= best) break;
            if (hf.n == 0 && tb >= best) break;
            if (hb.n == 0 && tf >= best) break;
            boolean fwd = hf.n > 0 && (hb.n == 0 || tf <= tb);
            if (fwd) {
                long top = hf.pop(); int v = (int) (top & 0xffffffffL), c = (int) (top >>> 32);
                if (c > distF[v]) continue;
                for (int i = fOff.get(v); i < fOff.get(v + 1); i++) {
                    int code = adj.get(i), e = code >> 1;
                    int w = (code & 1) == 0 ? eB(e) : eA(e);
                    int nc = c + cost(e);
                    if (predF[v] != SEED && (predF[v] >> 1) == e) nc += UTURN_SEC;
                    if (resCount > 0 && predF[v] != SEED && forbidden(v, predF[v] >> 1, e)) continue;
                    if (nc < distF[w]) {
                        if (distF[w] == INF) touchF(w);
                        distF[w] = nc; predF[w] = code; hf.push(((long) nc << 32) | w);
                        if (distB[w] < INF && nc + distB[w] < best) { best = nc + distB[w]; meet = w; }
                    }
                }
            } else {
                long top = hb.pop(); int v = (int) (top & 0xffffffffL), c = (int) (top >>> 32);
                if (c > distB[v]) continue;
                for (int i = rOff.get(v); i < rOff.get(v + 1); i++) {
                    int code = radj.get(i), e = code >> 1;
                    int w = (code & 1) == 0 ? eA(e) : eB(e);   // node the edge comes from
                    int nc = c + cost(e);
                    if (predB[v] != SEED && (predB[v] >> 1) == e) nc += UTURN_SEC;
                    if (nc < distB[w]) {
                        if (distB[w] == INF) touchB(w);
                        distB[w] = nc; predB[w] = code; hb.push(((long) nc << 32) | w);
                        if (distF[w] < INF && nc + distF[w] < best) { best = nc + distF[w]; meet = w; }
                    }
                }
            }
        }
        List<Seg> segs = new ArrayList<Seg>();
        if (direct < INF && (meet < 0 || direct <= best)) {
            Seg s = partial(S.edge, directFwd, directFwd ? S.along : T.along, directFwd ? T.along : S.along, true);
            // geometry runs a->b; for backward travel reverse it
            if (!directFwd) reverse(s);
            segs.add(s);
        } else {
            if (meet < 0) throw new RuntimeException("No route found");
            // forward chain
            List<Integer> chain = new ArrayList<Integer>();
            int v = meet;
            while (predF[v] != SEED) { int code = predF[v]; chain.add(code); int e = code >> 1; v = (code & 1) == 0 ? eA(e) : eB(e); }
            // v = forward seed node
            int firstNode = v;
            java.util.Collections.reverse(chain);
            // start partial
            boolean startFwd = firstNode == sB && sOw != 2 && !(firstNode == sA && sOw != 1 && false);
            if (firstNode == sB && sOw != 2) segs.add(partial(S.edge, true, S.along, sL, false));
            else segs.add(reverseOf(partial(S.edge, false, 0, S.along, false)));
            for (int code : chain) segs.add(full(code));
            // backward chain from meet
            v = meet;
            while (predB[v] != SEED) { int code = predB[v]; segs.add(full(code)); int e = code >> 1; v = (code & 1) == 0 ? eB(e) : eA(e); }
            int lastNode = v;
            if (lastNode == tA && tOw != 2) segs.add(partial(T.edge, true, 0, T.along, false));
            else segs.add(reverseOf(partial(T.edge, false, T.along, tL, false)));
        }
        int[] pe = new int[segs.size()];
        for (int i = 0; i < pe.length; i++) pe[i] = segs.get(i).edge;
        lastEdges = pe;
        return build(segs);
    }

    /**
     * Best route plus, when a meaningfully different one exists, an alternative (index 0 is the best).
     * The alternative comes from re-routing with the chosen path penalised 1.7x; it is kept only
     * when it is at most 1.6x the distance and shares less than 70% of the main route's edges.
     */
    public synchronized Result[] routeWithAlt(double fLat, double fLon, double tLat, double tLon) {
        Result main = route(fLat, fLon, tLat, tLon);
        Result[] one = new Result[]{main};
        int[] e1 = lastEdges;
        if (e1.length < 3) return one;
        for (int e : e1) pen[e] = 170;
        try {
            Result alt = route(lastS, lastT);
            int[] e2 = lastEdges;
            if (alt.distance > main.distance * 1.6 || alt.distance < main.distance * 0.5) return one;
            java.util.HashSet<Integer> s2 = new java.util.HashSet<Integer>();
            for (int e : e2) s2.add(e);
            int common = 0;
            for (int e : e1) if (s2.contains(e)) common++;
            if (e1.length > 0 && common * 100 >= e1.length * 70) return one;
            return new Result[]{main, alt};
        } catch (RuntimeException x) {
            return one;
        } finally {
            for (int e : e1) pen[e] = 0;
        }
    }

    private void seedF(Heap h, int node, int c) { if (c < distF[node]) { if (distF[node] == INF) touchF(node); distF[node] = c; predF[node] = SEED; h.push(((long) c << 32) | node); } }
    private void seedB(Heap h, int node, int c) { if (c < distB[node]) { if (distB[node] == INF) touchB(node); distB[node] = c; predB[node] = SEED; h.push(((long) c << 32) | node); } }

    private void reverse(Seg s) {
        int n = s.la.length;
        double[] a = new double[n], b = new double[n];
        for (int i = 0; i < n; i++) { a[i] = s.la[n - 1 - i]; b[i] = s.lo[n - 1 - i]; }
        s.la = a; s.lo = b; s.fwd = !s.fwd;
    }
    private Seg reverseOf(Seg s) { reverse(s); return s; }

    private Seg full(int code) {
        int e = code >> 1; int n = eShCnt(e) + 2;
        double[] la = new double[n], lo = new double[n]; geom(e, la, lo);
        Seg s = new Seg(); s.la = la; s.lo = lo; s.edge = e; s.code = code; s.fwd = (code & 1) == 0;
        if (!s.fwd) reverse(s);
        s.len = eLen(e) / 10.0; s.sec = seconds(s.len, e); s.name = eName(e); s.rb = roundabout(e); s.cls = cls(e);
        return s;
    }

    /** Part of edge e between along distances [from,to] (meters from a), geometry in a->b order. */
    private Seg partial(int e, boolean fwd, double from, double to, boolean unused) {
        int n = eShCnt(e) + 2;
        double[] la = new double[n], lo = new double[n]; geom(e, la, lo);
        double geomLen = 0; double[] cum = new double[n];
        for (int i = 1; i < n; i++) { geomLen += d(la[i - 1], lo[i - 1], la[i], lo[i]); cum[i] = geomLen; }
        double L = eLen(e) / 10.0, k = geomLen < 1e-6 ? 0 : geomLen / L;
        double g0 = Math.max(0, Math.min(geomLen, from * k)), g1 = Math.max(0, Math.min(geomLen, to * k));
        List<double[]> pts = new ArrayList<double[]>();
        pts.add(at(la, lo, cum, g0));
        for (int i = 1; i < n - 1; i++) if (cum[i] > g0 + 0.01 && cum[i] < g1 - 0.01) pts.add(new double[]{la[i], lo[i]});
        pts.add(at(la, lo, cum, g1));
        Seg s = new Seg(); s.la = new double[pts.size()]; s.lo = new double[pts.size()];
        for (int i = 0; i < pts.size(); i++) { s.la[i] = pts.get(i)[0]; s.lo[i] = pts.get(i)[1]; }
        s.edge = e; s.fwd = fwd; s.len = Math.max(0, to - from); s.sec = seconds(s.len, e); s.name = eName(e); s.rb = roundabout(e); s.cls = cls(e);
        s.code = (e << 1) | (fwd ? 0 : 1);
        return s;
    }

    private static double[] at(double[] la, double[] lo, double[] cum, double g) {
        for (int i = 1; i < la.length; i++) if (g <= cum[i] + 1e-9) {
            double sl = cum[i] - cum[i - 1]; double t = sl < 1e-9 ? 0 : (g - cum[i - 1]) / sl;
            return new double[]{la[i - 1] + t * (la[i] - la[i - 1]), lo[i - 1] + t * (lo[i] - lo[i - 1])};
        }
        return new double[]{la[la.length - 1], lo[lo.length - 1]};
    }

    // ---- result with maneuvers
    private static double bearing(double la1, double lo1, double la2, double lo2) {
        double y = Math.sin(Math.toRadians(lo2 - lo1)) * Math.cos(Math.toRadians(la2));
        double x = Math.cos(Math.toRadians(la1)) * Math.sin(Math.toRadians(la2)) - Math.sin(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.cos(Math.toRadians(lo2 - lo1));
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }
    private static double norm(double a) { while (a > 180) a -= 360; while (a < -180) a += 360; return a; }
    private static String modOf(double delta) {
        double a = Math.abs(delta); String side = delta >= 0 ? "right" : "left";
        if (a < 20) return "straight"; if (a < 60) return "slight " + side; if (a < 135) return side; if (a < 165) return "sharp " + side; return "uturn";
    }

    /** bearing of the last ~25 m of a segment (heading into its end) */
    private static double endBearing(Seg s) {
        int n = s.la.length; double la = s.la[n - 1], lo = s.lo[n - 1]; double acc = 0;
        for (int i = n - 2; i >= 0; i--) { acc += d(s.la[i], s.lo[i], s.la[i + 1], s.lo[i + 1]); if (acc >= 20 || i == 0) return bearing(s.la[i], s.lo[i], la, lo); }
        return 0;
    }
    private static double startBearing(Seg s) {
        int n = s.la.length; double la = s.la[0], lo = s.lo[0]; double acc = 0;
        for (int i = 1; i < n; i++) { acc += d(s.la[i - 1], s.lo[i - 1], s.la[i], s.lo[i]); if (acc >= 20 || i == n - 1) return bearing(la, lo, s.la[i], s.lo[i]); }
        return 0;
    }

    /** number of drivable edges leaving the node at the end of segment s, excluding the segment's own edge */
    private int alternatives(Seg s) {
        int node = s.fwd ? eB(s.edge) : eA(s.edge); int c = 0;
        for (int i = fOff.get(node); i < fOff.get(node + 1); i++) if ((adj.get(i) >> 1) != s.edge) c++;
        return c;
    }
    private int nonRbExits(Seg s) {
        int node = s.fwd ? eB(s.edge) : eA(s.edge); int c = 0;
        for (int i = fOff.get(node); i < fOff.get(node + 1); i++) { int e = adj.get(i) >> 1; if (e != s.edge && !roundabout(e)) c++; }
        return c;
    }

    private Result build(List<Seg> in) {
        // drop zero-length segments
        List<Seg> segs = new ArrayList<Seg>();
        for (Seg s : in) { if (s.la.length >= 2 && (s.len > 0.05 || in.size() == 1)) segs.add(s); }
        if (segs.isEmpty()) segs.add(in.get(0));
        List<double[]> pts = new ArrayList<double[]>();
        int[] startIdx = new int[segs.size()];
        for (int i = 0; i < segs.size(); i++) {
            Seg s = segs.get(i); startIdx[i] = Math.max(0, pts.size() - (pts.isEmpty() ? 0 : 1));
            for (int j = 0; j < s.la.length; j++) {
                if (j == 0 && !pts.isEmpty()) continue;
                pts.add(new double[]{s.la[j], s.lo[j]});
            }
        }
        int P = pts.size();
        Result r = new Result(); r.lat = new double[P]; r.lon = new double[P]; r.cum = new double[P];
        for (int i = 0; i < P; i++) { r.lat[i] = pts.get(i)[0]; r.lon[i] = pts.get(i)[1]; if (i > 0) r.cum[i] = r.cum[i - 1] + d(r.lat[i - 1], r.lon[i - 1], r.lat[i], r.lon[i]); }
        r.distance = r.cum[P - 1];
        double totalSec = 0; for (Seg s : segs) totalSec += s.sec; r.duration = totalSec + Math.max(0, segs.size() - 1) * JUNCTION_SEC;
        // maneuvers
        List<int[]> st = new ArrayList<int[]>(); // [ptsIdx, exit, segIdx, kind]
        List<String> types = new ArrayList<String>(), mods = new ArrayList<String>();
        types.add("depart"); mods.add(""); st.add(new int[]{0, 0, 0});
        int i = 1;
        while (i < segs.size()) {
            Seg prev = segs.get(i - 1), cur = segs.get(i);
            double delta = norm(startBearing(cur) - endBearing(prev));
            int alt = alternatives(prev);
            if (cur.rb && !prev.rb) {
                int k = i; int exits = 0;
                while (k + 1 < segs.size() && segs.get(k).rb) { if (segs.get(k + 1).rb && nonRbExits(segs.get(k)) > 0) exits++; k++; if (!segs.get(k).rb) break; }
                // k = first non-rb segment after roundabout (or last)
                Seg out = segs.get(Math.min(k, segs.size() - 1));
                if (!out.rb) {
                    // exits passed: intermediate nodes with a non-roundabout exit
                    int cnt = 0;
                    for (int j = i; j < k - 1; j++) if (nonRbExits(segs.get(j)) > 0) cnt++;
                    double dd = norm(startBearing(out) - endBearing(prev));
                    types.add("roundabout"); mods.add(modOf(dd)); st.add(new int[]{startIdx[i], cnt + 1, i});
                    i = k + 1; continue;
                }
                i = k + 1; continue;
            }
            boolean nameChange = prev.name != cur.name && cur.name > 0 && prev.name > 0 && !name(prev.name, false).equals(name(cur.name, false));
            boolean ramp = cur.cls >= 9 && prev.cls < 9 && alt >= 1;
            if (ramp) { types.add(prev.cls <= 1 ? "off ramp" : "on ramp"); mods.add(delta >= 0 ? "right" : "left"); st.add(new int[]{startIdx[i], 0, i}); }
            else if (Math.abs(delta) >= 35) { types.add(alt == 0 ? "end of road" : "turn"); mods.add(modOf(delta)); st.add(new int[]{startIdx[i], 0, i}); }
            else if (nameChange && alt >= 1) { types.add("new name"); mods.add("straight"); st.add(new int[]{startIdx[i], 0, i}); }
            i++;
        }
        types.add("arrive"); mods.add(""); st.add(new int[]{P - 1, 0, segs.size() - 1});
        int M = st.size();
        r.type = types.toArray(new String[0]); r.mod = mods.toArray(new String[0]);
        r.exit = new int[M]; r.nameLocal = new String[M]; r.nameEn = new String[M];
        r.sDist = new double[M]; r.sDur = new double[M]; r.sAlong = new double[M]; r.sLat = new double[M]; r.sLon = new double[M];
        // per-segment cumulative time at start index for durations
        double[] segSecStart = new double[segs.size() + 1];
        for (int s = 0; s < segs.size(); s++) segSecStart[s + 1] = segSecStart[s] + segs.get(s).sec;
        for (int m = 0; m < M; m++) {
            int[] x = st.get(m);
            r.exit[m] = x[1]; r.sAlong[m] = r.cum[x[0]]; r.sLat[m] = r.lat[x[0]]; r.sLon[m] = r.lon[x[0]];
            Seg sg = segs.get(Math.min(x[2], segs.size() - 1));
            if (r.type[m].equals("arrive")) { r.nameLocal[m] = ""; r.nameEn[m] = ""; }
            else { r.nameLocal[m] = name(sg.name, false); r.nameEn[m] = name(sg.name, true); }
        }
        // arrival side: look at the bearing change into the last partial segment's end (left/right of road is unknown): keep straight
        for (int m = 0; m < M; m++) {
            double end = m + 1 < M ? r.sAlong[m + 1] : r.distance;
            r.sDist[m] = end - r.sAlong[m];
            int a = st.get(m)[2], b = m + 1 < M ? st.get(m + 1)[2] : segs.size();
            r.sDur[m] = Math.max(0, segSecStart[Math.min(b, segs.size())] - segSecStart[a]);
        }
        return r;
    }
}
