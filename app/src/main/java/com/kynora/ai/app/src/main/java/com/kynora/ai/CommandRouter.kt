package com.kynora.ai

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.MediaStore
import android.provider.Settings
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Résultat d'une commande : texte à dire, langue de la réponse, action à lancer. */
class Reply(
    val text: String,
    val lang: String,                 // "fr" ou "mg"
    val setActive: Boolean? = null,   // true = activer, false = veille, null = inchangé
    val action: (() -> Unit)? = null
)

/**
 * Comprend les commandes naturelles (français / malagasy / mélange).
 * ÉTAPE 1-3 : activation, heure, date, volume, ouverture d'applications.
 * Les appels, SMS, notifications et l'IA en ligne arrivent aux étapes suivantes.
 */
class CommandRouter(private val ctx: Context) {

    private val mgMarkers = setOf(
        "antsoy", "sokafy", "sokafana", "tompoko", "manao", "ahoana", "misaotra", "dia", "mandeha",
        "ny", "aho", "anao", "ora", "amin", "androany", "izao", "mba", "ampitombo", "ahena", "vonona", "maty", "efa"
    )

    fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9 ']"), " ")
            .replace(Regex("\\s+"), " ").trim()

    fun detectLang(tokens: List<String>, mode: String): String = when (mode) {
        "fr" -> "fr"
        "mg" -> "mg"
        else -> if (tokens.count { it in mgMarkers } >= 1) "mg" else "fr"
    }

    fun route(raw: String, active: Boolean, langMode: String): Reply {
        val text = norm(raw)
        val tokens = text.split(" ").filter { it.isNotEmpty() }
        val lang = detectLang(tokens, langMode)
        fun r(fr: String, mg: String, act: Boolean? = null, a: (() -> Unit)? = null) =
            Reply(if (lang == "mg") mg else fr, lang, act, a)

        val hasName = tokens.any { it in setOf("kynora", "kinora", "quinora", "cinora", "kenora", "kynoura", "kinoura") }

        // --- Désactivation (testée AVANT activation : « desactive » ≠ « active ») ---
        if (tokens.any { it in setOf("desactive", "desactiver", "veille", "maty") } && (hasName || active)) {
            return r(
                "Très bien, Monsieur. Je passe en mode veille.",
                "Efa maty ny Kynora, Tompoko.", act = false
            )
        }
        // --- Activation ---
        if (tokens.any { it in setOf("active", "activer", "reveille", "mandeha") } && hasName) {
            return r(
                "Système activé. À vos ordres, Monsieur.",
                "Kynora dia mandeha, Tompoko. Vonona hanampy anao aho.", act = true
            )
        }
        if (!active) {
            return r(
                "Je suis en veille, Monsieur. Dites : Kynora, active.",
                "Mbola matory aho, Tompoko. Lazao hoe: Kynora, active."
            )
        }

        // --- Salutations ---
        if ("ahoana" in tokens || "salama" in tokens)
            return r("Bonjour Monsieur, comment puis-je vous aider ?", "Salama, Tompoko! Inona no azoko atao ho anao?")
        if ("bonjour" in tokens || "salut" in tokens || "bonsoir" in tokens)
            return r("Bonjour Monsieur, comment puis-je vous aider ?", "Salama, Tompoko! Inona no azoko atao ho anao?")

        // --- Heure ---
        if ("heure" in tokens || ("ora" in tokens && "firy" in tokens)) {
            val cal = Calendar.getInstance()
            val hh = cal.get(Calendar.HOUR_OF_DAY)
            val mm = cal.get(Calendar.MINUTE)
            return r("Il est $hh heures $mm, Monsieur.", "Amin'ny ora $hh sy minitra $mm izao, Tompoko.")
        }

        // --- Date ---
        if ("date" in tokens || "jour" in tokens || "androany" in tokens) {
            val d = SimpleDateFormat("EEEE d MMMM yyyy", Locale.FRANCE).format(Date())
            return r("Nous sommes le $d, Monsieur.", "Androany dia $d, Tompoko.")
        }

        // --- Volume ---
        if ("volume" in tokens || "feo" in tokens) {
            val up = tokens.any { it in setOf("augmente", "monte", "plus", "fort", "ampitombo", "ampiakaro") }
            val down = tokens.any { it in setOf("baisse", "diminue", "moins", "ahena", "ampidino") }
            if (up || down) {
                return r("Volume ${if (up) "augmenté" else "baissé"}, Monsieur.",
                    "Efa ${if (up) "natombo" else "nahena"} ny feo, Tompoko.") {
                    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI
                    )
                }
            }
        }

        // --- Appels / SMS / notifications : étapes suivantes (autorisations spéciales) ---
        if (tokens.any { it in setOf("appelle", "appeler", "antsoy", "message", "sms", "notifications") }) {
            return r(
                "Cette fonction arrive à la prochaine étape, Monsieur : elle demande l'autorisation du téléphone et des contacts.",
                "Ity fiasa ity dia ho avy amin'ny dingana manaraka, Tompoko."
            )
        }

        // --- Ouverture d'applications ---
        val opener = tokens.indexOfFirst { it in setOf("ouvre", "ouvrir", "lance", "lancer", "sokafy", "sokafana") }
        if (opener >= 0) {
            val wanted = tokens.drop(opener + 1).filter { it !in setOf("la", "le", "l", "mon", "ma", "mes", "l'application", "application") }
                .joinToString(" ")
            return openThing(wanted, lang)
        }
        if ("bluetooth" in tokens) return openThing("bluetooth", lang)

        // --- Pas compris / IA en ligne pas encore branchée ---
        return r(
            "Je n'ai pas encore la connexion à l'intelligence artificielle en ligne, Monsieur. Elle arrive à l'étape suivante.",
            "Mbola tsy mifandray amin'ny AI an-tserasera aho, Tompoko. Ho avy amin'ny dingana manaraka izany."
        )
    }

    private fun openThing(wanted: String, lang: String): Reply {
        fun ok(fr: String, mg: String, a: () -> Unit) = Reply(if (lang == "mg") mg else fr, lang, null, a)

        when {
            wanted.contains("camera") || wanted.contains("appareil photo") ->
                return ok("J'ouvre la caméra, Monsieur.", "Sokafako ny camera, Tompoko.") {
                    ctx.startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            wanted.contains("galerie") || wanted.contains("galery") || wanted.contains("photos") ->
                return ok("J'ouvre votre galerie, Monsieur.", "Sokafako ny galerie, Tompoko.") {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            wanted.contains("bluetooth") ->
                // Android 12+ interdit d'activer le Bluetooth sans geste de l'utilisateur : on ouvre le réglage.
                return ok("J'ouvre les réglages Bluetooth, Monsieur. Android demande de l'activer vous-même.",
                    "Sokafako ny fandrindrana Bluetooth, Tompoko.") {
                    ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
        }
        if (wanted.isBlank())
            return Reply(if (lang == "mg") "Inona no tianao sokafana, Tompoko?" else "Quelle application voulez-vous ouvrir, Monsieur ?", lang)

        // Cherche parmi les applications installées (par nom affiché)
        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, 0)
        val match = apps.firstOrNull { norm(it.loadLabel(pm).toString()) == wanted }
            ?: apps.firstOrNull { val l = norm(it.loadLabel(pm).toString()); l.contains(wanted) || wanted.contains(l) }
        if (match == null)
            return Reply(
                if (lang == "mg") "Tsy hitako ny application $wanted, Tompoko."
                else "Je ne trouve pas l'application $wanted, Monsieur.", lang
            )
        val label = match.loadLabel(pm).toString()
        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: return Reply("Impossible d'ouvrir $label, Monsieur.", lang)
        return ok("J'ouvre $label, Monsieur.", "Sokafako ny $label, Tompoko.") {
            ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
