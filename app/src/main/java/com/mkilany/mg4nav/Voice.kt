package com.mkilany.mg4nav

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Item 26: voice output with a diagnostic trail. Never throws. Every step leaves a line in [report] so a silent unit can be explained.
 * Audio: speech on the navigation usage with a may-duck focus request; if no start callback arrives, the next usage is tried.
 */
class Voice(private val ctx: Context, private val ui: Handler, private val prefs: SharedPreferences, private val status: (String) -> Unit) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = null
    private var ready = false
    private var initInFlight = false
    private var initStatus = "not started"
    private var engineTried = ""
    private var lastInitAt = 0L
    private var enginesTried = 0
    private var focusReq: AudioFocusRequest? = null
    private var focusRes = "none yet"
    private var speakRes = "none yet"
    private var started = false
    private var locked = false
    private val log = ArrayList<String>()
    private val usages = intArrayOf(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY, AudioAttributes.USAGE_MEDIA)
    private val usageNames = arrayOf("NAVIGATION_GUIDANCE", "ACCESSIBILITY", "MEDIA")
    private var usageIdx = prefs.getInt("voice.usage", 0).coerceIn(0, 2)
    private var pending: Triple<String, Boolean, (() -> Unit)?>? = null

    var muted: Boolean
        get() = prefs.getBoolean("voice.muted", false)
        set(v) { prefs.edit().putBoolean("voice.muted", v).apply() }

    @Synchronized private fun note(s: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(java.util.Date())
        log.add("$t $s"); while (log.size > 30) log.removeAt(0)
    }

    private fun engines(): List<String> = try {
        ctx.packageManager.queryIntentServices(Intent("android.intent.action.TTS_SERVICE"), 0).map { it.serviceInfo.packageName }
    } catch (_: Throwable) { emptyList() }

    /** Start (or restart) the engine. [pkg] null = system default. */
    private fun init(pkg: String?) {
        if (initInFlight) return
        initInFlight = true; ready = false; lastInitAt = System.currentTimeMillis()
        engineTried = pkg ?: "default"
        initStatus = "starting " + engineTried
        note("TTS init " + engineTried)
        try { tts?.shutdown() } catch (_: Throwable) {}
        try {
            val listener = TextToSpeech.OnInitListener { st ->
                ui.post {
                    initInFlight = false
                    if (st == TextToSpeech.SUCCESS) {
                        ready = true; initStatus = "OK (" + engineTried + ")"; note("TTS init OK")
                        try { tts?.setOnUtteranceProgressListener(progress) } catch (_: Throwable) {}
                        val p = pending; pending = null
                        if (p != null) say(p.first, p.second, p.third)
                    } else {
                        initStatus = "ERROR status=$st (" + engineTried + ")"; note("TTS init failed " + st)
                        // try the next installed engine once each
                        val list = engines()
                        if (enginesTried < list.size) { val nxt = list[enginesTried]; enginesTried++; init(nxt) }
                        else { pending = null; status("Voice not available: " + initStatus) }
                    }
                }
            }
            tts = if (pkg == null) TextToSpeech(ctx, listener) else TextToSpeech(ctx, listener, pkg)
        } catch (e: Throwable) { initInFlight = false; initStatus = "exception " + e.javaClass.simpleName; note(initStatus) }
    }

    fun ensure(cb: (TextToSpeech) -> Unit) {
        val e = tts
        if (e != null && ready) { cb(e); return }
        if (!initInFlight && System.currentTimeMillis() - lastInitAt > 15000) { enginesTried = 0; init(null) }
    }

    fun languageCode(l: Locale): String = try { val r = tts?.isLanguageAvailable(l); when (r) { null -> "n/a"; TextToSpeech.LANG_AVAILABLE, TextToSpeech.LANG_COUNTRY_AVAILABLE, TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE -> "yes($r)"; else -> "NO($r)" } } catch (_: Throwable) { "err" }

    fun arabicAvailable(): Boolean? = try { val r = tts?.isLanguageAvailable(Locale("ar")); if (!ready || r == null) null else r >= TextToSpeech.LANG_AVAILABLE } catch (_: Throwable) { null }

    private fun attrs(): AudioAttributes = AudioAttributes.Builder().setUsage(usages[usageIdx]).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private fun takeFocus() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs()).setOnAudioFocusChangeListener { }.build()
                focusReq = r
                val res = am.requestAudioFocus(r)
                focusRes = if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "granted" else "REFUSED($res)"
            } else {
                @Suppress("DEPRECATION")
                val res = am.requestAudioFocus({ }, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                focusRes = if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "granted" else "REFUSED($res)"
            }
        } catch (e: Throwable) { focusRes = "exception " + e.javaClass.simpleName }
        note("focus " + focusRes)
    }

    private fun dropFocus() {
        try {
            if (Build.VERSION.SDK_INT >= 26) focusReq?.let { am.abandonAudioFocusRequest(it) }
            else @Suppress("DEPRECATION") am.abandonAudioFocus { }
        } catch (_: Throwable) {}
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String?) { started = true; locked = true; prefs.edit().putInt("voice.usage", usageIdx).apply(); note("speech started (" + usageNames[usageIdx] + ")") }
        override fun onDone(id: String?) { note("speech done"); ui.post { dropFocus() } }
        @Deprecated("old") override fun onError(id: String?) { note("speech ERROR"); ui.post { dropFocus() } }
        override fun onError(id: String?, code: Int) { note("speech ERROR code=$code"); ui.post { dropFocus() } }
    }

    /** Speak. [force] ignores the mute switch (voice test). [onArMissing] is called when Arabic is requested but absent. */
    fun say(text: String, arabic: Boolean, onArMissing: (() -> Unit)? = null, force: Boolean = false) {
        if (muted && !force) return
        val e = tts
        if (e == null || !ready) { pending = Triple(text, arabic, onArMissing); ensure { }; return }
        try {
            val loc = if (arabic) Locale("ar") else Locale.US
            var res = e.setLanguage(loc)
            if (!arabic && (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED)) res = e.setLanguage(Locale.ENGLISH)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                note("language " + loc + " unsupported (" + res + ")")
                if (arabic) onArMissing?.let { ui.post(it) } else status("No English voice on this unit")
                return
            }
            try { e.setAudioAttributes(attrs()) } catch (_: Throwable) {}
            takeFocus()
            started = false
            val r = e.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "mg4nav")
            speakRes = if (r == TextToSpeech.SUCCESS) "queued" else "ERROR($r)"
            note("speak " + speakRes + " via " + usageNames[usageIdx])
            // no start callback in 4 s: the unit may not play this usage; try the next one next time
            ui.postDelayed({
                if (!started && !locked) { usageIdx = (usageIdx + 1) % usages.size; note("no start callback, next usage " + usageNames[usageIdx]) ; dropFocus() }
            }, 4000)
        } catch (t: Throwable) { speakRes = "exception " + t.javaClass.simpleName; note(speakRes) }
    }


    // ---------- pre-recorded clips (no TTS engine on this unit) ----------
    private var mp: android.media.MediaPlayer? = null
    private val clipQ = ArrayList<String>()
    private var clipLang = "en"
    private var clipsPlayed = 0
    private var clipsErr = 0
    private var clipLast = "none yet"
    val usageLabel: String get() = usageNames[usageIdx]
    fun cycleUsage() { usageIdx = (usageIdx + 1) % usages.size; prefs.edit().putInt("voice.usage", usageIdx).apply(); note("usage set to " + usageNames[usageIdx]) }

    /** Plays the clips in order (a new call replaces what is still queued). [force] ignores mute (voice test). Never throws. */
    fun playClips(keys: List<String>, arabic: Boolean, force: Boolean = false) {
        if (muted && !force) return
        ui.post {
            try {
                stopClips()
                clipQ.addAll(keys); clipLang = if (arabic) "ar" else "en"
                takeFocus()
                nextClip()
            } catch (t: Throwable) { clipLast = "exception " + t.javaClass.simpleName; clipsErr++; note(clipLast) }
        }
    }

    private fun stopClips() {
        clipQ.clear()
        try { mp?.setOnCompletionListener(null); mp?.setOnErrorListener(null); mp?.stop() } catch (_: Throwable) {}
        try { mp?.release() } catch (_: Throwable) {}
        mp = null
    }

    private fun nextClip() {
        if (clipQ.isEmpty()) { dropFocus(); return }
        val key = clipQ.removeAt(0)
        var p: android.media.MediaPlayer? = null
        try {
            val afd = ctx.assets.openFd("clips/" + clipLang + "/" + key + ".ogg")
            p = android.media.MediaPlayer()
            p.setAudioAttributes(attrs())
            p.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()
            p.setOnCompletionListener { m -> try { m.release() } catch (_: Throwable) {}; if (mp === m) mp = null; ui.postDelayed({ nextClip() }, 80) }
            p.setOnErrorListener { m, w, e -> clipsErr++; clipLast = "player error $w/$e on $key"; note(clipLast); try { m.release() } catch (_: Throwable) {}; if (mp === m) mp = null; ui.post { nextClip() }; true }
            p.prepare()
            mp = p
            p.start()
            started = true; clipsPlayed++; clipLast = "played " + clipLang + "/" + key + " via " + usageNames[usageIdx]
            note(clipLast)
        } catch (t: Throwable) {
            clipsErr++; clipLast = "clip " + key + " failed: " + t.javaClass.simpleName + " " + (t.message ?: "")
            note(clipLast)
            try { p?.release() } catch (_: Throwable) {}
            ui.post { nextClip() }
        }
    }

    fun clipsReport(): String = "CLIPS: played " + clipsPlayed + ", errors " + clipsErr + "\nLAST: " + clipLast + "\nCHANNEL: " + usageLabel + "  (tap 'Voice channel' if you hear nothing)"

    fun report(): String {
        val sb0 = clipsReport()
        val sb = StringBuilder()
        sb.append(sb0).append("\n\nMUTED: ").append(muted)
        sb.append("\n\nENGINES: ").append(engines().joinToString(", ").ifEmpty { "NONE FOUND" })
        sb.append("\nDEFAULT: ").append(try { tts?.defaultEngine ?: "n/a" } catch (_: Throwable) { "err" })
        sb.append("\nINIT: ").append(initStatus)
        sb.append("\n\nLANG en-US: ").append(languageCode(Locale.US)).append("   en: ").append(languageCode(Locale.ENGLISH)).append("   ar: ").append(languageCode(Locale("ar")))
        sb.append("\n\nAUDIO USAGE: ").append(usageNames[usageIdx]).append(if (locked) " (confirmed)" else "")
        sb.append("\nFOCUS: ").append(focusRes)
        sb.append("\nSPEAK RESULT: ").append(speakRes)
        sb.append("\nSTARTED CALLBACK: ").append(started)
        try {
            sb.append("\n\nVOLUME music ").append(am.getStreamVolume(AudioManager.STREAM_MUSIC)).append("/").append(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
            sb.append("  notif ").append(am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)).append("/").append(am.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION))
            sb.append("  system ").append(am.getStreamVolume(AudioManager.STREAM_SYSTEM)).append("/").append(am.getStreamMaxVolume(AudioManager.STREAM_SYSTEM))
            sb.append("  alarm ").append(am.getStreamVolume(AudioManager.STREAM_ALARM)).append("/").append(am.getStreamMaxVolume(AudioManager.STREAM_ALARM))
            sb.append("\nmusic playing: ").append(am.isMusicActive).append("  mode: ").append(am.mode)
        } catch (_: Throwable) {}
        sb.append("\n\nLOG:")
        synchronized(this) { for (l in log.takeLast(14)) sb.append("\n").append(l) }
        return sb.toString()
    }

    fun shutdown() { stopClips(); try { tts?.shutdown() } catch (_: Throwable) {}; tts = null; ready = false }
}
