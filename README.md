# Lectio

**Comprendre et retenir plus en moins de temps, avec des méthodes de lecture appuyées par la recherche.**

Lectio est une application Android de lecture. Elle ne promet pas de « lire 1 000 mots par minute » : elle propose trois
techniques étudiées par la recherche — le **survol**, les **pré-questions** et le **rappel avec révisions espacées** — affiche
pour chacune son **niveau de preuve** et ses limites, et laisse toujours le choix à la personne. Elle lit aussi les textes à
voix haute, uniquement avec des **voix naturelles**, et fonctionne **hors ligne**.

« Lectio » est un nom de travail provisoire. Application libre, sous licence GPL-3.0.

## Installer

Téléchargez **`lectio-…-arm64-v8a.apk`** depuis la page [Releases](../../releases). C'est le seul fichier publié : il convient à
presque tous les téléphones récents, pas aux téléphones anciens en 32 bits.

Android 8.0 ou plus récent. L'APK pèse environ 94 Mo : il contient les moteurs de voix, de reconnaissance de texte et d'IA
qui fonctionnent sur le téléphone. À la première installation, Android demande d'autoriser l'installation depuis votre navigateur ou
votre gestionnaire de fichiers. Les versions suivantes se mettent à jour par-dessus la précédente : elles sont signées avec la
même clé.

## Ce que fait l'application

**Ouvrir un document** — fichiers du téléphone ou de Google Drive (par le sélecteur du système, sans compte dans Lectio),
« Ouvrir avec Lectio » depuis une autre application, lien vers un PDF, un EPUB ou un article web, ou DOI (recherche de la
version en libre accès). Formats : EPUB 2 et 3, PDF texte, PDF scanné (reconnaissance de texte sur le téléphone), page web en
mode lecture, texte et Markdown. Les livres protégés par DRM ne sont pas ouverts, et Lectio n'essaie pas de contourner la
protection.

**Retrouver un document dans sa bibliothèque** — les documents s'affichent par leurs couvertures, côte à côte : la première
page imprimée d'un PDF (une page blanche en tête est sautée), la couverture d'un EPUB, une carte colorée pour une page web ou
un texte. Le titre reste écrit sous chaque couverture, et l'avancement de la lecture dessus. Le type de document se choisit en
haut de l'écran (manuel, article, rapport, essai, récit) ; un bouton passe à la liste détaillée, avec l'auteur et la durée de
lecture, et l'application s'en souvient.

**Changer une couverture** — un appui long sur une couverture (ou le bouton ⋮ de la liste) propose de la changer : une page
du livre, une image du téléphone, ou une couverture cherchée sur Internet dans le catalogue Open Library, par l'ISBN imprimé
dans le livre, puis par son titre si le livre n'a pas d'ISBN ou si le catalogue ne le connaît pas. Les couvertures trouvées
sont toujours montrées, et c'est vous qui choisissez ; la couverture d'origine se remet d'un geste. Un réglage, éteint au départ, fait cette recherche de lui-même à chaque import,
pour les livres qui portent un ISBN.

**Retrouver ses livres sur ses autres appareils** — en reliant votre compte Google, vos livres, l'endroit où vous vous êtes
arrêté et vos réglages se synchronisent entre votre téléphone, votre tablette et vos autres appareils, sans rien réimporter.
Ce que l'IA a écrit pour vous et que vous avez payé suit aussi : les traductions, les repères IA et les questions sont
tenus à jour sur chaque appareil, si bien qu'un passage traduit ou une section questionnée sur l'un n'est jamais payé une
seconde fois sur l'autre. Votre clé d'API,
saisie une fois, est sur tous vos appareils ; l'accord pour envoyer du texte à l'IA se donne sur chacun.
Tout est rangé dans un dossier « Lectio » de votre propre Drive ; l'application ne voit que ce dossier, et aucun serveur de
Lectio n'existe. Pour se connecter, on indique son adresse Google (ou on laisse Google demander quel compte utiliser) et l'on
autorise l'accès sur la page de Google, qui s'ouvre dans le navigateur du téléphone ; Lectio ne voit jamais le mot de passe.
Votre historique d'apprentissage suit aussi : vos réponses aux questions, vos fiches de révision et leur calendrier, vos
révisions, vos séances terminées et vos rappels libres. Une fois vos appareils synchronisés, une fiche révisée sur l'un n'est plus
redemandée sur l'autre. Dans Flux, vos points, votre série et le niveau de chaque idée suivent aussi : ce que vous faites
sur un appareil compte sur tous.

**Recevoir une suggestion** — l'application reconnaît le type de document (article scientifique, manuel, rapport, essai, récit),
sa longueur et sa structure. Vous indiquez votre objectif (*trier*, *comprendre*, *retenir*) et le temps disponible ; elle
propose une méthode et explique pourquoi. Vous pouvez toujours la modifier. Pour un roman : aucune technique, car les études
portent sur des textes informatifs.

**Survol** *(preuve modérée, pour les idées principales)* — la première phrase de chaque paragraphe est mise en avant, le reste
est atténué ; un toucher affiche un paragraphe en entier. Une barre montre les parties déjà parcourues, un minuteur répartit
votre temps sur tout le document. À l'essai, avec l'IA cloud : « Repères IA » fait choisir par le modèle la phrase qui porte
l'idée de chaque paragraphe, à la place de la première ; il lit pour cela la page entière. Le survol audio lit alors ces
phrases-là, celles que l'écran met en avant. Sur demande pour la page où vous
êtes, ou de lui-même au fil de la lecture si vous l'allumez (votre page, puis la suivante préparée d'avance, jamais le
document entier). Les choix sont gardés avec le document et ne se
paient qu'une fois ; le panneau donne le coût et la durée, s'arrête à chaque dollar dépensé pour un document, et un
interrupteur remet les premières phrases pour comparer.

**Pré-questions** *(preuve élevée, pour l'information visée)* — avant de lire, des questions vous sont **fournies** et vous
essayez d'y répondre (au clavier, à la voix, ou dans votre tête). Chaque question est reliée au passage qui y répond ; une
question dont le passage est introuvable est écartée. Pendant la lecture, le passage est discrètement signalé ; après, la bonne
réponse s'affiche à côté de la vôtre.

**Rappel et révisions espacées** *(preuve élevée)* — texte masqué, vous écrivez ou dictez ce que vous avez retenu ; les idées
retrouvées apparaissent en vert, les idées oubliées en orange, avec un lien vers le passage. Des fiches de révision sont créées
à partir des questions vérifiées et reviennent à J+1, J+7 et J+30, selon vos réussites.

**Flux** — l'application s'ouvre sur un fil de défis tirés de vos propres fiches et questions : vous répondez de mémoire, à
l'écrit ou à la voix, vous touchez « Sûr » ou « Pas sûr », et le verdict arrive tout de suite à côté de la phrase du texte.
Un anneau du jour, une série de jours et des niveaux donnent envie de revenir, mais les points ne paient que l'effort de
rappel : lire, faire défiler ou passer du temps ne rapporte rien, et un rappel fait après un long délai rapporte plus. Si vous
n'avez encore aucune fiche, un bouton crée des défis sur ce que vous avez déjà lu, un document à la fois. Trois quêtes du jour
donnent chacune un objectif court qui correspond à une façon d'apprendre qui marche : chercher sans indice, parier juste sur ce
que l'on sait, réparer une erreur d'un autre jour, retrouver une idée après un long délai ; elles ne rapportent aucun point. Flux
s'adapte aussi à vous : à partir de vos propres habitudes, il repère quand vous décrochez (réponses manquées de suite, cartes
passées, séance plus longue que d'habitude), avance alors une idée que vous avez des chances de retrouver, et raccourcit la
manche pour qu'elle se termine bien, en le disant. Tout le jeu vit dans un fichier à part de la bibliothèque, et l'application
s'ouvre sur la bibliothèque si Flux ne démarre pas.

**Rappels de Flux** — au plus deux notifications par jour, programmées sur le téléphone : l'une à l'heure choisie dans
Réglages > Rappels, quand des idées sont à raviver, l'autre en soirée quand une série de jours est vraiment menacée (selon le
mode choisi). Jamais la nuit (de 22 h à 8 h au moins), jamais une fois l'objectif du jour atteint ni pendant une pause, moins
souvent si vous les ignorez, et chaque texte est calculé sur vos propres données. Chaque notification se quitte d'un
toucher : « Pas ce soir » ou « Plus de rappels ». Sur un téléphone qui restreint le travail en arrière-plan, un rappel peut
arriver en retard ou pas du tout (Samsung : Paramètres > Applications > Lectio > Batterie > Non restreinte).

**Écouter** — uniquement avec des voix naturelles : une voix neuronale du téléphone si elle est assez bonne, sinon un modèle
vocal téléchargé qui fonctionne hors ligne. Sans voix de qualité, l'audio reste désactivé : jamais de voix robotique. Phrase lue
surlignée, vitesse de 0,8× à 2×, lecture en arrière-plan, minuterie de mise en veille, retour de 10 ou 30 secondes, dictionnaire
de prononciation, survol audio. Chaque langue a sa voix : un texte anglais n'est jamais lu par une voix française. Quand la
traduction est affichée, la voix lit la traduction, avec la voix de cette langue.

**Lire sur grand écran** — avec la mise en page « Pages », une tablette tenue en largeur ou un grand écran déplié affiche deux
pages côte à côte, comme un livre ouvert ; on tourne les pages d'un toucher sur le bord ou d'un glissement. Les pages d'origine
d'un PDF s'affichent elles aussi par deux. Un réglage (« Deux pages côte à côte ») permet de les obtenir aussi en paysage sur un
grand téléphone, ou de ne jamais les afficher.

**Formules** — beaucoup de manuels en PDF dessinent leurs formules au lieu de les écrire : le texte du fichier a alors un trou à
chaque formule. Lectio retrouve leur place et y remet le morceau de la page d'origine, dans la phrase ou sur sa propre ligne :
la formule a exactement la forme que le livre lui donne, à la taille et à la couleur du texte, en thème clair comme en sombre.

**Traduire** — du français vers l'anglais et de l'anglais vers le français, au fil de la lecture : le texte d'origine, la
traduction, ou les deux (chaque paragraphe suivi de sa traduction), au choix pour chaque document ; un appui long sur un passage
en montre la traduction et le sens du mot touché (il n'existe qu'une fois la traduction activée au moins une fois : avant, le
texte se comporte comme toujours). La table des matières se lit dans la langue affichée : les titres qu'elle montre sont
traduits quand vous l'ouvrez, et ceux-là seulement. La traduction est faite par Claude dès que vous avez fourni une clé et votre
accord ; sans clé, par le modèle du téléphone s'il est installé, avec une qualité moindre, et l'écran le dit. Rien n'est traduit
en bloc : seulement ce que vous lisez et quelques pages d'avance, et la dépense, comptée pour chaque document, s'arrête pour
vous demander à chaque palier. Une traduction automatique peut contenir des erreurs : le texte d'origine fait foi.

**Tuteur** — dans le lecteur, le bouton en forme de toque ouvre un tuteur sur le passage affiché. Il vous questionne avant
d'expliquer : il cherche ce que vous avez compris, donne un indice plutôt que la réponse, et n'explique qu'après vos essais.
Deux façons de commencer (« Je ne comprends pas ce passage », « Vérifier que j'ai compris ») ou votre propre question. Il
répond avec Claude quand vous avez donné votre clé et votre accord ; rien n'est envoyé tant que vous n'avez pas écrit ou choisi
une entrée, et une conversation s'arrête à huit messages pour que son coût reste petit. Sans clé, ou si vous avez choisi « IA
sur le téléphone uniquement », c'est le modèle installé sur le téléphone qui répond : rien n'est envoyé, mais il mène ce
dialogue moins bien et l'écran le dit.

**Tuteur socratique** — sur la fiche d'un document, « Tuteur socratique » ouvre une autre façon de le travailler : le maîtriser
en dialoguant, chapitre par chapitre, sans le lire. Le tuteur a le chapitre sous les yeux, pas vous : il écrit d'abord le plan
des idées à maîtriser, vous amène chacune par une question, vous dit ce que le texte établit une fois que vous avez cherché,
puis vous le fait redire avec vos mots. L'écran montre où vous en êtes (« Idée 2 sur 5 », chapitres terminés), chaque
conversation est gardée et se reprend où elle a été laissée, sur ce téléphone ou sur un autre si vous synchronisez Lectio.
Seule l'IA en ligne (Claude) répond, avec votre clé et votre accord ; rien n'est envoyé avant « Commencer ce chapitre », et ce
que ce mode a coûté pour le document est affiché. Le dialogue peut se tenir à la voix : « Écouter » sous un message le fait lire
par la voix choisie dans l'application (ou toutes les réponses, avec « Lire les réponses à voix haute »), et le micro dicte votre
réponse dans le champ, où vous la relisez avant de l'envoyer. Vous pouvez aussi joindre une image à votre réponse : une
photo de votre feuille, une image du téléphone ou un dessin fait à l'écran, que le tuteur lit avant de juger. Pour un PDF, « Joindre les pages d'origine » donne au tuteur les
pages du chapitre telles que le livre les imprime, avec leurs figures et leurs formules : elles sont déposées chez Anthropic
au lieu de repartir à chaque message, Anthropic les efface au bout de 30 jours (elles sont déposées de nouveau si la
conversation reprend après), et la séance coûte alors plusieurs fois le prix du texte seul. Ce que dit
le tuteur vient d'une IA, qui peut se tromper sur le texte : le chapitre reste à une touche, dans le livre.

**Agrandir** — pincez le texte avec deux doigts : sa taille va de 80 % à 400 % et il est remis en page à la largeur de l'écran,
sans défilement de côté. Les mêmes réglages existent en boutons dans la feuille « Affichage ». Un toucher sur une image fait ce
qu'il a toujours fait (montrer les barres, tourner la page) ; le bouton « Agrandir l'image » placé sur l'image l'ouvre en grand.

**Progrès** — résultats aux quiz, rappels, révisions, documents terminés, régularité. La vitesse en mots par minute n'est jamais
affichée comme un score.

## Vie privée

Vos documents restent sur le téléphone, sauf si vous reliez votre compte Google pour la synchronisation : ils sont alors
aussi copiés dans un dossier « Lectio » de votre propre Google Drive, le seul endroit de votre Drive que l'application peut
voir, avec votre position de lecture, vos réglages, les traductions, les repères IA et les questions de l'IA pour vos
documents, vos conversations avec le tuteur socratique et les images que vous y avez jointes, et votre clé d'API. Ces copies ne sont pas chiffrées par un mot de passe : elles sont protégées par votre compte Google. La clé d'API y
est chiffrée, et ce qui l'ouvre n'est remis par Drive qu'à Lectio : elle n'est lisible ni dans Drive ni dans une copie du
dossier, mais qui entrerait dans votre compte Google pourrait la retrouver. Vous déconnecter, ou désinstaller l'application, ne les efface pas : supprimez le dossier
dans Drive. Pas de compte Lectio, pas de serveur de Lectio, pas de statistiques d'usage, pas de publicité. Les rappels sont
programmés sur le téléphone, sans serveur. Le réseau ne sert que lorsque vous le demandez : importer un lien, chercher la
couverture d'un livre (son ISBN, puis son titre et son auteur si le catalogue ne connaît pas cet ISBN ou si le livre n'en a
pas, sont envoyés au catalogue Open Library, et rien d'autre), télécharger
une voix ou un modèle, synchroniser avec votre Drive si vous l'avez relié, ou utiliser l'IA cloud si vous l'avez activée
vous-même (désactivée par défaut, avec votre propre clé). Les règles de confidentialité complètes sont sur
[le site de l'application](https://benidrissa.github.io/lectio/confidentialite.html).
Avec l'IA cloud, la traduction envoie à Anthropic le passage que vous lisez, avec le titre du document, celui de la section
et quelques lignes voisines pour le contexte ; ouvrir la table des matières pendant qu'une traduction est affichée envoie de
la même façon les titres qu'elle montre (et, avec « Traduire quelques pages d'avance », ceux de l'écran suivant) ; tant que le
texte d'origine est affiché, rien n'est envoyé, sauf le passage sur lequel vous appuyez longuement pour en demander la
traduction. Quand la voix lit la traduction, le passage qu'elle
prépare est envoyé de la même façon, y compris écran éteint, avec les quelques pages qui suivent si « Traduire quelques pages
d'avance » est activé. Le tuteur envoie le passage affiché, le titre du document
et celui de la section, et vos messages, seulement quand vous lui écrivez. Le tuteur socratique envoie le texte du chapitre que vous
travaillez, le titre du document, son auteur, sa table des matières et vos messages, à partir du moment où vous commencez
ce chapitre ; si vous avez choisi « Joindre les pages d'origine », les pages du chapitre, découpées dans le PDF, sont déposées
chez Anthropic à ce moment-là, sans les informations du fichier (titre, auteur, logiciel) ni les notes que vous y auriez
ajoutées dans une autre application ; elles y restent 30 jours, et y
sont déposées de nouveau si vous reprenez cette conversation plus tard. Une image jointe à une réponse est réduite et
débarrassée de ce qu'elle dit de sa prise (lieu, heure, appareil), puis déposée chez Anthropic de la même façon et gardée
avec le document ; la retirer ou recommencer le chapitre l'efface du téléphone aussitôt et de vos autres appareils à leur
synchronisation suivante (sauf si la même conversation s'y est poursuivie entre-temps : c'est alors elle qui est gardée, avec
ses images), mais pas de chez Anthropic avant les 30 jours. Les repères IA du survol envoient la page où vous
êtes, en entier (celle du livre pour un PDF, sinon un passage d'environ une page : elle peut dépasser ce que l'écran montre),
avec le titre de sa partie et la fin du paragraphe qui la précède, quand vous appuyez sur « Demander à l'IA » ; si vous
allumez leur mode automatique, ils envoient aussi, pendant le survol, la page suivante.

## Qui écrit les questions ?

Trois possibilités, toujours indiquées à l'écran :

1. **Règles automatiques, sans IA** — toujours disponibles, hors ligne : textes à compléter et questions construites à partir
   des phrases du document.
2. **IA sur le téléphone** — des modèles ouverts (Gemma, Qwen) téléchargés une fois ; vous pouvez en garder plusieurs et
   choisir à tout moment celui qui répond ; pour les téléphones récents.
3. **IA cloud** — facultative, uniquement avec votre accord explicite.

## Honnêteté scientifique

Chaque technique porte un badge « niveau de preuve » qui ouvre ses sources. L'application dit aussi ce que les études ne
montrent pas : le survol aide pour l'essentiel, pas pour les détails ; les pré-questions aident surtout à retenir ce sur quoi
elles portent ; la combinaison des trois techniques n'a jamais été testée telle quelle ; les études portent surtout sur des
étudiants et des textes courts, en anglais. Les durées et les intervalles affichés sont indicatifs.

## Construire depuis les sources

```bash
./gradlew :app:assembleDebug        # APK de test dans app/build/outputs/apk/debug/
./gradlew testDebugUnitTest         # tests
```

Il faut le JDK 17 et le SDK Android (plateforme 37). Le projet est découpé en modules : `core/model` (modèle et contrats),
`core/text`, `core/parsing` (EPUB, PDF, web), `core/coach` (suggestions, survol, preuves), `core/quiz` (questions, rappel),
`core/data` (stockage), `core/importer`, `core/speech` (voix et lecteur audio), `core/ai`, `core/ui`, les écrans dans
`feature/*`, et `app`. Voir [docs/decisions.md](docs/decisions.md) pour les choix de conception.

L'intégration continue (GitHub Actions) lance les tests, construit l'APK et exécute l'application sur des émulateurs Android 8
et Android 14.

## Licence

[GPL-3.0](LICENSE). Composants libres utilisés : sherpa-onnx et ONNX Runtime, espeak-ng, voix Piper, Kokoro et Pocket TTS
(Kyutai) (licences propres à chaque voix, affichées dans l'application), PdfBox-Android, Tesseract, LiteRT-LM, jsoup, OkHttp,
Apache Commons Compress, Zoomable (net.engawapg.lib, licence Apache-2.0, pour l'image ouverte en grand), AndroidX, Jetpack
Compose, Media3, Kotlin.

---

*In English:* Lectio is an Android reading app (interface in French) built on evidence-based reading techniques — skimming,
provided pre-questions, free recall and spaced reviews — each shown with its level of evidence and its limits. It reads EPUB,
PDF (with on-device OCR), web articles and text, speaks with natural voices only (system neural voices or offline models via
sherpa-onnx), works offline, and keeps documents on the phone. Free software under GPL-3.0.
