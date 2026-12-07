package com.kynora.ai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * Écran principal de KYNORA AI — BY MARIO.S
 * Interface holographique + écoute (SpeechRecognizer en ligne) + voix à effets.
 * Application indépendante : elle ne touche jamais à l'écran d'accueil d'Android.
 */
class MainActivity : Activity() {

    private enum class Net { CONNECTED, DISCONNECTED, CONNECTING }

    private lateinit var settings: VoiceFxSettings
    private lateinit var voice: KynoraVoice
    private lateinit var router: CommandRouter
    private lateinit var holo: HoloView
    private lateinit var status: TextView
    private lateinit var netText: TextView
    private lateinit var netDot: GradientDrawable
    private lateinit var logBox: LinearLayout
    private lateinit var scroll: ScrollView

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var active = false
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private val ui = Handler(Looper.getMainLooper())
    private val history = ArrayList<Pair<Boolean, String>>()

    private val cyan = Color.parseColor("#00E5FF")
    private val bg = Color.parseColor("#030812")

    private val prefs by lazy { getSharedPreferences("kynora_main", MODE_PRIVATE) }

    // ------------------------------------------------------------------ cycle de vie

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        settings = VoiceFxSettings(this)
        voice = KynoraVoice(this, settings)
        router = CommandRouter(this)
        active = prefs.getBoolean("active", false)

        buildUi()
        loadHistory()
        if (history.isEmpty()) {
            addLine(false, "Bienvenue sur KYNORA AI — BY MARIO.S. Appuyez sur ACTIVER, puis sur le micro.")
        }

        voice.onSpeakingChanged = { speaking ->
            if (speaking) {
                setMode(HoloView.Mode.SPEAKING, "Je réponds…")
            } else if (!listening) {
                refreshIdle()
            }
            Unit
        }

        watchNetwork()
        refreshIdle()
    }

    override fun onPause() {
        super.onPause()
        if (listening) {
            recognizer?.cancel()
            listening = false
            holo.level = 0f
            refreshIdle()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            netCallback?.let { cm.unregisterNetworkCallback(it) }
        } catch (_: Exception) {}
        recognizer?.destroy()
        voice.shutdown()
    }

    // ------------------------------------------------------------------ interface

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        // En-tête : titre + indicateur de connexion
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(this).apply {
            text = "KYNORA AI"
            setTextColor(cyan)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.15f
        })
        titles.addView(TextView(this).apply {
            text = "BY MARIO.S"
            setTextColor(Color.parseColor("#2979FF"))
            textSize = 12f
            letterSpacing = 0.3f
        })
        header.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        netDot = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.GRAY) }
        val dotView = View(this).apply { background = netDot }
        header.addView(dotView, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(6) })
        netText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12f }
        header.addView(netText)
        root.addView(header)

        // Cercle holographique
        holo = HoloView(this)
        root.addView(holo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        status = TextView(this).apply {
            setTextColor(cyan)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(status)

        // Conversation
        scroll = ScrollView(this).apply {
            background = GradientDrawable().apply {
                setStroke(dp(1), Color.parseColor("#1F4A66"))
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#06111F"))
            }
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        logBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(logBox)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(150)))

        // Boutons ACTIVER / MICRO / DÉSACTIVER
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bOn = holoButton("ACTIVER").apply { setOnClickListener { onActivateClicked() } }
        val bMic = holoButton("MICRO", round = true).apply { setOnClickListener { onMicClicked() } }
        val bOff = holoButton("DÉSACTIVER").apply { setOnClickListener { onDeactivateClicked() } }
        row.addView(bOn, LinearLayout.LayoutParams(0, dp(52), 1f))
        row.addView(bMic, LinearLayout.LayoutParams(dp(84), dp(84)).apply { setMargins(dp(10), 0, dp(10), 0) })
        row.addView(bOff, LinearLayout.LayoutParams(0, dp(52), 1f))
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        val bSet = holoButton("RÉGLAGES (voix, effets, langue)").apply { setOnClickListener { showSettings() } }
        root.addView(bSet, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })

        setContentView(root)
    }

    private fun holoButton(label: String, round: Boolean = false): Button = Button(this).apply {
        text = label
        setTextColor(cyan)
        textSize = if (round) 12f else 13f
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = false
        stateListAnimator = null
        background = GradientDrawable().apply {
            if (round) shape = GradientDrawable.OVAL else cornerRadius = dp(24).toFloat()
            setStroke(dp(2), cyan)
            setColor(Color.parseColor("#0A1A2E"))
        }
    }

    private fun setMode(m: HoloView.Mode, text: String) {
        holo.mode = m
        status.text = text
    }

    private fun refreshIdle(note: String? = null) {
        if (active) setMode(HoloView.Mode.IDLE, note ?: "Prêt — appuyez sur le micro")
        else setMode(HoloView.Mode.SLEEP, note ?: "En veille — dites « Kynora, active » ou appuyez sur ACTIVER")
    }

    // ------------------------------------------------------------------ conversation

    private fun addLine(user: Boolean, text: String) {
        logBox.addView(TextView(this).apply {
            this.text = (if (user) "Vous : " else "KYNORA : ") + text
            setTextColor(if (user) Color.parseColor("#B3E5FC") else cyan)
            textSize = 14f
            setPadding(0, dp(4), 0, dp(4))
        })
        if (logBox.childCount > 60) logBox.removeViewAt(0)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun addMessage(user: Boolean, text: String) {
        addLine(user, text)
        history.add(user to text)
        while (history.size > 60) history.removeAt(0)
        saveHistory()
    }

    private fun saveHistory() {
        val arr = JSONArray()
        history.forEach { arr.put(JSONObject().put("u", it.first).put("t", it.second)) }
        prefs.edit().putString("history", arr.toString()).apply()
    }

    private fun loadHistory() {
        try {
            val arr = JSONArray(prefs.getString("history", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                history.add(o.getBoolean("u") to o.getString("t"))
                addLine(o.getBoolean("u"), o.getString("t"))
            }
        } catch (_: Exception) {}
    }

    private fun setActive(v: Boolean) {
        active = v
        prefs.edit().putBoolean("active", v).apply()
    }

    private fun handleUserText(text: String) {
        addMessage(true, text)
        setMode(HoloView.Mode.THINKING, "Je réfléchis…")
        ui.postDelayed({ runReply(router.route(text, active, settings.langMode)) }, 450)
    }

    private fun runReply(rep: Reply) {
        rep.setActive?.let { setActive(it) }
        addMessage(false, rep.text)
        voice.speak(rep.text, rep.lang)
        rep.action?.let { act ->
            // petit délai : on entend le début de la phrase avant que l'autre app s'ouvre
            ui.postDelayed({
                try { act() } catch (e: Exception) { addLine(false, "Action impossible : ${e.message}") }
            }, 900)
        }
    }

    // ------------------------------------------------------------------ boutons

    private fun onActivateClicked() {
        stopListeningQuietly()
        runReply(router.route("kynora active", false, settings.langMode))
    }

    private fun onDeactivateClicked() {
        stopListeningQuietly()
        runReply(router.route("kynora desactive", true, settings.langMode))
    }

    private fun stopListeningQuietly() {
        if (listening) { recognizer?.cancel(); listening = false; holo.level = 0f }
    }

    private fun hasMic() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun onMicClicked() {
        if (!hasMic()) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        startListening()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == 1 && res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) startListening()
        else status.text = "Autorisation du micro refusée — activez-la dans les réglages Android."
    }

    // ------------------------------------------------------------------ reconnaissance vocale

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "Reconnaissance vocale indisponible : installez/activez l'application Google."
            return
        }
        if (listening) { recognizer?.stopListening(); return }   // 2e appui = terminer
        voice.stop()
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { it.setRecognitionListener(recListener) }
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        listening = true
        setMode(HoloView.Mode.LISTENING, "J'écoute…")
        recognizer?.startListening(i)
    }

    private val recListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onRmsChanged(rmsdB: Float) {
            holo.level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) status.text = "« $t »"
        }

        override fun onError(error: Int) {
            listening = false
            holo.level = 0f
            val msg = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Je n'ai rien entendu, Monsieur."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Reconnaissance vocale : problème de connexion Internet."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Autorisation du micro manquante."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Reconnaissance occupée, réessayez."
                else -> "Erreur de reconnaissance vocale (code $error)."
            }
            refreshIdle(msg)
        }

        override fun onResults(results: Bundle?) {
            listening = false
            holo.level = 0f
            val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (best.isNullOrBlank()) refreshIdle() else handleUserText(best)
        }
    }

    // ------------------------------------------------------------------ connexion Internet

    private fun setNet(n: Net) {
        val (color, label) = when (n) {
            Net.CONNECTED -> Color.parseColor("#00E676") to "Connecté"
            Net.DISCONNECTED -> Color.parseColor("#FF5252") to "Déconnecté"
            Net.CONNECTING -> Color.parseColor("#FFC400") to "Connexion en cours"
        }
        netDot.setColor(color)
        netText.text = label
    }

    private fun watchNetwork() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        setNet(if (cm.activeNetwork == null) Net.DISCONNECTED else Net.CONNECTING)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val ok = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                runOnUiThread { setNet(if (ok) Net.CONNECTED else Net.CONNECTING) }
            }
            override fun onLost(network: Network) {
                runOnUiThread { setNet(Net.DISCONNECTED) }
            }
        }
        cm.registerDefaultNetworkCallback(cb)
        netCallback = cb
    }

    // ------------------------------------------------------------------ réglages

    private fun showSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0F1E"))
            setPadding(dp(16), dp(12), dp(16), 0)
        }
        box.addView(TextView(this).apply {
            text = "Langue des réponses"
            setTextColor(cyan)
            textSize = 16f
        })
        val group = RadioGroup(this)
        listOf("auto" to "Automatique (détecte FR / Malagasy)", "fr" to "Français", "mg" to "Malagasy").forEach { (key, label) ->
            group.addView(RadioButton(this).apply {
                text = label
                setTextColor(Color.WHITE)
                id = View.generateViewId()
                isChecked = settings.langMode == key
                setOnClickListener { settings.langMode = key }
            })
        }
        box.addView(group)
        box.addView(buildVoiceFxPanel(this, voice))
        box.addView(holoButton("Effacer l'historique").apply {
            setOnClickListener {
                history.clear(); saveHistory(); logBox.removeAllViews()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { bottomMargin = dp(12) })

        AlertDialog.Builder(this)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Fermer", null)
            .show()
    }
}
