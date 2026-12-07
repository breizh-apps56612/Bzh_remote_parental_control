package fr.paul.telecommande.ui

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity

/**
 * « Comment ça marche » (2.7.2, ancien onglet Aide) : l'appli expliquée à quelqu'un qui ne l'a jamais vue.
 * En haut, le principe en trois étapes ; puis les questions qu'on se pose vraiment, rangées par thème, avec des réponses
 * courtes en français courant (touchées, elles s'ouvrent dans un volet) ; enfin les mots de l'appli, expliqués.
 */
class HelpActivity : AppCompatActivity() {

    private class Q(val q: String, val a: String, val emoji: String = "💬")
    private class Topic(val title: String, val items: List<Q>)

    private val topics = listOf(
        Topic("Pour commencer", listOf(
            Q("Il faut installer quoi, et où ?",
                "Cette appli sur votre téléphone. L'appli TV (Contrat parental TV) sur la TV ou la box : c'est elle qui fait respecter les règles, " +
                    "et ce téléphone l'installe pour vous, pas à pas. Si vos enfants ont un téléphone ou une tablette Android : l'appli Contrat parental Enfant dessus.", "📲"),
            Q("Quelles TV marchent ?",
                "La télécommande marche avec la plupart des TV connectées (Samsung, LG, Sony, Philips, TCL, Hisense, Android TV, Freebox…). " +
                    "Les règles des enfants demandent une TV ou une box Android TV, comme la Freebox Player POP.", "📺"),
            Q("Ça marche quand mon téléphone est éteint ?",
                "Oui. La TV et les appareils des enfants gardent les règles et le temps du jour eux-mêmes. Votre téléphone sert à les régler et à répondre aux demandes.", "📱"),
            Q("Le mode simple, c'est quoi ?",
                "Un accueil réduit à l'essentiel : une phrase dit ce qui se passe à la maison, et trois grands boutons changent avec l'activité " +
                    "(accorder une demande, envoyer un message, donner 15 minutes…). La télécommande est en haut à gauche : tirez-la vers le bas. " +
                    "« Voir plus » ouvre le reste des réglages. Réglages › Mode simple pour l'activer ; « Passer en mode avancé » pour revenir.", "✨"),
            Q("Et s'il y a deux parents ?",
                "Chaque parent installe l'appli sur son téléphone et la relie à la TV ; pour accepter un nouveau téléphone, la TV demande le code parent. " +
                    "Les règles sont les mêmes pour tous ; chaque parent a son propre code parent.", "👪")
        )),
        Topic("Les enfants", listOf(
            Q("Le contrat, c'est quoi ?",
                "Vos règles d'écran pour un enfant, réglées en quelques phrases à compléter : temps en semaine et le week-end, heure d'extinction le soir, bonus. " +
                    "Vous pouvez ensuite tout ajuster d'un geste, le mettre en pause ou l'arrêter. L'appli ne juge pas : c'est votre façon de faire.", "📜"),
            Q("Un seul temps pour tous les écrans ?",
                "Oui. Si Léo a une heure par jour, c'est une heure en tout, TV et tablette comprises : ses écrans se tiennent au courant entre eux, sur votre Wi-Fi.", "🔄"),
            Q("Comment ajouter un enfant ?",
                "Onglet Enfants, puis « Ajouter un enfant ». Indiquez son prénom et son âge : l'appli propose des réglages adaptés, que vous changez comme vous voulez.", "➕"),
            Q("Donner du temps en plus",
                "Onglet Enfants : « + 15 min ». Avec un contrat, vous pouvez aussi accorder un bonus avec son motif (« Devoirs faits »…). Pour une autre durée : « Plus ».", "⏱️"),
            Q("Mon enfant demande du temps",
                "Vous recevez une notification sur ce téléphone. Acceptez ou refusez d'un geste ; accepter demande le code parent.", "🙋"),
            Q("Qui regarde la TV ?",
                "À l'allumage, la TV demande « Qui regarde ? ». Chaque enfant a ainsi son propre temps. Le profil Parents n'a aucune limite et demande le code parent.", "👀"),
            Q("Voir son temps en direct",
                "En haut de l'accueil, la carte « En direct » montre le temps de chaque enfant aujourd'hui, tous écrans confondus, et l'écran qu'il utilise en ce moment. " +
                    "Vous êtes prévenu quand il reste 10 minutes et quand le temps est fini (Réglages › En direct). Le direct marche sur le Wi-Fi de la maison ; ailleurs, le temps se met à jour à votre retour.", "📡"),
            Q("Voir ce qu'il a regardé",
                "Onglet Activité : sa journée appli par appli, les heures où il regarde, et sa semaine. Touchez un diagramme pour lire la valeur exacte.", "📊")
        )),
        Topic("La télécommande", listOf(
            Q("Comment ouvrir la télécommande ?",
                "Sur l'accueil, touchez « Télécommande » sur la carte de votre TV. La télécommande monte du bas de l'écran. Pour revenir à l'appli : la flèche vers le bas, en haut à gauche.", "🎮"),
            Q("« Retour TV », « Accueil TV » : c'est quoi ?",
                "Ce sont les touches de la TV, comme sur une vraie télécommande. « Retour TV » revient en arrière sur la TV, « Accueil TV » affiche l'accueil de la TV. Elles ne changent rien dans l'appli.", "↩️"),
            Q("Comment naviguer et valider ?",
                "Glissez le doigt sur le grand pavé pour vous déplacer sur la TV, touchez-le pour valider (OK). Restez appuyé à gauche ou à droite pour défiler en continu. Le volume est sur la barre de droite, les chaînes sur celle de gauche.", "👆"),
            Q("Comment écrire sur la TV ?",
                "Quand une zone de texte s'ouvre sur la TV, le clavier du téléphone apparaît tout seul. Sinon : le bouton « ⋯ » en haut de la télécommande, puis « Clavier ».", "⌨️"),
            Q("Comment allumer la TV ?",
                "Dans la télécommande, restez appuyé sur la touche marche (rouge, en haut à droite).", "⏻"),
            Q("La TV ne répond pas",
                "Vérifiez que la TV est allumée et que le téléphone est sur le même Wi-Fi que la TV (pas en 4G, pas sur un Wi-Fi invité). L'appli réessaie toute seule.", "📶")
        )),
        Topic("Sécurité et données", listOf(
            Q("À quoi sert le code parent ?",
                "Il protège les règles : un enfant ne peut ni les changer, ni s'accorder du temps, ni arrêter la protection. Vous le changez dans Réglages. Code oublié ? « Code oublié ? » dans la fenêtre du code.", "🔑"),
            Q("Où vont mes données ?",
                "Nulle part : pas de compte, pas de serveur, pas de publicité. Tout reste sur ce téléphone, sur vos TV et sur les appareils des enfants, échangé en chiffré sur votre Wi-Fi.", "🔒"),
            Q("Appeler reste possible ?",
                "Toujours. Sur le téléphone d'un enfant, appeler, répondre, les SMS et le réveil ne sont jamais bloqués, même quand son temps est fini.", "💬")
        ))
    )

    /** Les mots de l'appli, expliqués en une phrase. */
    private val words = listOf(
        "Mode simple" to "L'accueil à trois grands boutons, qui changent selon ce qui se passe à la maison. Le reste est dans « Voir plus ».",
        "Contrat" to "Les règles d'écran d'un enfant : son temps par jour, son heure d'extinction, ses bonus.",
        "Bonus" to "Du temps en plus que vous accordez, avec un motif si vous voulez (« Devoirs faits »).",
        "En direct" to "Le temps d'écran de chaque enfant, envoyé chaque minute par la TV et ses appareils à votre téléphone.",
        "Couvre-feu" to "L'heure où les écrans s'éteignent le soir, jusqu'au matin.",
        "Code parent" to "Le code qui protège les règles. Chaque parent a le sien, sur son téléphone.",
        "Relier" to "Associer une TV ou une tablette à votre téléphone, une seule fois, avec un code affiché à l'écran.",
        "TV principale" to "Celle affichée en grand sur l'accueil, avec sa télécommande, quand vous en avez plusieurs.",
        "Appli TV" to "« Contrat parental TV », installée sur la TV : c'est elle qui fait respecter les règles."
    )

    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.systemBars(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(AuroraNav.wrap(this, ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(root) }, AuroraNav.Tab.HELP))
        Premium.darkStatusBar(this)
        render()
    }

    private fun render() {
        val c = this
        val h = Premium.hero(c)
        h.addView(Premium.heroText(c, "Comment ça marche", 28f, bold = true), Ui.lp(c, 8))
        h.addView(Premium.heroText(c, "Vous réglez les règles sur votre téléphone ; la TV et les appareils des enfants les appliquent eux-mêmes.", 14.5f, soft = true), Ui.lp(c, 6))
        h.addView(Premium.heroButton(c, "Revoir la visite guidée", true) { Tour.show(c, force = true) }, LinearLayout.LayoutParams(-1, Ui.dp(c, 52)).apply { topMargin = Ui.dp(c, 18) })
        root.addView(h, LinearLayout.LayoutParams(-1, -2))
        val body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; val p = Ui.dp(c, 16); setPadding(p, 0, p, 0) }
        root.addView(body, LinearLayout.LayoutParams(-1, -2))

        // Le principe, en trois étapes numérotées
        body.addView(Ui.groupTitle(c, "En trois étapes"), Ui.lp(c, 24))
        val steps = Ui.group(c)
        listOf(
            "Ajoutez votre TV" to "L'appli la trouve toute seule sur le Wi-Fi. La télécommande marche tout de suite.",
            "Installez l'appli TV dessus" to "Depuis ce téléphone, guidé pas à pas. Pour la tablette d'un enfant : l'appli Contrat parental Enfant.",
            "Réglez le contrat de chaque enfant" to "La TV et ses appareils l'appliquent, et se partagent son temps du jour."
        ).forEachIndexed { i, (t, s) -> Ui.addRow(steps, Ui.row(c, "${i + 1}", t, s).apply { (getChildAt(0) as? android.widget.TextView)?.typeface = Ui.bold }) }
        body.addView(steps, Ui.lp(c, 10))

        topics.forEach { t ->
            body.addView(Ui.groupTitle(c, t.title), Ui.lp(c, 26))
            val group = Ui.group(c)
            t.items.forEach { Ui.addRow(group, question(it)) }
            body.addView(group, Ui.lp(c, 10))
        }

        // Les mots de l'appli : une définition par ligne, sans rien à toucher
        body.addView(Ui.groupTitle(c, "Les mots de l'appli"), Ui.lp(c, 26))
        val lexicon = Ui.card(c)
        words.forEachIndexed { i, (w, d) ->
            lexicon.addView(Ui.text(c, w, 15f).apply { typeface = Ui.bold }, Ui.lp(c, if (i == 0) 0 else 14))
            lexicon.addView(Ui.text(c, d, 14f, muted = true), Ui.lp(c, 2))
        }
        body.addView(lexicon, Ui.lp(c, 10))
        body.addView(AuroraNav.spacer(c))
    }

    /** Une question, en ligne de liste : touchée, sa réponse s'ouvre dans un volet. */
    private fun question(item: Q): View = Ui.row(this, item.emoji, item.q) {
        TileSheet(this).show(TileSheet.Page(item.emoji, item.q, null) { _, col ->
            col.addView(Ui.card(this).apply {
                addView(Ui.text(this@HelpActivity, item.a, 16f).apply { setLineSpacing(0f, 1.3f) })
            }, Ui.lp(this, 12))
        })
    }
}
