package com.mkilany.mg4nav

import android.content.Context
import android.os.StatFs
import java.io.File

/**
 * "Copy data to the car": copies ONLY the three map data files (*.mbtiles, *.msearch, *.mroute) that sit directly inside a folder
 * named exactly MG4Nav on a USB drive. Nothing else on the drive is listed, read or copied (no other folder, no other file, no subfolder).
 */
object DataCopy {
    private val EXT = listOf(".mbtiles", ".msearch", ".mroute")
    data class Item(val src: File, val size: Long, val skip: Boolean)
    data class Plan(val srcDir: File?, val items: List<Item>, val need: Long, val free: Long, val dest: File, val text: String, val ok: Boolean)

    fun dest(ctx: Context): File = ctx.getExternalFilesDir(null) ?: ctx.filesDir

    private fun volumes(): List<File> {
        val out = ArrayList<File>()
        fun kids(p: String) { try { File(p).listFiles()?.forEach { if (it.isDirectory && it.name != "self" && it.name != "emulated") out.add(it) } } catch (_: Throwable) {} }
        kids("/storage"); kids("/mnt/media_rw"); kids("/mnt/usb_storage")
        val deeper = ArrayList<File>()
        for (v in out.toList()) try { v.listFiles()?.forEach { if (it.isDirectory && it.name != "MG4Nav" && !it.name.equals("MG4Nav", true)) deeper.add(it) } } catch (_: Throwable) {}
        return out + deeper.take(30)
    }

    fun findSource(): File? {
        for (v in volumes()) {
            try {
                if (v.name.equals("MG4Nav", true) && v.isDirectory) return v
                v.listFiles()?.forEach { if (it.isDirectory && it.name.equals("MG4Nav", true)) return it }
            } catch (_: Throwable) {}
        }
        return null
    }

    fun plan(ctx: Context): Plan {
        val dest = dest(ctx)
        val free = try { StatFs(dest.path).availableBytes } catch (_: Throwable) { -1L }
        val srcDir = findSource()
        if (srcDir == null) return Plan(null, emptyList(), 0, free, dest, "No folder named MG4Nav found on a USB drive. Plug in the drive that has the MG4Nav folder.", false)
        val items = ArrayList<Item>()
        try {
            srcDir.listFiles()?.sortedBy { it.name }?.forEach { f ->
                if (f.isFile && EXT.any { f.name.endsWith(it, true) } && f.length() > 0) {
                    val d = File(dest, f.name)
                    items.add(Item(f, f.length(), d.exists() && d.length() == f.length()))
                }
            }
        } catch (_: Throwable) {}
        if (items.isEmpty()) return Plan(srcDir, items, 0, free, dest, "Found " + srcDir.absolutePath + " but no .mbtiles / .msearch / .mroute files directly inside it.", false)
        val need = items.filter { !it.skip }.sumOf { it.size }
        val sb = StringBuilder("From: ").append(srcDir.absolutePath).append("\nTo: ").append(dest.absolutePath).append("\n\nFiles (only these, nothing else is touched):")
        for (i in items) sb.append("\n ").append(i.src.name).append("  ").append(mb(i.size)).append(if (i.skip) "  (already copied)" else "")
        sb.append("\n\nTo copy: ").append(mb(need)).append("\nFree space on the car: ").append(if (free < 0) "unknown" else mb(free))
        val margin = 300L shl 20
        val ok = need == 0L || (free >= 0 && free >= need + margin)
        if (need == 0L) sb.append("\n\nEverything is already copied.")
        else if (!ok) sb.append("\n\nNOT ENOUGH SPACE (need ").append(mb(need + margin)).append(" including a 300 MB safety margin).")
        return Plan(srcDir, items, need, free, dest, sb.toString(), ok && need > 0)
    }

    private fun mb(b: Long) = if (b >= 1_000_000_000L) String.format(java.util.Locale.US, "%.2f GB", b / 1e9) else (b / 1_000_000).toString() + " MB"

    /** Copies the planned files. Returns a result text. Writes <name>.part and renames at the end, so a partial file is never used. */
    fun copy(plan: Plan, progress: (String) -> Unit): String {
        val total = plan.items.filter { !it.skip }.sumOf { it.size }.coerceAtLeast(1)
        var done = 0L; var lastP = 0L
        try {
            plan.dest.mkdirs()
            for (it in plan.items) {
                if (it.skip) continue
                val dst = File(plan.dest, it.src.name)
                val part = File(plan.dest, it.src.name + ".part")
                try {
                    it.src.inputStream().use { ins -> part.outputStream().use { o ->
                        val buf = ByteArray(1 shl 20)
                        while (true) {
                            val r = ins.read(buf); if (r < 0) break
                            o.write(buf, 0, r); done += r
                            val now = System.currentTimeMillis()
                            if (now - lastP > 1000) { lastP = now; progress(it.src.name + ": " + mb(done) + " of " + mb(total) + " (" + (done * 100 / total) + "%)") }
                        }
                        o.flush(); try { o.fd.sync() } catch (_: Throwable) {}
                    } }
                    if (part.length() != it.size) { part.delete(); return "FAILED: " + it.src.name + " was copied incompletely (" + part.length() + " of " + it.size + " bytes). The drive may have been removed."}
                    if (dst.exists()) dst.delete()
                    if (!part.renameTo(dst)) return "FAILED: could not finish " + it.src.name
                } catch (e: Throwable) { try { part.delete() } catch (_: Throwable) {}; return "FAILED copying " + it.src.name + ": " + e.javaClass.simpleName + " " + (e.message ?: "") }
            }
        } catch (e: Throwable) { return "FAILED: " + e.javaClass.simpleName + " " + (e.message ?: "") }
        return "DONE: " + mb(done) + " copied to " + plan.dest.absolutePath
    }
}
