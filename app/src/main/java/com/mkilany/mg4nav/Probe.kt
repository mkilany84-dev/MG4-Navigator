package com.mkilany.mg4nav

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** Item 27: read-only probe of voice/speech/mic on the unit. Never throws; every part reports its own failure as text. */
object Probe {
    private val NAMES = Regex("voice|speech|tts|asr|nlp|assist|iflytek|cerence|nuance|google|saic|mic|audio|sogou|baidu|tencent|semantic|vr\\b", RegexOption.IGNORE_CASE)

    fun micGranted(a: Activity) = a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun askMic(a: Activity) { try { a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 77) } catch (_: Throwable) {} }

    fun packages(ctx: Context): String {
        val sb = StringBuilder()
        try {
            val pm = ctx.packageManager
            val flags = PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS
            val all = pm.getInstalledPackages(flags).filter { NAMES.containsMatchIn(it.packageName) }.sortedBy { it.packageName }
            sb.append("PACKAGES matching voice/speech/saic/google...: ").append(all.size).append("\n")
            for (p in all.take(40)) {
                sb.append("\n").append(p.packageName).append("  v").append(p.versionName ?: "?")
                val sv = (p.services ?: emptyArray()).filter { it.exported }.take(8)
                for (s in sv) sb.append("\n   svc ").append(s.name.substringAfterLast('.')).append(if (s.permission != null) "  [perm " + s.permission!!.substringAfterLast('.') + "]" else "  [no perm]")
                val rc = (p.receivers ?: emptyArray()).filter { it.exported && it.permission == null }.take(4)
                for (r in rc) sb.append("\n   rcv ").append(r.name.substringAfterLast('.')).append("  [no perm]")
            }
        } catch (t: Throwable) { sb.append("packages: ").append(t.javaClass.simpleName).append(" ").append(t.message) }
        return sb.toString()
    }

    fun standard(ctx: Context): String {
        val sb = StringBuilder()
        val pm = ctx.packageManager
        fun svc(action: String) = try { pm.queryIntentServices(Intent(action), 0).joinToString(", ") { it.serviceInfo.packageName + "/" + it.serviceInfo.name.substringAfterLast('.') }.ifEmpty { "NONE" } } catch (t: Throwable) { "err " + t.javaClass.simpleName }
        fun act(i: Intent) = try { pm.queryIntentActivities(i, 0).joinToString(", ") { it.activityInfo.packageName }.ifEmpty { "NONE" } } catch (t: Throwable) { "err " + t.javaClass.simpleName }
        sb.append("TTS services: ").append(svc("android.intent.action.TTS_SERVICE"))
        sb.append("\nRecognitionService: ").append(svc("android.speech.RecognitionService"))
        sb.append("\nVoiceInteractionService: ").append(svc("android.service.voice.VoiceInteractionService"))
        sb.append("\nASSIST activity: ").append(act(Intent(Intent.ACTION_ASSIST)))
        sb.append("\nRECOGNIZE_SPEECH activity: ").append(act(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)))
        sb.append("\nSpeechRecognizer available: ").append(try { SpeechRecognizer.isRecognitionAvailable(ctx) } catch (t: Throwable) { "err" })
        for (k in listOf("assistant", "voice_interaction_service", "voice_recognition_service")) {
            sb.append("\nsetting ").append(k).append(": ").append(try { Settings.Secure.getString(ctx.contentResolver, k) ?: "null" } catch (t: Throwable) { "err" })
        }
        return sb.toString()
    }

    fun mic(a: Activity, done: (String) -> Unit) {
        val ui = Handler(Looper.getMainLooper())
        val sb = StringBuilder("MIC: permission ").append(if (micGranted(a)) "granted" else "NOT granted (a dialog was shown; run again after allowing)")
        try {
            val am = a.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            sb.append("\nInput devices: ").append(am.getDevices(AudioManager.GET_DEVICES_INPUTS).joinToString(", ") { "type" + it.type + "(" + it.productName + ")" }.ifEmpty { "none" })
        } catch (t: Throwable) { sb.append("\ndevices: ").append(t.javaClass.simpleName) }
        if (!micGranted(a)) { askMic(a); done(sb.toString()); return }
        Thread {
            try {
                val rate = 16000
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val rec = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8192))
                if (rec.state != AudioRecord.STATE_INITIALIZED) { sb.append("\nAudioRecord NOT initialised"); rec.release() }
                else {
                    rec.startRecording()
                    val buf = ShortArray(1600); var peak = 0; var total = 0; val t0 = System.currentTimeMillis()
                    while (System.currentTimeMillis() - t0 < 3000) {
                        val n = rec.read(buf, 0, buf.size); if (n <= 0) { sb.append("\nread returned ").append(n); break }
                        total += n; for (i in 0 until n) { val v = Math.abs(buf[i].toInt()); if (v > peak) peak = v }
                    }
                    rec.stop(); rec.release()
                    sb.append("\nRecorded 3 s: ").append(total).append(" samples, peak level ").append(peak).append(" of 32767 ")
                    sb.append(if (peak < 30) "(SILENT: the mic gives us no sound)" else if (peak < 500) "(very quiet, speak louder or check)" else "(mic works)")
                }
            } catch (t: Throwable) { sb.append("\nAudioRecord: ").append(t.javaClass.simpleName).append(" ").append(t.message) }
            ui.post { done(sb.toString()) }
        }.start()
    }

    fun speech(a: Activity, lang: String, done: (String) -> Unit) {
        val sb = StringBuilder("SPEECH TEST ").append(lang).append("\n")
        try {
            if (!micGranted(a)) { askMic(a); done(sb.append("mic permission not granted yet, run again after allowing").toString()); return }
            if (!SpeechRecognizer.isRecognitionAvailable(a)) { done(sb.append("No speech recognizer is installed on this unit.").toString()); return }
            val sr = SpeechRecognizer.createSpeechRecognizer(a)
            val ui = Handler(Looper.getMainLooper())
            var finished = false
            val t0 = System.currentTimeMillis()
            fun fin(m: String) { if (finished) return; finished = true; try { sr.destroy() } catch (_: Throwable) {}; done(sb.append(m).append("\n(").append(System.currentTimeMillis() - t0).append(" ms)").toString()) }
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { sb.append("ready, speak now\n") }
                override fun onBeginningOfSpeech() { sb.append("speech detected\n") }
                override fun onRmsChanged(r: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() { sb.append("speech ended\n") }
                override fun onError(e: Int) { fin("ERROR code " + e + " (" + errName(e) + ")") }
                override fun onResults(r: Bundle?) { fin("RESULT: " + (r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.take(3)?.joinToString(" | ") ?: "none")) }
                override fun onPartialResults(p: Bundle?) {}
                override fun onEvent(t: Int, p: Bundle?) {}
            })
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            sr.startListening(i)
            ui.postDelayed({ fin("TIMEOUT after 12 s with no result") }, 12000)
        } catch (t: Throwable) { done(sb.append("exception ").append(t.javaClass.simpleName).append(" ").append(t.message).toString()) }
    }

    private fun errName(e: Int) = when (e) {
        1 -> "network timeout"; 2 -> "network"; 3 -> "audio"; 4 -> "server"; 5 -> "client"; 6 -> "no speech heard"; 7 -> "no match"; 8 -> "recognizer busy"; 9 -> "no permission"; else -> "other"
    }
}
