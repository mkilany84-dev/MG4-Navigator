package com.mkilany.mg4nav

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Offline place and street search over the *.msearch file built from the OSM extract.
 * The file holds one sorted record per name (Arabic and English), so a prefix search is a
 * binary search over the mapped bytes: no internet, no database, a few milliseconds.
 */
/**
 * 1.45: one place can be mapped twice in OSM, 30-60 m apart, and two copies then land in two different
 * integer grid buckets, so the old name+rounded-coordinate key let both through. Same name within
 * 150 m counts as one place: the first one kept wins.
 */
private class Dupes(private val cellDeg: Double = 0.002, private val nearKm: Double = 0.15) {
    private val cells = HashMap<String, ArrayList<Pt>>()
    fun add(name: String, pt: Pt): Boolean {
        val ci = Math.floor(pt.lat / cellDeg).toInt()
        val cj = Math.floor(pt.lon / cellDeg).toInt()
        for (a in -1..1) for (b in -1..1) {
            val l = cells[name + "|" + (ci + a) + "|" + (cj + b)] ?: continue
            for (o in l) if (Geo.dist(o, pt) < nearKm) return false
        }
        cells.getOrPut(name + "|" + ci + "|" + cj) { ArrayList() }.add(pt)
        return true
    }
}

class SearchIndex(private val f: File) {
    /** [type] packs rank (low byte) and POI subtype (next byte, files built before Dec 2 have none). */
    data class Hit(val name: String, val type: Int, val pt: Pt, val distKm: Double) {
        val rank: Int get() = type and 0xff
        val subtype: Int get() = type ushr 8
    }

    private val raf = RandomAccessFile(f, "r")
    private val ch = raf.channel
    /** 1.38: plain positional reads with a small page cache instead of a memory map. A pulled USB drive then
     *  throws an ordinary IOException (caught by the callers) instead of killing the app with a bus error. */
    private val pages = object : LinkedHashMap<Long, ByteArray>(256, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>?): Boolean = size > 768
    }
    private val fileLen = ch.size()
    private fun page(n: Long): ByteArray {
        synchronized(pages) { pages[n]?.let { return it } }
        val buf = ByteArray(4096)
        val bb = ByteBuffer.wrap(buf)
        var pos = n * 4096L
        while (bb.hasRemaining()) { val r = ch.read(bb, pos); if (r <= 0) break; pos += r }
        synchronized(pages) { pages[n] = buf }
        return buf
    }
    private fun gb(p: Int): Int = page(p.toLong() ushr 12)[p and 4095].toInt() and 0xff
    private fun gi(p: Int): Int = gb(p) or (gb(p + 1) shl 8) or (gb(p + 2) shl 16) or (gb(p + 3) shl 24)
    private val count: Int
    private val keysOff: Int
    private val namesOff: Int
    private val keysLen: Int

    init {
        require(gi(0) == 0x53454152) { "not a search file" }
        count = gi(8)
        keysLen = gi(12)
        keysOff = 32 + count * 28
        namesOff = keysOff + keysLen
    }

    val size: Int get() = count

    private fun rec(i: Int) = 32 + i * 28
    private fun keyOff(i: Int) = keysOff + gi(rec(i))
    private fun keyLen(i: Int) = gi(rec(i) + 4)

    /** Compares the stored key at [i] with the query bytes, byte by byte, no allocation. */
    private fun cmp(i: Int, q: ByteArray): Int {
        val off = keyOff(i)
        val len = keyLen(i)
        val n = if (len < q.size) len else q.size
        for (j in 0 until n) {
            val a = gb(off + j)
            val b = q[j].toInt() and 0xff
            if (a != b) return a - b
        }
        return len - q.size
    }

    private fun hasPrefix(i: Int, q: ByteArray): Boolean {
        if (keyLen(i) < q.size) return false
        val off = keyOff(i)
        for (j in q.indices) if (gb(off + j) != (q[j].toInt() and 0xff)) return false
        return true
    }

    private fun readName(i: Int): String {
        val r = rec(i)
        val off = namesOff + gi(r + 8)
        val len = gi(r + 12)
        if (len <= 0 || len > 400) return ""
        val b = ByteArray(len)
        for (j in 0 until len) b[j] = gb(off + j).toByte()
        return String(b, Charsets.UTF_8)
    }

    /** Prefix search, ranked by how close the place is to [near]. */
    fun search(query: String, near: Pt?, limit: Int = 8): List<Hit> {
        val q = norm(query)
        if (q.length < 2) return emptyList()
        val qb = q.toByteArray(Charsets.UTF_8)
        var lo = 0; var hi = count
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (cmp(mid, qb) < 0) lo = mid + 1 else hi = mid }
        val out = ArrayList<Hit>()
        val dup = Dupes()
        var i = lo
        var scanned = 0
        while (i < count && scanned < 4000 && hasPrefix(i, qb)) {
            val r = rec(i)
            val type = gi(r + 16)
            val lat = gi(r + 20) / 1e6
            val lon = gi(r + 24) / 1e6
            val nm = readName(i)
            if (nm.isNotEmpty() && dup.add(norm(nm), Pt(lat, lon))) {
                val d = if (near != null) Geo.dist(near, Pt(lat, lon)) / 1000.0 else 0.0
                out.add(Hit(nm, type, Pt(lat, lon), d))
            }
            i++; scanned++
        }
        return order(out, query).take(limit)
    }

    /** Copy [len] bytes at [filePos] into [dst]: the page cache in bulk, for the linear scan below. */
    private fun readBlock(dst: ByteArray, dstOff: Int, filePos: Long, len: Int) {
        var p = filePos; var d = dstOff; var left = len
        while (left > 0) {
            val inPage = (p and 4095L).toInt()
            val b = page(p ushr 12)
            val n = minOf(left, 4096 - inPage)
            System.arraycopy(b, inPage, dst, d, n)
            p += n; d += n; left -= n
        }
    }

    /** Index of the record whose key starts at [keyBlockOffset], or -1. Keys are sorted and contiguous. */
    private fun indexAt(keyBlockOffset: Int): Int {
        var lo = 0; var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val off = gi(rec(mid))
            when {
                off == keyBlockOffset -> return mid
                off < keyBlockOffset -> lo = mid + 1
                else -> hi = mid - 1
            }
        }
        return if (hi >= 0) hi else -1
    }

    private fun keyHas(i: Int, q: ByteArray): Boolean {
        val len = keyLen(i)
        if (len < q.size) return false
        val off = keyOff(i)
        var p = 0
        val first = q[0].toInt() and 0xff
        while (p <= len - q.size) {
            if ((gb(off + p).toInt() and 0xff) == first) {
                var j = 1
                while (j < q.size && (gb(off + p + j).toInt() and 0xff) == (q[j].toInt() and 0xff)) j++
                if (j == q.size) return true
            }
            p++
        }
        return false
    }

    /**
     * 1.42: names that CONTAIN the query rather than start with it. The file is sorted by key, so a prefix search cannot
     * find "مركز البستان التجاري" from "البستان"; this walks the key block once, in 64 KB chunks, for the longest token
     * and then checks the other tokens on the few keys that matched. Bounded work: one pass, early stop at [maxHits].
     */
    fun searchContains(query: String, near: Pt?, limit: Int = 8, maxHits: Int = 400): List<Hit> {
        val q = norm(query)
        val toks = q.split(' ').filter { it.length >= 2 }
        if (toks.isEmpty() || keysLen <= 0) return emptyList()
        // 1.43: the category word is a hint, not a requirement. Only the real name words must appear in the key.
        val nameToks = toks.filter { !CATEGORY_SUBTYPE.containsKey(it) }
        if (nameToks.isEmpty()) return emptyList()
        val longest = nameToks.maxByOrNull { it.length }!!
        val needle = longest.toByteArray(Charsets.UTF_8)
        val others = nameToks.filter { it != longest }.map { it.toByteArray(Charsets.UTF_8) }
        if (needle.size < 2) return emptyList()

        val out = ArrayList<Hit>()
        val seen = HashSet<Int>()
        val chunk = 1 shl 16
        val buf = ByteArray(chunk + needle.size)
        var pos = 0
        while (pos < keysLen && out.size < maxHits) {
            val n = minOf(chunk + needle.size - 1, keysLen - pos)
            if (n <= 0) break
            readBlock(buf, 0, keysOff.toLong() + pos, n)
            var i = 0
            val last = n - needle.size
            while (i <= last) {
                if ((buf[i].toInt() and 0xff) == (needle[0].toInt() and 0xff)) {
                    var j = 1
                    while (j < needle.size && buf[i + j] == needle[j]) j++
                    if (j == needle.size) {
                        val key = indexAt(pos + i)
                        if (key >= 0 && seen.add(key) && others.all { keyHas(key, it) }) {
                            val r = rec(key)
                            val type = gi(r + 16)
                            val lat = gi(r + 20) / 1e6
                            val lon = gi(r + 24) / 1e6
                            val nm = readName(key)
                            if (nm.isNotEmpty()) {
                                val d = if (near != null) Geo.dist(near, Pt(lat, lon)) / 1000.0 else 0.0
                                out.add(Hit(nm, type, Pt(lat, lon), d))
                                if (out.size >= maxHits) break
                            }
                        }
                    }
                }
                i++
            }
            pos += chunk
        }
        return order(out, query).take(limit)
    }

    fun close() { try { raf.close() } catch (_: Throwable) {} }

    companion object {
        /** 1.43: a leading category word names a KIND of place. It must never disqualify a name that does not repeat it
         *  ("مول البستان" vs the OSM name "مركز البستان التجاري"), and it should lift that kind to the top. */
        private val CATEGORY_SUBTYPE = mapOf(
            "\u0645\u0648\u0644" to 13, "\u0635\u064A\u062F\u0644\u064A\u0647" to 1, "\u0628\u0646\u0632\u064A\u0646" to 4,
            "\u0645\u0637\u0639\u0645" to 5, "\u0643\u0627\u0641\u064A\u0647" to 6, "\u0641\u0646\u062F\u0642" to 14,
            "\u0645\u0633\u062C\u062F" to 11, "\u0645\u0633\u062A\u0634\u0641\u064A" to 2, "\u0628\u0646\u0643" to 8,
            "\u0645\u062F\u0631\u0633\u0647" to 9, "\u062C\u064A\u0645" to 20, "\u062D\u062F\u064A\u0642\u0647" to 21
        )

        /**
         * 1.44 ranking: a name that IS the query first, then a name that starts with it, then the rest; within each, the
         * kind the query named (if any), then distance. When the query named a kind and the list holds places of that
         * kind, the street and area noise (subtype 0) is dropped, unless that would leave too little to choose from.
         */
        fun order(hits: List<Hit>, q: String): List<Hit> {
            val toks = norm(q).split(' ').filter { it.isNotEmpty() }
            val want = toks.firstNotNullOfOrNull { CATEGORY_SUBTYPE[it] } ?: 0
            val qn = norm(q)
            var list = hits
            if (want != 0 && list.any { it.subtype == want }) {
                val filtered = list.filter { it.subtype != 0 }
                if (filtered.size >= 3) list = filtered
            }
            val scored = list.map {
                val n = norm(it.name)
                val cls = if (n == qn) 0 else if (n.startsWith(qn)) 1 else 2
                Triple(cls, if (want != 0 && it.subtype == want) 0 else 1, it.rank * 0.6 + it.distKm) to it
            }
            return scored.sortedWith(compareBy({ it.first.first }, { it.first.second }, { it.first.third })).map { it.second }
        }

        /** Same normalisation as the builder: no diacritics, alef/ya/ta-marbuta unified, lower case. */
        fun norm(q: String): String {
            val sb = StringBuilder(q.length)
            for (c0 in q) {
                var c = c0
                if (c in '\u064B'..'\u065F' || c == '\u0670' || c == '\u0640') continue
                if (c == '\u0623' || c == '\u0625' || c == '\u0622') c = '\u0627'
                else if (c == '\u0649') c = '\u064A'
                else if (c == '\u0629') c = '\u0647'
                else if (c == '\u0624') c = '\u0648'
                else if (c == '\u0626') c = '\u064A'
                if (c.isWhitespace()) { if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' '); continue }
                sb.append(c.lowercaseChar())
            }
            return sb.toString().trim()
        }
    }
}

/** Subtype codes written by the builder (see Builder.poiSubtype), with display labels. */
object PoiKind {
    private val LABELS = mapOf(
        1 to ("Pharmacy" to "صيدلية"), 2 to ("Hospital" to "مستشفى"), 3 to ("Clinic" to "عيادة"),
        4 to ("Petrol station" to "بنزين"), 5 to ("Restaurant" to "مطعم"), 6 to ("Cafe" to "كافيه"),
        7 to ("Fast food" to "أكل سريع"), 8 to ("Bank / ATM" to "بنك / ATM"), 9 to ("School" to "مدرسة"),
        10 to ("University" to "جامعة"), 11 to ("Place of worship" to "مكان عبادة"), 12 to ("Supermarket" to "سوبر ماركت"),
        13 to ("Mall" to "مول"), 14 to ("Hotel" to "فندق"), 15 to ("Parking" to "جراج"),
        16 to ("Police" to "شرطة"), 17 to ("Charging station" to "شاحن كهرباء"), 18 to ("Bakery" to "مخبز"),
        19 to ("Car service" to "مركز خدمة عربيات"), 20 to ("Gym" to "جيم"), 21 to ("Park" to "حديقة"),
        22 to ("Cinema" to "سينما"), 23 to ("Library" to "مكتبة"), 24 to ("Post office" to "بريد"),
        25 to ("Dentist" to "دكتور أسنان"), 26 to ("Vet" to "بيطري"), 27 to ("Kindergarten" to "حضانة"),
        28 to ("Bar" to "بار"), 29 to ("Butcher" to "جزارة"), 30 to ("Clothes" to "هدوم"),
        31 to ("Electronics" to "إلكترونيات"), 32 to ("Hardware" to "عدد ومواد بناء"), 33 to ("Jewellery" to "دهب ومجوهرات"),
        34 to ("Bookshop" to "مكتبة كتب"), 35 to ("Laundry" to "مغسلة"), 36 to ("Barber / beauty" to "حلاق / كوافير"),
        37 to ("Optician" to "نظارات"))
    fun label(code: Int, ar: Boolean): String {
        val l = LABELS[code] ?: return ""
        return if (ar) l.second else l.first
    }
}

/** Holds the one open index, found next to the map and routing files. */
object OfflineSearch {
    @Volatile var index: SearchIndex? = null
    @Volatile var file: File? = null
    @Volatile var info: String = "No search index (*.msearch) found"

    @Synchronized fun start(ctx: Context): Boolean {
        if (index != null) return true
        return try {
            val found = ArrayList<File>()
            for (d in OfflineMap.dirs(ctx)) {
                val subs = ArrayList<File>()
                try { d.listFiles()?.forEach { if (it.isDirectory) subs.add(it) else if (it.isFile && it.name.endsWith(".msearch", true) && it.length() > 100_000) found.add(it) } } catch (_: Throwable) {}
                for (sd in subs) try { sd.listFiles()?.forEach { if (it.isFile && it.name.endsWith(".msearch", true) && it.length() > 100_000) found.add(it) } } catch (_: Throwable) {}
            }
            val f = OfflineMap.pick(ctx, found)
            if (f == null) { info = "No *.msearch file found. Put egypt.msearch next to egypt.mbtiles."; return false }
            val ix = SearchIndex(f)
            index = ix; file = f
            info = "Offline search: ${f.absolutePath} (${f.length() / 1_000_000} MB, ${ix.size} names)"
            true
        } catch (e: Throwable) { info = "Offline search failed to open: ${e.javaClass.simpleName} ${e.message}"; false }
    }

    /** Local search first, with the Arabic article tried both ways ("معادي" and "المعادي"). */
    fun search(q: String, near: Pt?, limit: Int = 8): List<SearchIndex.Hit> {
        val ix = index ?: return emptyList()
        val seen = Dupes()
        val out = ArrayList<SearchIndex.Hit>()
        for (v in variants(q)) {
            for (h in ix.search(v, near, limit)) {
                if (seen.add(SearchIndex.norm(h.name), h.pt)) out.add(h)
            }
            if (out.size >= limit) break
        }
        // 1.42: nothing STARTED with the query. Look for names that CONTAIN it, so "\u0645\u0648\u0644 \u0627\u0644\u0628\u0633\u062A\u0627\u0646"
        // still finds "\u0645\u0631\u0643\u0632 \u0627\u0644\u0628\u0633\u062A\u0627\u0646 \u0627\u0644\u062A\u062C\u0627\u0631\u064A". One bounded pass over the key block.
        if (out.size < limit && SearchIndex.norm(q).length >= 4) {
            // Two variants at most, and only for a query of 4+ letters: one pass over the key block is cheap on a
            // laptop and not free on the unit's CPU, so the scan never multiplies. It runs whenever the prefix search
            // could not fill the list, because a couple of prefix hits used to be enough to hide the real place.
            for (v in variants(q).take(2)) {
                for (h in ix.searchContains(v, near, limit)) {
                    if (seen.add(SearchIndex.norm(h.name), h.pt)) out.add(h)
                }
                if (out.size >= limit) break
            }
        }
        return SearchIndex.order(out, q).take(limit)
    }

    /** Leading words that name a kind of place, not the place itself (same list as Net). */
    private val CATEGORY_WORDS = setOf(
        "\u0645\u0648\u0644", "\u0645\u0631\u0643\u0632", "\u0635\u064A\u062F\u0644\u064A\u0647",
        "\u0628\u0646\u0632\u064A\u0646", "\u0645\u0637\u0639\u0645", "\u0643\u0627\u0641\u064A\u0647",
        "\u0641\u0646\u062F\u0642", "\u0645\u0633\u062C\u062F", "\u0645\u062F\u0631\u0633\u0647",
        "\u0628\u0646\u0643", "\u062C\u064A\u0645", "\u0645\u0633\u062A\u0634\u0641\u064A"
    )

    private fun variants(q0: String): List<String> {
        val q = q0.trim()
        val out = LinkedHashSet<String>()
        out.add(q)
        if (q.any { it in '\u0600'..'\u06FF' }) {
            val w = q.split(' ').filter { it.isNotEmpty() }
            if (w.isNotEmpty()) {
                if (w[0].startsWith("\u0627\u0644") && w[0].length > 3) out.add(w[0].substring(2) + " " + w.drop(1).joinToString(" "))
                else if (w[0].length >= 2) out.add("\u0627\u0644" + w.joinToString(" "))
                if (w.size >= 2 && CATEGORY_WORDS.contains(w[0])) {
                    val rest = w.drop(1).joinToString(" ").trim()
                    if (rest.length >= 3) out.add(rest)
                }
            }
        }
        return out.toList().take(5)
    }
}
