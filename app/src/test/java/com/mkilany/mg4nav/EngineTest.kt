package com.mkilany.mg4nav

import org.junit.Assert.*
import org.junit.Test

class EngineTest {
    // Tahrir Square -> Giza Pyramids area (live OSRM call; skipped silently if offline)
    @Test fun liveRouteAndGuidance() {
        val r = try { Net.route(Pt(30.0444, 31.2357), Pt(29.9753, 31.1376)) { println("LOG $it") } } catch (e: Exception) { println("SKIP ${e.message}"); return }
        println("route ${r.distance.toInt()} m, ${r.duration.toInt()} s, ${r.steps.size} steps, ${r.pts.size} pts")
        r.steps.forEach { println("  ${it.type}/${it.modifier} exit=${it.exit} '${it.name}' at ${it.startAlong.toInt()} icon=${Texts.icon(it)} :: ${Texts.instruction(it, false)} | ${Texts.instruction(it, true)}") }
        assertTrue(r.distance > 5000)
        val g = Guidance(r); val sim = Simulator(r, 14.0)
        var lastStep = -1; var n = 0; var maxCross = 0.0; var arrived = false
        while (n++ < 5000) {
            val (p, _, done) = sim.step(1.0)
            val pr = g.update(p.lat, p.lon)
            maxCross = maxOf(maxCross, pr.cross)
            if (pr.stepIdx != lastStep) { lastStep = pr.stepIdx; println("step $lastStep next=${pr.next?.type}/${pr.next?.modifier} in ${pr.distToNext.toInt()} m, rem ${pr.remaining.toInt()}") }
            assertFalse(pr.offRoute)
            if (pr.arrived) { arrived = true; break }
            if (done) break
        }
        println("maxCross=$maxCross arrived=$arrived ticks=$n")
        assertTrue(arrived)
        // off-route detection
        val g2 = Guidance(r); var off = false
        repeat(4) { off = g2.update(r.pts[10].lat + 0.003, r.pts[10].lon).offRoute }
        assertTrue(off)
    }
}
