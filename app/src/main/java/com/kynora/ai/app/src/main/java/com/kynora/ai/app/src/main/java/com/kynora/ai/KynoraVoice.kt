// =====================================================================
//  KynoraVoice.kt — Voix cinématique de KYNORA AI (BY MARIO.S)
//  TextToSpeech -> effets (reverb, double voix, écho, stéréo, robotique,
//  profondeur) -> AudioTrack. Réglages indépendants + ON/OFF.
// =====================================================================
package com.kynora.ai

import android.content.Context
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

// ---------------------------------------------------------------------
// 1) RÉGLAGES (sauvegardés automatiquement, valeurs 0..100)
// ---------------------------------------------------------------------
class VoiceFxSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("kynora_fx", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(v) { prefs.edit().putBoolean("enabled", v).apply() }

    var reverb: Int
        get() = prefs.getInt("reverb", 35)
        set(v) { put("reverb", v) }

    var doubleVoice: Int
        get() = prefs.getInt("double", 30)
        set(v) { put("double", v) }

    var echo: Int
        get() = prefs.getInt("echo", 25)
        set(v) { put("echo", v) }

    var stereo: Int
        get() = prefs.getInt("stereo", 60)
        set(v) { put("stereo", v) }

    var robot: Int
        get() = prefs.getInt("robot", 15)
        set(v) { put("robot", v) }

    var depth: Int
        get() = prefs.getInt("depth", 60)
        set(v) { put("depth", v) }

    /** false = voix masculine (défaut), true = voix féminine */
    var female: Boolean
        get() = prefs.getBoolean("female", false)
        set(v) { prefs.edit().putBoolean("female", v).apply() }

    /** "auto" | "fr" | "mg" */
    var langMode: String
        get() = prefs.getString("lang_mode", "auto") ?: "auto"
        set(v) { prefs.edit().putString("lang_mode", v).apply() }

    /** Hauteur TTS : la « profondeur vocale » baisse le pitch (moins pour la voix féminine). */
    fun pitch(): Float =
        if (female) 1.12f - depth / 100f * 0.17f else 1.0f - depth / 100f * 0.38f

    private fun put(key: String, v: Int) { prefs.edit().putInt(key, v.coerceIn(0, 100)).apply() }

    internal fun snapshot() = FxParams(
        reverb / 100f, doubleVoice / 100f, echo / 100f, stereo / 100f, robot / 100f
    )
}

internal class FxParams(
    val reverb: Float, val dbl: Float, val echo: Float, val width: Float, val robot: Float
)

// ---------------------------------------------------------------------
// 2) MOTEUR DSP (Kotlin pur, aucune librairie, très léger)
//    Entrée : PCM 16 bits mono  →  Sortie : PCM 16 bits stéréo entrelacé
// ---------------------------------------------------------------------
internal object VoiceDsp {

    private class Comb(size: Int, private val feedback: Float, private val damp: Float) {
        private val buf = FloatArray(max(1, size))
        private var idx = 0
        private var store = 0f
        fun process(x: Float): Float {
            val out = buf[idx]
            store = out * (1f - damp) + store * damp      // filtre passe-bas : son plus doux
            buf[idx] = x + store * feedback
            if (++idx >= buf.size) idx = 0
            return out
        }
    }

    private class Allpass(size: Int) {
        private val buf = FloatArray(max(1, size))
        private var idx = 0
        fun process(x: Float): Float {
            val b = buf[idx]
            val out = -x + b
            buf[idx] = x + b * 0.5f
            if (++idx >= buf.size) idx = 0
            return out
        }
    }

    fun process(pcm: ShortArray, sr: Int, p: FxParams): ShortArray {
        val len = pcm.size
        // Queue de fin de phrase : laisse « respirer » la reverb et l'écho
        val tailSec = when {
            p.reverb > 0.01f -> 1.3f
            p.echo > 0.01f -> 0.9f
            else -> 0.1f
        }
        val n = len + (sr * tailSec).toInt()

        val dry = FloatArray(n)
        for (i in 0 until len) dry[i] = pcm[i] / 32768f

        // --- Robotique légère (modulation d'amplitude à 70 Hz, max 25 %) ---
        if (p.robot > 0.01f) {
            val m = p.robot * 0.25f
            val w = 2.0 * PI * 70.0 / sr
            for (i in 0 until len) dry[i] *= (1f - m + m * sin(w * i).toFloat())
        }

        val left = dry.copyOf()
        val right = dry.copyOf()

        // --- Double voix : copies décalées de 19 ms (G) et 27 ms (D) ---
        if (p.dbl > 0.01f) {
            val g = p.dbl * 0.5f
            val dl = (sr * 0.019f).toInt()
            val dr = (sr * 0.027f).toInt()
            for (i in dl until n) left[i] += g * dry[i - dl]
            for (i in dr until n) right[i] += g * dry[i - dr]
        }

        // --- Écho subtil : discret pendant la phrase, plus présent en fin ---
        if (p.echo > 0.01f) {
            val d = (sr * 0.23f).toInt()
            val dR = (sr * 0.035f).toInt()
            val eb = FloatArray(n)
            for (i in d until n) eb[i] = dry[i - d] + 0.38f * eb[i - d]
            val gMax = p.echo * 0.55f
            for (i in 0 until n) {
                val ramp = if (i >= len) 1f else 0.3f + 0.7f * (i.toFloat() / len)
                val g = gMax * ramp
                left[i] += g * eb[i]
                if (i >= dR) right[i] += g * eb[i - dR]
            }
        }

        // --- Reverb spatial cinématique (type Freeverb allégé, 4 combs/canal) ---
        if (p.reverb > 0.01f) {
            val k = sr / 44100f
            val cl = intArrayOf(1116, 1188, 1277, 1356)
            val cr = intArrayOf(1139, 1211, 1300, 1379)   // légèrement différent → stéréo
            val combL = Array(4) { Comb((cl[it] * k).toInt(), 0.80f, 0.35f) }
            val combR = Array(4) { Comb((cr[it] * k).toInt(), 0.80f, 0.35f) }
            val apL1 = Allpass((556 * k).toInt()); val apL2 = Allpass((441 * k).toInt())
            val apR1 = Allpass((579 * k).toInt()); val apR2 = Allpass((464 * k).toInt())
            val pre = (sr * 0.02f).toInt()                // pré-délai : garde la voix nette
            val wet = p.reverb * 0.6f                     // plafonné pour l'intelligibilité
            for (i in 0 until n) {
                val x = if (i >= pre) dry[i - pre] * 0.18f else 0f
                var l = 0f
                var r = 0f
                for (c in combL) l += c.process(x)
                for (c in combR) r += c.process(x)
                left[i] += apL2.process(apL1.process(l)) * wet
                right[i] += apR2.process(apR1.process(r)) * wet
            }
        }

        // --- Largeur stéréo (Mid/Side) + limiteur ---
        val k = p.width * 2f
        var peak = 0f
        for (i in 0 until n) {
            val m = (left[i] + right[i]) * 0.5f
            val s = (left[i] - right[i]) * 0.5f * k
            left[i] = m + s
            right[i] = m - s
            peak = max(peak, max(abs(left[i]), abs(right[i])))
        }
        val scale = if (peak > 0.89f) 0.89f / peak else 1f

        val out = ShortArray(n * 2)
        for (i in 0 until n) {
            out[2 * i] = (left[i] * scale * 32767f).toInt().toShort()
            out[2 * i + 1] = (right[i] * scale * 32767f).toInt().toShort()
        }
        return out
    }
}

// ---------------------------------------------------------------------
// 3) VOIX KYNORA : TextToSpeech → WAV temporaire → DSP → AudioTrack
//    (phrase par phrase, donc la 1re phrase part vite)
// ---------------------------------------------------------------------
class KynoraVoice(context: Context, val settings: VoiceFxSettings) {

    private class Job(val text: String, val file: File?, val gen: Int)

    private val appCtx = context.applicationContext
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private val startupQueue = mutableListOf<Pair<String, String>>()

    private val dspExec = Executors.newSingleThreadExecutor()
    private val playExec = Executors.newSingleThreadExecutor()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val counter = AtomicInteger(0)
    private val pending = AtomicInteger(0)
    @Volatile private var generation = 0
    @Volatile private var currentTrack: AudioTrack? = null
    private val main = Handler(Looper.getMainLooper())

    /** true quand KYNORA commence à parler, false quand il a fini (ex. pour animer le cercle). */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null

    companion object {
        const val RATE = 0.95f    // légèrement posée, plus intelligible
    }

    init {
        tts = TextToSpeech(appCtx) { status ->
            val t = tts
            if (status == TextToSpeech.SUCCESS && t != null) {
                t.setOnUtteranceProgressListener(listener)
                t.setPitch(settings.pitch())
                t.setSpeechRate(RATE)
                setLang("fr")
                ready = true
                val queued = synchronized(startupQueue) { startupQueue.toList().also { startupQueue.clear() } }
                queued.forEach { (txt, lg) -> speak(txt, lg, interrupt = false) }
            }
        }
    }

    // ----- API publique -----

    fun speak(text: String, lang: String = "fr", interrupt: Boolean = true) {
        if (!ready) {
            synchronized(startupQueue) { startupQueue.add(text to lang) }
            return
        }
        val t = tts ?: return
        if (interrupt) stop()
        setLang(lang)

        val chunks = splitSentences(text)
        if (chunks.isEmpty()) return
        if (pending.getAndAdd(chunks.size) == 0) notifySpeaking(true)
        val gen = generation

        if (!settings.enabled) {
            // Effets OFF : lecture TTS directe, aucun traitement, zéro surcoût
            chunks.forEach { speakPlain(it, gen) }
            return
        }
        chunks.forEach { chunk ->
            val id = "jv_${counter.incrementAndGet()}"
            val file = File(appCtx.cacheDir, "$id.wav")
            jobs[id] = Job(chunk, file, gen)
            t.synthesizeToFile(chunk, Bundle(), file, id)
        }
    }

    fun stop() {
        generation++
        tts?.stop()
        try { currentTrack?.stop() } catch (_: Exception) {}
        jobs.values.forEach { it.file?.delete() }
        jobs.clear()
        if (pending.getAndSet(0) > 0) notifySpeaking(false)
    }

    fun shutdown() {
        stop()
        tts?.shutdown(); tts = null
        dspExec.shutdownNow(); playExec.shutdownNow()
    }

    // ----- interne -----

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}

        override fun onDone(utteranceId: String?) {
            val job = jobs.remove(utteranceId ?: return) ?: return
            if (job.gen != generation) { job.file?.delete(); return }
            if (job.file == null) finishOne() else dspExec.execute { processAndPlay(job) }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) { onError(utteranceId, -1) }

        override fun onError(utteranceId: String?, errorCode: Int) {
            val job = jobs.remove(utteranceId ?: return) ?: return
            job.file?.delete()
            if (job.gen != generation) return
            if (job.file == null) finishOne() else speakPlain(job.text, job.gen)
        }
    }

    private fun speakPlain(text: String, gen: Int) {
        val id = "pl_${counter.incrementAndGet()}"
        jobs[id] = Job(text, null, gen)
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, id)
    }

    private fun processAndPlay(job: Job) {
        val f = job.file ?: return
        if (job.gen != generation) { f.delete(); return }
        val wav = try { readWav(f) } catch (_: Exception) { null } finally { f.delete() }
        if (wav == null) { speakPlain(job.text, job.gen); return }   // secours : voix sans effets
        val (pcm, sr) = wav
        val stereo = try {
            VoiceDsp.process(pcm, sr, settings.snapshot())
        } catch (_: Throwable) { null }
        if (stereo == null) { speakPlain(job.text, job.gen); return }
        playExec.execute { play(stereo, sr, job.gen) }
    }

    private fun play(stereo: ShortArray, sr: Int, gen: Int) {
        if (gen != generation) return
        val frames = stereo.size / 2
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(stereo.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(stereo, 0, stereo.size)
            currentTrack = track
            track.play()
            val deadline = System.currentTimeMillis() + frames * 1000L / sr + 800
            // attente légère (25 ms) : quasi aucune charge CPU / batterie
            while (gen == generation &&
                track.playbackHeadPosition < frames &&
                System.currentTimeMillis() < deadline
            ) Thread.sleep(25)
        } catch (_: Exception) {
        } finally {
            try { track?.stop() } catch (_: Exception) {}
            track?.release()
            if (currentTrack === track) currentTrack = null
        }
        if (gen == generation) finishOne()
    }

    private fun finishOne() {
        if (pending.decrementAndGet() <= 0) {
            pending.set(0)
            notifySpeaking(false)
        }
    }

    private fun notifySpeaking(v: Boolean) { main.post { onSpeakingChanged?.invoke(v) } }

    private fun setLang(lang: String) {
        val t = tts ?: return
        if (lang == "mg") {
            // Le malgache n'est pas fourni par tous les moteurs TTS : repli sur le français
            val r = t.setLanguage(Locale("mg", "MG"))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                t.setLanguage(Locale.FRANCE)
                pickVoice()
            }
        } else {
            t.setLanguage(Locale.FRANCE)
            pickVoice()
        }
        t.setPitch(settings.pitch())
        t.setSpeechRate(RATE)
    }

    /** Préfère une voix française hors-ligne, masculine si le nom l'indique. */
    private fun pickVoice() {
        val t = tts ?: return
        try {
            val fr = t.voices?.filter { it.locale.language == "fr" } ?: return
            val offline = fr.filter { !it.isNetworkConnectionRequired }
            val wantFemale = settings.female
            val v = offline.firstOrNull {
                val n = it.name.lowercase()
                if (wantFemale) n.contains("female") else (n.contains("male") && !n.contains("female"))
            } ?: offline.firstOrNull()
            if (v != null) t.voice = v
        } catch (_: Exception) {}
    }

    private fun splitSentences(text: String): List<String> =
        text.trim().split(Regex("(?<=[.!?…])\\s+"))
            .map { it.trim() }.filter { it.isNotEmpty() }
            .flatMap { s -> if (s.length <= 220) listOf(s) else s.chunked(220) }

    /** Lit un WAV PCM 16 bits (mono ou stéréo → mono). */
    private fun readWav(file: File): Pair<ShortArray, Int>? {
        val bytes = file.readBytes()
        if (bytes.size < 44) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var sr = 22050; var ch = 1; var bits = 16
        var dataStart = -1; var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val len = bb.getInt(pos + 4)
            if (id == "fmt ") {
                ch = bb.getShort(pos + 10).toInt()
                sr = bb.getInt(pos + 12)
                bits = bb.getShort(pos + 22).toInt()
            } else if (id == "data") {
                dataStart = pos + 8
                dataLen = if (len <= 0 || dataStart + len > bytes.size) bytes.size - dataStart else len
                break
            }
            if (len < 0) return null
            pos += 8 + len + (len and 1)
        }
        if (dataStart < 0 || bits != 16 || ch !in 1..2) return null
        val frames = dataLen / (2 * ch)
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            val a = bb.getShort(dataStart + i * 2 * ch).toInt()
            out[i] = if (ch == 1) a.toShort()
            else ((a + bb.getShort(dataStart + i * 4 + 2).toInt()) / 2).toShort()
        }
        return out to sr
    }
}

// ---------------------------------------------------------------------
// 4) PANNEAU DE RÉGLAGES (sans XML) : interrupteur + curseurs + test
//    Les changements s'appliquent dès la phrase suivante.
// ---------------------------------------------------------------------
fun buildVoiceFxPanel(ctx: Context, voice: KynoraVoice): LinearLayout {
    val s = voice.settings
    val dp = ctx.resources.displayMetrics.density
    val pad = (16 * dp).toInt()

    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad, pad, pad)
        setBackgroundColor(Color.parseColor("#0A0F1E"))
    }

    root.addView(Switch(ctx).apply {
        text = "Effets vocaux KYNORA"
        setTextColor(Color.parseColor("#4FC3F7"))
        textSize = 16f
        isChecked = s.enabled
        setOnCheckedChangeListener { _, checked -> s.enabled = checked }
    })

    root.addView(Switch(ctx).apply {
        text = "Voix féminine (sinon masculine)"
        setTextColor(Color.WHITE)
        isChecked = s.female
        setOnCheckedChangeListener { _, checked -> s.female = checked }
    })

    fun slider(label: String, get: () -> Int, set: (Int) -> Unit) {
        root.addView(TextView(ctx).apply {
            text = label
            setTextColor(Color.WHITE)
            setPadding(0, pad, 0, 0)
        })
        root.addView(SeekBar(ctx).apply {
            max = 100
            progress = get()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) set(value)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
    }

    slider("Profondeur vocale", { s.depth }, { s.depth = it })
    slider("Intensité reverb", { s.reverb }, { s.reverb = it })
    slider("Volume double voix", { s.doubleVoice }, { s.doubleVoice = it })
    slider("Intensité écho", { s.echo }, { s.echo = it })
    slider("Largeur stéréo", { s.stereo }, { s.stereo = it })
    slider("Robotique", { s.robot }, { s.robot = it })

    root.addView(Button(ctx).apply {
        text = "Tester la voix"
        setOnClickListener {
            voice.speak("Système activé. À vos ordres, Monsieur. Ceci est un test de la voix de Kynora.")
        }
    })
    return root
}
