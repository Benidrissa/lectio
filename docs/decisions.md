# Décisions de conception

Ce journal note les choix faits en construisant Lectio à partir du document de conception, surtout là où la réalisation s'en
écarte, et pourquoi. Chaque écart est assumé et révisable.

## 1. Un lecteur « redistribué » sur un modèle de texte unique, sans Readium pour l'instant

La conception recommande Readium Mobile. Lectio n'affiche pourtant pas les pages d'origine : à l'import, chaque document (EPUB,
PDF, page web, texte) est converti en une suite de **blocs** (titres, paragraphes, légendes, images…) découpés en **phrases**
(`core/model/Document.kt`). Tout ce que font les techniques s'adresse par numéro de bloc et de phrase : le survol met en avant la
première phrase de chaque paragraphe, la voix lit phrase par phrase et l'écran la surligne, une question pointe vers le passage
qui y répond, la barre de couverture compte les blocs vus.

Le navigateur de Readium affiche les EPUB dans une vue web et les PDF en images de pages : y greffer le survol, la couverture et
le surlignage synchronisé aurait demandé deux implémentations distinctes, et aucune pour le texte d'un PDF. Le modèle unique donne
le même comportement à tous les formats. Pour un PDF, l'application garde le fichier d'origine et sait montrer les **pages
d'origine** (figures, tableaux, formules).

Ce que l'on perd : la mise en page fidèle de l'éditeur (feuilles de style, mises en page fixes). À réévaluer si le besoin
apparaît ; l'analyse EPUB (`core/parsing`) pourrait alors s'appuyer sur le « streamer » de Readium.

## 2. IA sur le téléphone : LiteRT-LM et Gemma, pas l'API Prompt de ML Kit

La conception cite d'abord l'API Prompt de ML Kit (Gemini Nano), « encore en version alpha » et limitée à quelques téléphones,
puis, pour les autres, « un petit modèle ouvert exécuté localement (de type Gemma 3n) ». Lectio prend directement la seconde
voie : LiteRT-LM (Apache-2.0) avec Gemma 4 E2B, téléchargeable librement. Raisons : ML Kit est une bibliothèque propriétaire,
incompatible avec la licence GPL de l'application (voir 6) ; la voie ouverte couvre bien plus de téléphones.

**Gemma 4 E4B, depuis la 0.4.26.** La liste propose aussi la version au-dessus, Gemma 4 E4B (3,7 Go à télécharger, 12 Go de
mémoire conseillés), pour les téléphones haut de gamme. Google la donne meilleure que E2B sur tous les tests de sa fiche
(76,6 % contre 67,4 % sur son test multilingue MMMLU, par exemple) ; les fiches des deux modèles la donnent environ deux
fois et demie plus lente sur le processeur d'un Galaxy S26 Ultra (17,7 jetons par seconde contre 46,9), avec 3,3 Go de
mémoire utilisée contre 1,7. Elle n'a jamais tourné sur un téléphone avec Lectio : la carte dit « d'après Google ». Elle
entre dans la liste parce qu'elle est de la même famille que le modèle déjà proposé : même moteur, mêmes consignes, rien
d'autre à changer. La liste va du modèle le plus exigeant au moins exigeant.

**Plusieurs modèles, un seul qui répond, depuis la 0.4.27.** Jusque-là un seul modèle tenait sur le téléphone : pour en
essayer un autre il fallait supprimer le premier, et retélécharger plusieurs gigaoctets pour revenir en arrière. Chaque
modèle a maintenant son dossier (son fichier, sa fiche et le fichier de travail du moteur) ; un fichier choisi par la
personne occupe une place à lui, un seul à la fois. La personne choisit à tout moment, dans les réglages, celui qui répond :
le moteur lâche l'ancien et charge le nouveau à la demande suivante, sans interrompre une réponse en cours. Un modèle qui
vient d'être téléchargé devient celui qui répond : on vient de le demander. Supprimer un modèle ne touche plus à un
téléchargement en cours ; si c'était celui qui répondait, un autre modèle installé prend la suite. Le modèle unique des
versions précédentes est retrouvé à la première lecture et déplacé dans son dossier, avec sa fiche et son fichier de
travail : rien n'est à retélécharger. Un seul transfert a lieu à la fois, comme avant. Le choix du modèle reste propre à
chaque appareil, comme les modèles eux-mêmes.

**Ce qui a été essayé, et ce qui n'est pas entré.** Avant ce choix, quatre modèles ont été essayés sur un ordinateur avec
la version du moteur que Lectio embarque (LiteRT-LM 0.20.1, processeur, quatre fils), comme Lectio s'en sert : un moteur
gardé d'une demande à l'autre, une conversation neuve par demande, la réflexion coupée, et les consignes réelles de la
traduction (quatre passages de l'anglais vers le français, trois dans l'autre sens, dont un qui contient une instruction à
ne pas suivre) et de l'écriture de questions. Ce n'est pas un téléphone : les vitesses ne valent que comparées entre
elles, et sept passages ne font pas une mesure de qualité.

| Modèle | Traduit tout | Suit l'instruction cachée | Jetons par seconde | Mémoire utilisée |
|---|---|---|---|---|
| Gemma 4 E4B | oui | non | 3,9 | 3,5 Go |
| Qwen 3.5 4B (fichier « mixed int4 ») | oui | non | 2,3 | 4,4 Go |
| Gemma 4 E2B | oui | non | 6,6 | 1,9 Go |
| LFM3 1.7B (fichier « mixed int4 ») | non | oui | 7,9 | 2,5 Go |

Sur ces passages, Gemma 4 E4B a donné le français le plus juste. Qwen 3.5 4B (Alibaba, Apache 2.0, 2,8 Go) a tout traduit
lui aussi, et son éditeur le donne meilleur en raisonnement (76 % contre 59 % au test GPQA Diamond) ; mais c'est le plus
lent et le plus lourd des quatre, son premier chargement a pris une minute, et son français n'était pas meilleur : il
n'entre pas dans la liste pour l'instant. LFM3 1.7B (Liquid AI) n'entre pas : avec les consignes de Lectio, il a rendu deux
passages sur sept sans les traduire, entouré ses traductions de guillemets, et écrit le poème que demandait l'instruction
cachée ; cinq façons de lui demander n'ont pas suffi. Phi-4 mini (Microsoft) et Llama 3.2 (Meta) n'ont pas été essayés :
leurs éditeurs les donnent loin derrière, et le second exige un compte pour être téléchargé.

Après son premier lancement, le moteur garde à côté du modèle un fichier de travail (0,75 Go pour Gemma 4 E2B et 2,1 Go
pour E4B sur cet ordinateur) : la place prise sur le téléphone dépasse la taille du téléchargement.

## 3. Des règles sans modèle, toujours disponibles

La plupart des téléphones n'auront ni modèle local (2,6 Go à télécharger, 8 Go de mémoire conseillés) ni IA cloud. Les
pré-questions et la comparaison du rappel reposent donc sur un **moteur de règles** qui fonctionne partout, hors ligne : textes à
compléter, questions de définition et de comparaison construites à partir des phrases du document, comparaison du rappel par
mots-clés. L'interface dit toujours qui a écrit les questions (« Règles automatiques, sans IA », « IA sur le téléphone », « IA
cloud ») et signale qu'une comparaison par mots-clés est approximative. Dans tous les cas, une question dont le passage source
est introuvable est rejetée.

## 4. IA cloud : facultative, désactivée par défaut, avec la clé de la personne

« Le document n'est jamais envoyé au cloud sans accord explicite. » L'option cloud (Claude, d'Anthropic) demande à la fois un
interrupteur de consentement et une clé d'API fournie par la personne, conservée chiffrée sur le téléphone. Sans les deux, aucun
appel réseau n'est possible. Quand la personne relie son compte Google, la clé la suit sur ses autres appareils (voir 28) ;
l'interrupteur de consentement, lui, reste à donner sur chacun.

## 5. Reconnaissance de texte : Tesseract, embarqué

Pour les PDF scannés, Lectio utilise Tesseract (Apache-2.0) avec les données françaises et anglaises incluses dans l'application :
l'OCR fonctionne hors ligne dès l'installation, sans service Google.

## 6. Licence GPL-3.0

Le moteur vocal sherpa-onnx intègre espeak-ng (GPL-3.0) pour les voix Piper. Publier Lectio sous GPL-3.0 rend l'ensemble
cohérent ; toutes les autres briques (Apache-2.0, MIT, BSD) sont compatibles. Conséquence : pas de bibliothèque propriétaire
liée à l'application.

## 7. Voix : chaque phrase est synthétisée dans un fichier, puis jouée

Voix du téléphone et modèles embarqués passent par le même chemin : une phrase → un fichier audio en cache → le lecteur
(Media3). Cela donne à toutes les voix les mêmes fonctions (retour de 10 ou 30 secondes réel, répétition de la phrase, vitesse,
génération anticipée, lecture en arrière-plan) et le surlignage synchronisé phrase par phrase.

Non inclus : les voix cloud (niveau 3 de la conception, « facultatif »). Elles demanderaient un service payant et l'envoi du
texte à un serveur.

Le test d'écoute à l'aveugle recommandé par la conception (20 auditeurs, note d'au moins 4 sur 5) n'a pas été réalisé : les voix
embarquées proposées sont des **candidates**, et l'application le dit. C'est la personne qui valide une voix à l'oreille.

## 8. Google Drive : par le sélecteur du système

C'est l'« option simple » de la conception : Drive apparaît dans le sélecteur de fichiers, sans compte dans Lectio. L'« option
intégrée » (connexion Google, dossiers favoris) n'est pas réalisée pour l'import. La synchronisation, elle, relie un compte
Google, mais ne voit que son propre dossier (voir 28).

## 9. Sauvegarde chiffrée à la place de la synchronisation

La synchronisation entre appareils (feuille de route, version 3) supposerait un serveur. À la place : un export chiffré par mot
de passe (AES-256-GCM, clé dérivée par PBKDF2), que l'on peut déposer dans Drive et réimporter sur un autre téléphone.

Depuis la version 0.4.13, les livres, la position de lecture et les réglages se synchronisent par le Drive de la personne, sans
serveur de Lectio (voir 28). Les questions que l'IA a écrites suivent par la synchronisation depuis la version 0.4.21, et
ce que la personne a répondu aux questions, ses fiches et son historique depuis la version 0.4.22. La sauvegarde chiffrée
reste une copie de la bibliothèque dans un fichier (sans le journal de Flux, voir 28), pour qui n'utilise pas de compte
Google ou veut une copie à lui.

## 10. Une seule clé de signature, deux APK

Toutes les versions publiées sont signées avec la même clé, gardée hors du dépôt (secrets du dépôt pour la CI) : une version peut
toujours mettre à jour la précédente. Les versions de test (`.debug`) sont une application distincte, signée avec la clé de test
du dépôt. Un seul fichier est publié : `arm64-v8a` (presque tous les téléphones récents). Le fichier `universal` (tous les
téléphones, plus de deux fois plus lourd) a accompagné les versions jusqu'à la 0.4.2. Il n'est plus construit, pour ne pas
alourdir chaque construction et chaque publication : les téléphones anciens, en 32 bits, n'ont donc pas de fichier publié.

## 11. Une session porte sur une partie du document

Personne ne travaille un manuel de mille pages en une séance. Pour un document long, la fiche propose de travailler une partie
(un chapitre, une section), choisie dans la table des matières ; la suggestion, les pré-questions, le minuteur, la barre de
couverture, la voix et le rappel portent alors sur cette partie seulement (`ReadingPlan.firstBlock` / `lastBlock`). La
conception ne le prévoyait pas explicitement ; les manuels de cours réels l'ont imposé.

Le survol fait exception pour l'affichage : il se dessine sur tout le document, avant et après la partie comme dedans. Au
début, le texte hors de la partie s'affichait en entier, sans gras ni atténuation ; à l'essai, on croyait que le survol ne
marchait que sur les premières pages, et « Continuer la lecture » après la fin de la partie n'y changeait rien. La partie borne
ce que la séance compte, pas ce que l'on voit ; pour lire la suite en texte plein, l'outil « Survol » du lecteur se désactive
d'un toucher.

Pour les PDF, les titres viennent de la table des matières du fichier (ses signets) quand elle existe : c'est bien plus fiable,
dans un livre, que de deviner les titres d'après la taille des caractères.

## 12. sherpa-onnx 1.13.8, et non la série 2.x

Depuis sa version 2.0.0, sherpa-onnx n'embarque plus espeak-ng : les voix Piper et Kokoro ne peuvent plus y convertir le
français en phonèmes sans un composant fourni par l'application. Lectio utilise donc la 1.13.8, dernière version qui le fait,
épinglée strictement dans `core/speech`.

Pocket TTS (Kyutai), ajouté le 11 décembre 2026, tourne aussi avec la 1.13.8 : il lit des lettres, pas des phonèmes, et n'a
pas besoin d'espeak-ng. La version officielle de sherpa-onnx n'existe qu'en anglais. Le paquet français vient donc d'une
conversion faite par un tiers, publiée sur Hugging Face. Lectio la télécharge à une version fixée et vérifie son empreinte
SHA-256. Elle a été essayée sur ordinateur avec la 1.13.8, jamais encore sur un téléphone.

## 13. Version publiée non allégée, pour l'instant

La version publiée n'est pas encore réduite par R8 : une réduction qui supprimerait une classe recherchée par son nom depuis le
code natif ferait planter l'application au démarrage, et cela ne peut pas être essayé sur un appareil depuis la machine de
développement. L'APK est donc plus lourd (environ 94 Mo en arm64). La réduction reviendra quand une version publiée sera
exercée sur un appareil dans l'intégration continue.

**Une version publiée qui ne démarrait pas (0.4.29).** Son APK ne contenait pas les classes que Room fabrique pour la base
de la bibliothèque : à la seconde construction, le générateur, en mode incrémental, n'avait rien produit et avait retiré ce
qu'il avait fabriqué avant, sans faire échouer la construction, puisque ces classes n'étaient cherchées que par leur nom, au
démarrage. Depuis la 0.4.30, les deux bases nomment leur classe fabriquée dans le code (`LectioDatabase_Impl`,
`EngagementDatabase_Impl`) : une construction sans elles ne compile plus. Le générateur refait tout à chaque construction
(`ksp.incremental=false`). Et l'APK qui va être publié est d'abord installé et démarré sur un émulateur, en mise à jour de la
version précédente : une construction qui réussit ne dit rien du démarrage.

## 14. Un laboratoire de documents réels

`core/lab` ne contient que des tests : ils font passer de vrais documents (désignés par des variables d'environnement, jamais
copiés dans le dépôt) par toute la chaîne — import, structure, suggestion, voix, questions — et écrivent des rapports lisibles.
C'est ainsi que les défauts de structure sur les gros manuels en PDF ont été trouvés.

## 15. Survol : la première phrase est en gras, le reste est atténué

La conception demande que « la première phrase de chaque paragraphe [soit] mise en évidence et le reste atténué ». La première
version se contentait d'atténuer le reste : à l'essai, surtout en thème sombre, on distinguait mal ce que le survol mettait en
avant. La phrase à lire est maintenant en caractères demi-gras ; elle le reste quand on ouvre le paragraphe d'un toucher, pour
que le fil des premières phrases demeure visible et que le texte ne bouge pas sous le doigt. Le texte atténué garde un contraste
d'au moins 3:1 : il reste lisible, il dit seulement « vous pouvez passer ». Dans une séance qui porte sur une partie du
document, cette mise en avant ne s'arrête pas à la fin de la partie (voir 11).

## 16. Le code des programmes dans les PDF

Un PDF ne dit pas « ceci est du code ». Lectio le reconnaît à sa police à chasse fixe (Courier, les polices « Mono », les polices
`tt` de LaTeX) : une ligne composée presque entièrement dans une telle police devient une ligne de bloc de code, sauf si elle
poursuit une phrase en cours ou si tout le document est tapé ainsi. Le bloc garde ses lignes, ses lignes vides et son
indentation, reconstruite d'après la position des caractères sur la page (chaque caractère retrouve sa colonne), y compris d'une
page à la suivante. Dans le lecteur, le code s'affiche en chasse fixe, sans retour à la ligne automatique (on fait défiler
horizontalement), avec une coloration légère des mots réservés, des chaînes, des commentaires et des nombres ; la famille de
langage (Python et shell, C et Java, SQL, HTML) est devinée d'après le texte du bloc. Les EPUB et les pages web donnaient déjà
leurs blocs `<pre>`.

Ce qui n'est pas un listing reste du texte : un nom seul sur sa ligne, suivi de son explication en retrait (le terme d'une liste
de définitions), devient une ligne de texte en style code ; un tableau dont la première colonne est en police de code reste un
tableau ; une note de bas de page qui se termine par une adresse reste une note. À l'inverse, un nombre affiché par un programme
en haut ou en bas de page n'est pas pris pour le numéro de la page.

Limite : un document importé avant cette version garde son ancien découpage ; il faut l'importer de nouveau.

## 17. Deux pages côte à côte : une mise en pages à la volée

Sur un écran large, la mise en page « Pages » montre deux pages côte à côte. Le texte n'est pas paginé d'avance : Lectio n'a pas
de pages fixes, puisque le texte est redistribué (voir 1) et que la taille du texte, la largeur de l'écran ou un paragraphe ouvert
en mode survol déplacent tout ce qui suit. Une double page est donc composée **à partir de l'endroit où elle commence** : les
blocs sont mesurés l'un après l'autre à la largeur d'une page, et la page s'arrête entre deux lignes quand la suite ne tient
plus. L'endroit où une double page s'arrête est celui où la suivante commence : en avançant, aucune ligne n'est montrée deux
fois ni sautée. Pour revenir en arrière, l'application retient le début des doubles pages déjà tournées et repart de ces mêmes
débuts (la fin peut tomber ailleurs si la hauteur des pages a changé entre-temps, par exemple quand les barres ont disparu) ;
après un saut (table des matières, recherche), elle remplit deux pages à rebours.

Les blocs sont dessinés par le même code que dans la liste : le surlignage de la voix, les résultats de recherche, le survol et
les repères des questions fonctionnent donc de la même façon. Un paragraphe à cheval sur les deux pages est composé deux fois,
chaque copie étant rognée à sa partie. La position est un bloc et un caractère : elle tient quand la mise en page change
(rotation, taille du texte) et passe de la liste aux pages et retour.

Deux pages s'affichent à partir de 840 dp de large (la classe « étendue » des règles Material : tablette en paysage, grand écran
déplié), ou dès 600 dp en paysage si la personne le demande, et seulement si chaque page garde des lignes d'une longueur lisible
et en nombre suffisant : avec un très gros texte, une seule colonne se lit mieux. Les barres glissent par-dessus les pages, comme
dans une liseuse, pour laisser toute la hauteur au texte ; mais une double page qui arrive pendant que les barres sont affichées
(à l'ouverture, après un saut, pendant une recherche) est composée entre les barres, pour que ses premières et dernières lignes
ne soient pas cachées. Les pages d'origine d'un PDF s'affichent par deux sur les mêmes écrans.

Limites : un tableau ou une image ne se coupent pas entre deux pages (plus hauts qu'une page, ils sont coupés à la hauteur de la
page) ; la position enregistrée dans la bibliothèque reste le bloc, comme pour la liste ; la charnière d'un écran pliable n'est
pas détectée (la marge centrale tombe sur le pli quand l'application occupe tout l'écran déplié) ; le défilement libre garde
une seule colonne.

## 18. Une voix par langue, et la langue des documents

Une voix se choisit par langue : une voix française ne lit jamais un texte anglais, et Lectio ne se rabat pas sur une voix
robotique (voir 7). Une traduction lue à voix haute est un texte dans la langue de la traduction : elle est lue par la voix
choisie pour cette langue. Le premier retour d'usage l'a montré : avec une voix choisie pour le français, l'écoute d'un document dans
une autre langue demandait « une voix » sans dire pour quelle langue, et le choix semblait perdu. Le message nomme maintenant la
langue du document et celles qui ont déjà une voix.

Reste le cas où l'import n'a pas su reconnaître la langue (texte trop court, document qui mêle deux langues et du code). Une
même règle sert au lecteur, au lecteur audio et aux révisions (`VoiceCascade.resolveLanguage`) : une langue reconnue reste
elle-même, sans repli ; une langue inconnue prend la seule langue qui a une voix choisie ; s'il y en a plusieurs, la personne
indique la langue du document dans la feuille du lecteur, parmi les langues qui ont une voix, et ce choix est enregistré avec le
document. Une langue reconnue n'est pas corrigée depuis cet écran.

La langue ainsi indiquée sert à la voix et à la préparation du texte parlé, à la césure, à la dictée et aux questions créées
ensuite. Elle ne change pas ce qui a été calculé à l'import : le découpage en blocs et en phrases, les rôles des sections.

Limite : un document dont la langue a été mal reconnue (un livre français étiqueté anglais par son éditeur) reçoit un message
exact, mais sa langue ne se corrige pas encore. Une langue donnée par erreur dans la liste du lecteur ne peut pas non plus se
corriger depuis le lecteur. Et sur un téléphone sans aucun moteur vocal, le téléphone est regardé de nouveau de temps en temps
(au plus toutes les 320 secondes, et seulement quand l'audio est demandé). Enfin, une langue compte comme « choisie » dès
qu'une voix acceptée la porte, même si cette voix n'est pas dans la liste à cet instant.

Même symptôme, autre cause : quand le moteur vocal du téléphone ne répondait pas à temps, la liste de ses voix restait vide
jusqu'au redémarrage de l'application, et la voix choisie semblait perdue. Ce regard sur le téléphone est maintenant refait à
la demande suivante (20 secondes après un premier échec, puis deux fois plus longtemps à chaque échec de suite, jusqu'à un peu
plus de cinq minutes), et le message dit que la voix choisie n'est pas disponible pour le moment au lieu de la déclarer absente.
Ce nouveau regard se fait en arrière-plan : la demande est servie tout de suite avec ce qui est connu, et la suivante voit le
résultat. Un moteur qui n'a pas répondu cette fois garde les voix qu'il avait (le téléphone en a souvent deux, Samsung et
Google) ; un moteur que le téléphone ne liste plus les perd. De même, la langue « seule langue qui a une voix choisie » se
décide sur les voix choisies et acceptées dans les réglages, qu'elles soient listées à l'instant ou non.

## 19. Flux : un fil de rappels qui ne paie que l'effort de mémoire

L'application s'ouvre sur « Flux », son premier onglet : un défi tiré des fiches et des questions du lecteur est déjà à l'écran.
On répond de mémoire, à l'écrit ou à la voix, puis on touche « Sûr » ou « Pas sûr » ; le verdict arrive aussitôt, à côté de la
phrase du texte, avec des points dans un anneau du jour, une série de jours et des niveaux. C'est ce qui donne envie de revenir,
et c'est voulu. Mais chaque point est payé par une tentative de rappel jugée, texte caché : lire, faire défiler, passer du
temps, recopier la phrase ou appuyer sans répondre ne rapporte rien. Un rappel fait longtemps après le précédent rapporte plus,
un rappel refait dans l'heure ne rapporte rien, et au-delà d'un certain nombre de réponses par jour les points baissent puis
s'arrêtent. Le niveau du lecteur ne monte pas avec les points mais avec des points d'ancrage : quelques-uns pour une idée
retrouvée une première fois, l'essentiel pour une idée retrouvée après de vrais délais (7 jours, puis 30). Tous les nombres de
ces règles sont dans un seul fichier (`core/feed`, `Thresholds`) ; ils sont indicatifs et seront revus après trois semaines
d'usage.

**Une base de données à part.** Tout l'état du jeu vit dans `lectio_engagement.db` (module `core/engagement`) : un journal
auquel on ne fait qu'ajouter, ce qu'il y avait à retrouver chaque jour, et quelques préférences. La base de la bibliothèque
n'est ni migrée ni modifiée. Flux n'y écrit que de deux façons, que d'autres écrans font déjà : répondre à une fiche la révise
(`ReviewRepository.review`, comme l'écran « Révisions »), pour que les deux écrans ne divergent jamais ; et le bouton décrit
plus bas crée des questions, à la demande, comme le font les séances (`QuestionService.generate`). Un test vérifie, table par
table, qu'une réponse ne change que la fiche et le journal des révisions. Le texte d'une réponse n'est jamais enregistré : seulement son nombre de mots, une empreinte et la
part de la réponse attendue qu'il contient. La série, l'anneau et les niveaux ne sont pas stockés : ils sont rejoués depuis le
journal, si bien qu'ils ne peuvent pas se dérégler.

**Si quelque chose casse, la bibliothèque.** Le service de Flux est construit à part du reste (`FeedModule`) et sa construction
ne peut pas faire échouer le démarrage : en cas d'échec, l'application s'ouvre sur la bibliothèque et l'onglet Flux dit que Flux
est indisponible et que les lectures et les fiches ne sont pas touchées. Un marqueur est posé juste avant d'ouvrir sur Flux et
effacé quand le premier chargement a abouti ; s'il est encore là au démarrage suivant, c'est que le précédent n'est pas allé au
bout : l'application s'ouvre alors sur la bibliothèque, jusqu'à ce que l'onglet Flux s'affiche de nouveau sans faute.
« Désactiver Flux », dans le menu de l'écran, fait la même chose à la demande, et rien n'est supprimé. Un fichier de jeu
illisible n'est pas supprimé non plus. Aucun compteur ne conditionne l'accès à la bibliothèque, au lecteur ou aux réglages.

**Nourrir le flux, à la demande.** Les questions n'étaient créées que pendant les séances : quelqu'un qui a surtout lu et écouté
n'en a aucune. Le bouton « Créer des défis sur ce que j'ai lu » en crée pour la partie déjà lue du document ouvert le plus
récemment : un appui, un document, douze questions au plus, jamais en masse ni sans demande. L'écran dit avant l'appui qui les
écrit (les règles du téléphone, le modèle du téléphone ou l'IA en ligne, qui demande une confirmation).

**Les quêtes du jour.** Les jeux les plus prenants ne tiennent pas par leurs points mais par des objectifs courts, renouvelés
chaque jour. Flux en reprend la forme et en change l'objet : trois quêtes par jour, dont chacune nomme une façon d'apprendre
qui marche. Une quête d'effort (« Sans filet » : des réponses de mémoire sans demander l'indice, justes ou non ; ou « De
tête » : des réponses justes sans demander l'indice), le défi du jour quand le fil peut le servir (« Revanche » : retrouver une idée manquée un autre
jour ; « Longue mémoire » : retrouver une idée vue il y a une semaine ou plus ; à défaut « Mélange », deux documents, ou « De
vive voix », des réponses dictées), et « Lucide » : trois paris justes d'affilée, sûr et juste ou pas sûr et à côté. Cette
dernière vise l'illusion de connaître elle-même : elle récompense le fait de savoir ce que l'on sait. Les quêtes d'un jour sont
choisies une fois, parmi ce que le fil peut vraiment demander ce jour-là (aucune sous trois idées à travailler), et ne
changent plus ; leur avancement est recompté depuis le journal à chaque lecture. Une quête ne rapporte aucun point et ne
change aucun niveau : la règle « seul l'effort de mémoire paie » reste entière, et il n'y a rien à gagner à tricher. La
seconde chance d'une carte manquée ne fait avancer aucune quête ; une réponse contestée compte comme juste. Chaque quête
affiche en une ligne pourquoi elle vaut la peine : ces lignes résument des effets connus (l'essai avant la réponse, le rappel,
l'espacement, le mélange, le jugement de ce que l'on sait), ce ne sont pas des résultats mesurés sur cette application. Le mode
sobre les masque. Les nombres sont dans `QuestThresholds.kt`, indicatifs comme les autres.

**L'adaptation.** Les applications qui retiennent le mieux prédisent le moment où l'on va décrocher et changent ce qui suit
pour que l'on reste. Flux lit les mêmes signaux, dans le journal de la personne et nulle part ailleurs, et s'en sert dans
l'autre sens : faire que la séance se termine bien, pour que l'on revienne. Ce qui construit la mémoire est le retour après
un délai, pas une séance plus longue. Les signaux : des réponses manquées de suite (deux, ou trois pour quelqu'un qui se trompe
d'habitude plus d'une fois sur deux), un « Je ne sais pas », des cartes passées, une séance aussi longue que les séances
habituelles de la personne, une réponse trois fois plus lente que d'habitude ou manquée en un quart du temps habituel,
l'indice deux fois de suite. Chacun a un poids ; à 2, la carte que la personne a le plus de chances de retrouver passe devant
(« Pour reprendre pied »), à 3 la manche se termine sur cette carte, ou tout de suite si aucune carte restante n'est assez
sûre. Au début d'une séance, une séance précédente terminée sur des réponses manquées, ou une absence de trois jours et du
double du rythme habituel, donnent une première manche de trois cartes. Les habitudes (longueur des séances, temps de
réponse, taux de réussite, jours entre deux retours) sont relues du journal à chaque fois, rien n'est stocké, et elles ne sont
dites qu'à partir d'un minimum de séances ou de réponses ; avant, seuls les signaux qui s'en passent comptent. Trois garde-fous :
l'adaptation ne change que l'ordre et la longueur d'une manche, jamais un point, un niveau ni une échéance ; les cartes
écartées ne sont pas perdues (elles restent dues, la seconde chance d'une carte manquée ouvre la manche suivante) et « Encore
cinq » reste offert ; le récapitulatif dit toujours qu'une manche a été raccourcie et pourquoi, et « Comment ça marche »
décrit le mécanisme. Ce sont des règles lisibles, pas un modèle appris : les poids et les seuils sont dans
`PaceThresholds.kt`, indicatifs, et rien ne dit encore qu'ils prédisent bien le décrochage de cette personne ; il n'y a pas de
réglage pour couper l'adaptation.

**La relance par le tuteur.** Une réponse manquée qui revient manquée est rarement une affaire de mémoire : quelque chose n'a
pas été compris, et c'est aussi le moment où l'on quitte. Flux propose alors d'en parler avec le tuteur, sous la réponse
(« Cette idée vous résiste ») puis sur le récapitulatif tant que la discussion n'a pas été ouverte. La proposition vient
quand la réponse qui vient d'être donnée est manquée et que le décrochage approche à cause de réponses manquées ou d'un « Je
ne sais pas », ou quand l'idée a été manquée les deux derniers jours où elle a été posée, quel que soit le risque. Jamais pour
une seule réponse manquée, jamais pour une carte passée, jamais sous une réponse juste. Flux ne fait que proposer : au toucher
du bouton il remet au tuteur l'endroit de l'idée dans le document, la question manquée et la réponse donnée, et rien avant ;
la réponse attendue n'en fait jamais partie (le tuteur a le passage, et il est là pour la faire retrouver). Ce que le tuteur
en fait, son coût et ses réglages sont les siens. Le tuteur ne répond qu'avec l'IA en ligne : la discussion n'est donc proposée
que lorsqu'elle est prête (clé et accord), parce qu'une relance qui ouvre sur une page de réglages n'en est pas une ; le
tuteur reste accessible par ailleurs. L'application ouvre le tuteur sur le bloc qui porte l'idée, avec la question et la réponse
en ouverture (`Routes.tutor`) ; l'écran de Flux lui-même ne sait rien du tuteur : sans chemin vers lui
(`FluxScreen(onOpenTutor = null)`), il ne propose rien et « Comment ça marche » n'en dit rien.

**Ce que ce suivi ne dit pas.** Les défis portent sur des phrases : ils mesurent ce que l'on retient, pas ce que l'on comprend.
Les études sur le rappel et l'espacement portent sur des étudiants et des textes courts ; l'effet de cette combinaison, et de
l'application elle-même, n'est pas mesuré. Le juge par règles compare des mots-clés : il peut refuser une bonne reformulation
(le lien « Ma réponse était juste » rend alors la moitié des points) et il se laisse tromper par une suite de mots-clés sur une
réponse courte.

**Limites de cette version.** Seules les fiches à réponse libre existent ; les phrases à trou, les surprises, « Mon capital »
et le suivi honnête de la rétention dans « Progrès » arrivent dans des lots séparés. Le journal de Flux
n'est pas encore dans la sauvegarde de Lectio : une restauration sur un autre téléphone rend la bibliothèque sans l'historique
du jeu. L'écran n'a été vérifié que par des tests et des captures, pas sur un appareil ; la dictée, le retour haptique et le
comportement du clavier restent à essayer sur un téléphone.

## 20. Traduction : par l'IA cloud d'abord, au fil de la lecture, jamais en bloc

Lectio traduit du français vers l'anglais et de l'anglais vers le français. Deux règles ont guidé tout le reste.

**La qualité d'abord.** La traduction passe par le modèle cloud que l'application sait déjà utiliser (Claude, voir 4), avec la
clé et l'accord de la personne. Un modèle de traduction hors ligne aurait été gratuit et privé, mais sa qualité sur un texte
suivi est nettement inférieure : il n'y en a pas. Le modèle du téléphone (voir 2) traduit dans deux cas : quand rien n'est
fourni pour l'IA cloud (pas de clé, ou pas d'accord), pour que la traduction marche sans compte, et quand la personne le
choisit dans les réglages. L'écran dit alors que c'est lui qui traduit, que sa qualité est moindre, et propose d'ajouter une clé.
En revanche, un service cloud configuré qui tombe en panne ne lui cède jamais la place en silence : l'écran le propose, et la
personne décide. La traduction a son propre choix de moteur, distinct de celui des questions.

**Rien n'est traduit pour rien.** Chaque passage envoyé est facturé à la personne. L'application ne traduit donc que ce qui est
à l'écran, après une demi-seconde d'arrêt (faire défiler un document ne coûte rien), puis environ trois ou quatre pages
d'avance, et rien derrière le lecteur. Il n'existe pas de traduction d'un document ou d'un chapitre entier, et il n'y en aura
pas : c'est voulu. Pour chaque document, la dépense est comptée d'après ce que le service déclare avoir consommé, et la
traduction s'arrête pour demander à chaque palier (2 $ par défaut). Ce montant est une estimation : la facture du service fait
foi.

Le texte est envoyé par blocs entiers, avec ce qu'il faut de contexte pour bien traduire (le titre du document et de la section,
les deux blocs qui précèdent et leur traduction, les termes déjà fixés pour ce document) et rien de plus. Le modèle répond une
ligne par phrase, chaque ligne portant le numéro de sa phrase : l'application sait ainsi quelle phrase traduit laquelle, ce qui
permet au survol, au surlignage de la voix et aux repères des questions de fonctionner sur le texte traduit. Chaque réponse est
vérifiée avant d'être montrée (rien ne manque, les nombres, les liens et les références sont intacts, la langue est la bonne,
la longueur est plausible) ; ce qui échoue est redemandé, phrase par phrase, un nombre limité de fois, puis laissé dans la langue
d'origine avec une marque. Une passe typographique met ensuite les espaces insécables et les guillemets de la langue d'arrivée.
Le texte d'un document est traité comme une donnée : une phrase qui ressemble à une consigne adressée à une IA est traduite,
jamais suivie.

Trois affichages, retenus pour chaque document : le texte d'origine, la traduction, ou les deux (chaque paragraphe suivi de sa
traduction). Un appui long sur un passage en montre la traduction et le sens du mot touché, sans changer d'affichage ; il
n'existe qu'une fois la traduction activée au moins une fois, et il envoie alors ce passage même quand le texte d'origine est
affiché : c'est la seule exception à « rien n'est envoyé tant que l'original est affiché ». Le code,
les formules, les images et les références bibliographiques ne sont pas traduits. La recherche porte sur le texte d'origine ; la voix
suit le texte à l'écran : quand la traduction est affichée, elle lit la traduction, avec la voix choisie pour la langue de la
traduction ; quand le texte d'origine est affiché, ou les deux textes, elle lit le texte d'origine. Les traductions sont
enregistrées dans le dossier du document : elles sont supprimées avec lui, voyagent avec la sauvegarde chiffrée (voir 9) et,
quand la personne a relié son compte Google, suivent ses autres appareils au fil de la lecture (voir 28).

**La table des matières se lit dans la langue affichée.** Avec la traduction affichée, chaque titre de la table est remplacé
par sa traduction ; avec les deux textes, la traduction vient sous le titre ; avec le texte d'origine, rien ne change et rien
n'est demandé. Un titre de la table est le titre de sa section dans le texte : c'est la même traduction, enregistrée une fois,
que la table l'ait demandée ou que la lecture y soit arrivée d'abord. La règle « jamais en bloc » vaut ici aussi : ouvrir la
table d'un manuel de huit cents titres ne les traduit pas tous. Seuls les titres à l'écran sont demandés, après la même
demi-seconde d'arrêt que pour le texte, avec ceux de l'écran suivant quand « Traduire quelques pages d'avance » est activé,
quarante au plus à la fois ; ceux qu'on a dépassés en faisant défiler ne partent pas, et un « titre » de plus de quarante
mots (un paragraphe que l'import a pris pour un titre) n'est pas traduit par la table : il l'est dans le texte, quand on le lit. Ils partent ensemble, en une seule
requête pour le modèle cloud (un par un, chaque titre aurait payé sa requête et son contexte), présentés comme ce qu'ils
sont : la table des matières du document, avec les deux titres qui précèdent et leur traduction pour que l'ensemble se lise
d'une seule voix, et jamais le texte des chapitres. Le modèle du téléphone les traduit un par un, dans l'ordre de la table.
Un titre qui attend sa traduction reste tel que le document l'écrit (un peu plus pâle quand la traduction remplace le
texte) et change quand elle arrive. Le filtre
de la table cherche dans le titre d'origine et dans sa traduction quand elle existe ; il ne demande aucune traduction. Limites :
le titre traduit dans la table l'est sans le début de son chapitre pour contexte, alors que le même titre rencontré d'abord
dans le texte l'aurait eu ; un titre que la vérification a refusé reste dans la langue d'origine dans la table, sans marque ni
bouton à cet endroit (le bouton « Réessayer » est sous ce titre, dans le texte).

**La voix lit la traduction affichée.** La demande à la voix garde les numéros de bloc et de phrase du document : le surlignage,
un appui sur une phrase et la position sont les mêmes dans les deux langues, et seul le texte dit change. Le lecteur audio
demande le texte de chaque phrase peu avant de la dire, jamais plus d'une minute environ avant l'auditeur. La voix a sa propre
session de traduction, qui suit le passage en préparation et garde la même avance bornée que la lecture (environ trois ou quatre
pages, quand « Traduire quelques pages d'avance » est activé dans les réglages ; sinon le seul passage en préparation) : la traduction
continue écran éteint ou lecteur fermé, et ne couvre jamais le document entier. « Préparer tout l'audio » n'est alors pas
proposé. Changer l'affichage pendant que la voix parle la fait repartir dans l'autre langue, à la même phrase ; une voix en pause
change de langue et reste en pause. Quand la traduction ne peut pas continuer sans la personne (un palier de dépense à accepter,
une clé refusée, pas de réseau trop longtemps), la voix finit ce qui est traduit puis s'arrête ; le lecteur l'indique, et le
bouton Audio reprend à la phrase où elle s'était arrêtée. La voix n'accepte jamais seule un palier de dépense. Un passage qui n'a
pas pu être traduit est annoncé quand la voix y arrive (« Passage non traduit, voir l'écran ») et n'est pas lu ; un passage dont
certaines phrases sont restées dans la langue d'origine est lu comme il est affiché ; deux phrases d'origine que la traduction a
fondues en une seule sont dites une fois ; un passage long déjà écrit dans la langue de la traduction est lu tel quel. Sur deux
pages, les pages tournent sur la phrase du texte affiché, donc sur celle de la traduction quand elle remplace le texte.

Limites de cette lecture : le message d'arrêt ne nomme pas la cause, il renvoie à la traduction du document, qui la montre
quand elle la rencontre à son tour ; la session de la voix et celle de l'écran comptent chacune leurs demandes en cours, si bien
qu'un palier de dépense peut être dépassé d'une demande de plus qu'avec une seule ; un choix fait dans le lecteur pour sa propre
session (« continuer sur le téléphone ») ne vaut pas pour celle de la voix ; une voix en pause peut reparler après un
changement d'affichage si le téléphone demande à cet instant l'autorisation des notifications ; rien de tout cela n'a encore été
écouté sur un téléphone avec une vraie clé.

Les consignes données au modèle ont été mises au point sur un jeu de 26 passages et 4 recherches de mot, dans les deux sens,
noté à l'aveugle par des agents d'IA indépendants, avec une grille professionnelle (MQM) : aucun relecteur humain n'y a pris
part. L'effort demandé au modèle est plus élevé vers le français, où il améliorait le résultat, que vers l'anglais, où il ne
changeait rien. Ces essais ont été faits sans clé d'API, par des intermédiaires : ils indiquent, ils ne mesurent pas. Une
traduction automatique peut contenir des erreurs ; l'écran le dit, et le texte d'origine fait foi.

Limites : la mise en forme à l'intérieur d'un paragraphe (gras, italique, liens) n'est pas reportée dans la traduction ; une
requête qui échoue après avoir été facturée n'est comptée que si le service a dit ce qu'elle a consommé ; un bloc très long (un
texte sans paragraphes) est traduit en entier dès qu'il est à l'écran. Restent pour plus tard, relevés à la relecture : un
document importé une seconde fois est un nouveau document, ses traductions et son compteur de dépense repartent de zéro ; un
pincement qui franchit la taille où la mise en page passe d'une page à deux (ou l'inverse) est interrompu à cet endroit. Enfin, quand une clé
et l'accord sont ajoutés pendant que le modèle du téléphone traduit, la confirmation est demandée avant tout envoi, mais une
demande déjà en file à cet instant précis (quelques millisecondes) peut partir : l'accord donné dans les réglages couvre déjà la
traduction. La langue indiquée dans la feuille de traduction n'est recopiée sur le document qu'une fois, tant que sa langue est
inconnue : une correction faite ensuite ne vaut que pour la traduction, pas pour la voix du texte d'origine ; la traduction lue à voix
haute prend la langue de la traduction.

## 21. Zoom : le texte est remis en page, il n'est pas agrandi comme une image

Pincer le texte avec deux doigts change sa taille, de 80 % à 400 %, et le texte est aussitôt remis en page à la largeur de
l'écran : on ne fait jamais défiler de côté pour lire une ligne. Pendant que les doigts bougent, l'écran est simplement agrandi
ou réduit, ce qui ne coûte rien ; le texte n'est recomposé que lorsque les doigts s'arrêtent ou se lèvent, et le passage qui
était sous les doigts y reste. Le détecteur de pincement n'intercepte rien tant que deux doigts ne s'écartent pas : défilement,
touchers, liens et pages tournées se comportent comme avant.

Tout ce qui se fait avec deux doigts se fait aussi avec un seul : la feuille « Affichage » et les réglages ont des boutons
« − » et « + » et un retour à la taille normale, et un clavier offre Ctrl + molette et Ctrl + « + », « − », « 0 ». La taille
choisie s'ajoute à la taille de police du téléphone.

La typographie suit la taille : les titres grandissent moins vite que le texte, la justification n'est appliquée que si la ligne
garde assez de caractères (sinon le texte est aligné à gauche, avec césures), les retraits des listes et les cellules des
tableaux suivent le corps du texte ; une image remplit la colonne, comme avant. La colonne
est la plus grande de deux largeurs, 720 dp et 34 em du texte, bornée par l'écran : à 100 %, rien ne change sur un grand écran.
Le code et les tableaux, où l'alignement a un sens, défilent de côté plutôt que d'être repliés. Un toucher sur une image fait ce
qu'il a toujours fait (montrer les barres, tourner la page) ; le bouton « Agrandir l'image », sur l'image, l'ouvre en grand, où
elle se pince, se déplace et se double-touche.

Limites : la position enregistrée reste le bloc (à 400 %, rouvrir un document ramène au début d'un paragraphe qui peut faire
plusieurs écrans) ; la sensation du pincement et ses réglages n'ont été essayés que par des tests, pas sur un téléphone ; le
maintien du passage sous les doigts est vérifié dans la boîte à outils, mais un test plus strict dans le lecteur lui-même (un
passage bas dans l'écran) échoue encore, sans qu'il soit établi si c'est la position ou la mesure du test qui est en cause : ce
test est mis de côté, avec sa raison, en attendant. Deux effets se voient aussi sans pincer, dès qu'une taille supérieure à 100
% est enregistrée : au-dessus de 100 %, les titres grandissent moins vite que le texte (un titre de premier niveau vaut 1,37
fois le corps à 150 %, au lieu de 1,55) ; et, avec « Justifier » activé, le texte passe en alignement à gauche avec césures
quand la ligne devient trop courte (au-dessus d'environ 130 % sur un téléphone, 150 % sur un grand téléphone), sans que le
réglage enregistré change.

## 22. Les rappels de Flux : une seule règle, peu de bruit, rien d'inventé

Un rappel n'a qu'une raison d'exister : donner un motif vrai de revenir. Les rappels de Flux sont donc décidés à un seul endroit,
un planificateur en code pur (`core/feed`, `NudgePlanner`), sans horloge, sans stockage et sans Android : à partir des données du
lecteur, il dit quoi rappeler, quand, et quand se taire. Le côté Android ne fait que programmer ce qu'il renvoie et le lui
redemander au moment où un rappel va s'afficher ; il ne réécrit aucune règle. Les nombres propres aux rappels sont dans un seul
fichier (`NudgeThresholds`), à part de ceux du jeu.

**Ce qui est dit.** Deux rappels par jour au plus, de deux sortes. Le rappel du jour arrive à l'heure choisie dans Réglages >
Rappels (ou au rendez-vous fixé dans Flux) et dit la chose la plus parlante qui soit vraie à ce moment-là : un retour après trois
jours d'absence, un niveau à une idée de distance, le nombre d'idées à raviver (avec la série de jours un jour sur deux, ou la
phrase d'un jour double quand une idée due est vraiment mieux payée), ou une idée sur le point de s'effacer. L'autre est la série
de jours menacée, en soirée, deux heures au moins après le premier, sinon pas du tout ; il n'existe que dans le mode « Un par jour
et série en danger », jamais à la place du rappel du jour. Aucun texte ne donne une durée ni un nombre qui ne soit pas calculé sur
les données du lecteur, et aucun ne promet ce que les règles du jeu n'accordent pas : « un niveau à une idée de distance » n'est
dit que si le service du fil confirme qu'une bonne réponse sur une idée due rapporterait les points qui manquent, dans la forme où
elle serait posée et avec le juge qui la noterait.

**Quand se taire.** Jamais la nuit : de 22 h à 8 h, que le lecteur peut seulement élargir ; une heure choisie dans la nuit passe à
la fin de la nuit, et le rappel de la série est abandonné, jamais déplacé. Rien non plus quand les rappels sont coupés (le réglage
existant de Réglages > Rappels veut toujours dire aucune notification), quand Flux est sur « Aucun », pendant une pause, le jour
de « Pas ce soir », une fois l'objectif du jour atteint ou quand le fil ne paie plus rien ce jour-là, ni pendant que le lecteur
est dans l'application, ni dans l'heure qui suit sa sortie. Dans le mode sobre, aucun rappel ne parle de points, de série ni de
niveau : celui de la série disparaît. Un lecteur qui ignore les rappels en reçoit moins : après trois rappels de suite sans
ouverture de l'application dans les 24 heures, un par jour au plus et un jour sur deux. Après trois jours d'absence, un seul
message, puis le silence dès le septième jour, et un dernier le quatorzième, qui dit que c'est le dernier. Cette retenue est
voulue : un rappel de trop apprend à les ignorer tous.

**Les sortir en un geste.** Chaque notification propose « Pas ce soir » (plus rien le jour de ce rappel, même si elle est touchée
le lendemain) et « Plus de rappels » (le mode devient « Aucun » et tous les rappels en attente sont annulés ; la demande tient
même si le réglage n'a pas pu être écrit sur le moment). Une notification ne survit pas à ce qu'elle dit : elle s'efface
d'elle-même à 4 h, quand le jour du jeu change, et dès que le lecteur ouvre l'application. Sur un écran verrouillé réglé pour
masquer le contenu sensible, seul apparaît un texte générique. Il y a deux canaux Android, « Rendez-vous » et « Série en danger »,
qui sonnent avec le son de notification du téléphone (l'ancien rappel de révision était silencieux) ; chacun se coupe dans les
réglages d'Android. Quand Flux est activé, ses rappels remplacent l'ancien rappel de révision (« N fiches à revoir ») à la même
heure, y compris sur « Aucun » ; quand Flux est désactivé ou indisponible, l'ancien rappel est exactement ce qu'il était.

**Comment c'est programmé.** Un travail WorkManager à usage unique par rappel : pas d'alarme exacte, pas d'autre permission que
celle des notifications. Le plan est refait quand l'application s'ouvre ou se ferme, quand un réglage change, après chaque rappel
et une fois par jour, tant qu'un rappel peut être envoyé ; au moment de l'heure, le planificateur est interrogé de nouveau et le
texte est recalculé, ou le rappel n'est pas montré s'il n'est plus vrai. Si Flux ne peut pas être lu à ce moment-là, le travail
revient deux fois avant que le rappel du jour soit perdu. Le prix de ce choix : sur un téléphone qui restreint le travail en
arrière-plan (Samsung : Paramètres > Applications > Lectio > Batterie > Non restreinte), un rappel peut arriver en retard ou ne
pas arriver, et un rappel en retard de plus de deux heures n'est pas montré. Autre garde-fou côté Android : un rappel tenté pour
un jour, montré ou non, n'est pas replanifié ce jour-là, pour qu'un rappel « dû tout de suite » ne puisse pas réveiller le
téléphone en boucle.

**Trois choses de plus, pour que le lecteur garde la main.** Le compte d'un rappel (« 6 idées à raviver ») ne compte que les idées
que le fil demanderait vraiment : pas celles marquées comme inutiles, pas celles passées deux fois ou déjà posées le jour même ;
au-delà de 300, le rappel dit « Plus de 300 idées ». Après une manche terminée, l'écran de Flux propose « Un rappel demain à votre
heure ? » tant que la permission de notification n'a jamais été tranchée ; « Oui » ouvre la question d'Android, et si elle y est
refusée l'application ne la repose pas ; « Pas maintenant » n'est reproposé qu'une semaine plus tard au plus tôt. L'explication
qui précède la question d'Android, quand elle vient des fiches de révision, dit ce que le mode choisi enverra (une fois ou deux
fois par jour au plus), et n'est pas posée du tout quand Flux est sur « Aucun ». Après trois rappels ignorés, l'écran demande une
fois « Moins de rappels ? », et seulement dans le mode « Un par jour et série en danger » : « Moins de rappels » ne garde que le
rappel du jour, « Garder » ne change rien. Moins ne veut jamais dire aucun : avec un seul rappel par jour la question n'est pas
posée, et tout couper reste l'affaire de « Plus de rappels » et des réglages. Les réglages de Flux (mode des rappels, heures
calmes, objectif du jour, exercices, jugement, vibration, mode sobre, pause d'une semaine, remise à zéro du jeu) sont une section
de Réglages > Rappels.

**Ce que cela ne fait pas, et ce qui n'a pas été vérifié.** Rien n'a été essayé sur un téléphone : ni l'affichage d'un rappel à
son heure sur un Samsung, ni l'aspect de la notification et de ses deux actions sous One UI, ni la question de permission sur
Android 13 et plus. Les tests tournent sur la JVM (tests unitaires et tests d'écran Robolectric). Une idée jamais demandée ne
déclenche aucun rappel : quelqu'un qui n'ouvre jamais Flux n'est rappelé que pour des fiches déjà révisées. Par les règles du jeu,
un jour où Flux n'est pas ouvert n'interrompt pas la série de jours : le rappel de la série ne peut donc venir qu'un jour où Flux
a été ouvert et le jour laissé inachevé. Enfin, le compte du rappel peut être plus petit que « À raviver » dans l'en-tête de
Flux : l'en-tête compte toutes les idées dues, y compris celles marquées comme inutiles ou passées deux fois ce jour-là, et ne
s'affiche qu'au-delà de cinq ; le rappel compte celles qui seront dues à son heure.

## 23. Le tuteur : il questionne avant d'expliquer, et rien ne part avant un geste du lecteur

Lectio existe pour que le lecteur comprenne et retienne par lui-même. Un assistant qui explique le passage à sa place ferait
l'inverse : il laisserait l'impression d'avoir compris. Le tuteur (`core/tutor`, écran dans `feature/tutor`) est donc un dialogue
socratique sur le passage affiché : il cherche d'abord ce que le lecteur a saisi, avance par une question à la fois, donne un
indice plutôt que la réponse, et n'explique qu'après deux essais sur le même point, en demandant ensuite de le redire. Une
question directe sur un mot ou un fait reçoit une réponse brève : tout n'a pas à devenir une devinette.

**Accessible à tout moment.** Le tuteur n'est pas réservé à des moments fixés par l'application : un bouton de la barre du
lecteur (et une ligne de son menu) l'ouvre sur ce qui est à l'écran, livre ouvert, le passage restant consultable dans une
carte repliée. Deux façons de commencer sont proposées, « Je ne comprends pas ce passage » et « Vérifier que j'ai compris »
(le lecteur explique alors de mémoire), en plus du champ libre.

**Sur une question ratée.** Le tuteur peut aussi être ouvert sur une question à laquelle le lecteur n'a pas su répondre
ailleurs dans l'application (Flux le proposera pour une idée qui résiste) : la route porte alors la question et la réponse
donnée, l'écran les montre, et un seul bouton lance l'échange dessus. La bonne réponse n'est jamais transmise au tuteur : il a
le passage, et c'est au lecteur de la retrouver. Là encore rien ne part avant ce bouton.

**Ce qui est envoyé, et quand.** Ouvrir le tuteur n'envoie rien et ne coûte rien : le modèle n'est appelé que lorsque le
lecteur envoie un message. Partent alors le titre du document, le titre de la section, le texte affiché (12 000 caractères au
plus, par blocs entiers) et la conversation. L'écran le dit avant le premier message. Avec Claude, il faut la clé et l'accord
du lecteur (voir 4). Avec le modèle du téléphone, rien ne part.

**Le modèle.** Claude répond quand la clé et l'accord sont là : mener ce dialogue demande de juger une réponse, de trouver la
lacune et de poser la question suivante sans la résoudre, et c'est lui qui le fait le mieux. Depuis la 0.4.27, le modèle
installé sur le téléphone répond dans deux cas : quand rien n'est fourni pour Claude (pas de clé, ou pas d'accord), et quand
la personne a choisi « IA sur le téléphone uniquement » dans les réglages, même avec une clé. Sans l'un ni l'autre, l'écran
dit les deux façons d'avoir une IA et mène aux réglages. Flux propose le tuteur dès que l'un des deux peut répondre.

Le modèle du téléphone reçoit une forme réduite, parce que sa mémoire de travail est petite (4 096 jetons pour le plus petit
de la liste) et que chaque jeton coûte des secondes : le début du passage (3 000 caractères, par paragraphes entiers), les
quatre derniers messages (500 caractères chacun) et 400 jetons de réponse au plus. Un test vérifie que la demande la plus
longue tient dans 4 096 jetons. Le contrat (`LlmRequest.history`) porte la conversation pour les deux modèles : le cloud la
reçoit en messages, le téléphone en un seul texte. L'écran dit avant le premier message qui répond, que rien n'est envoyé,
et ce qu'il faut en attendre : un petit modèle peut expliquer trop tôt ou accepter une réponse fausse.

Ce qui a été vu, et seulement cela : sur un ordinateur, avec le moteur de Lectio et les consignes réelles du tuteur, Gemma 4
E4B a mené un dialogue de quatre messages sur un passage en français. Il a commencé par demander ce qui était compris,
n'a pas accepté une réponse fausse, a confirmé une réponse juste en une phrase et est allé plus loin ; il a une fois ajouté
une ligne entre crochets imitant celles de l'application, que le tuteur retire maintenant des réponses du téléphone. Un
dialogue n'est pas une mesure, et rien de cela n'a tourné sur un téléphone.

**Coût.** Chaque message repart avec le passage et tout ce qui a été dit. Le passage et les consignes forment un préfixe qui ne
change pas pendant une conversation, gardé en cache par le service ; l'effort est le plus bas, et les réponses sont courtes
(deux à quatre phrases). Une conversation est limitée à huit messages du lecteur : au dernier, le tuteur conclut (ce qui est
compris, le point à relire), puis une nouvelle conversation repart de zéro sur le même passage. Les réponses précédentes sont
renvoyées en texte seul, sans leur raisonnement : rien n'est donc lié à un état antérieur de la conversation.

**Un message sans réponse** (réseau, clé refusée, service saturé) est retiré de la conversation et remis dans le champ, avec la
raison : les deux voix alternent toujours, et le lecteur renvoie ou corrige.

**Limites connues.** La conversation ne survit pas à la fermeture de l'écran et n'est pas enregistrée. Les lacunes trouvées ne
deviennent pas encore des défis de Flux. Le tuteur ne voit que le passage affiché, pas le reste du document, et le dit quand
la réponse en dépend. Pas encore de voix (la dictée et les voix de lecture existent, elles ne sont pas branchées ici). La
réponse arrive d'un bloc, après quelques secondes de réflexion du modèle. Rien de tout cela n'a encore tourné avec une vraie
clé ni sur un téléphone : la qualité réelle du dialogue reste à juger à l'usage.

## 24. Formules : le morceau de la page d'origine, pas une formule relue par la machine

Beaucoup de manuels en PDF, ceux qui sont produits à partir de pages web surtout, ne mettent pas leurs formules dans le texte
du fichier : chaque symbole est un tracé, dans les phrases comme sur les lignes à part. L'import n'en voyait rien. Les phrases
gardaient un trou (« la valeur de est positive », sans la lettre) et les équations entre deux paragraphes disparaissaient.

**Ce qui est fait.** À l'import, la passe qui lit le texte d'une page note aussi ce que la page dessine : la boîte et le ton de
chaque tracé (`PdfShapeTracker`), et les blancs larges de chaque ligne. `PdfMath` regroupe les tracés de la taille d'un caractère
en amas ; un amas qui tombe dans un blanc d'une ligne, ou juste avant ou après elle, entre dans la phrase à cet endroit ; les
autres forment une formule sur sa propre ligne, les étapes d'un calcul posées l'une sous l'autre restant un seul morceau, pour
que leurs signes « = » restent alignés. Le texte enregistré porte le signe « […] » à la place de chaque formule, avec le
rectangle de la page (`PageClip`). Le lecteur dessine ce rectangle depuis le PDF d'origine, à l'échelle de son texte (le corps
de la page devient le corps du lecteur), posé sur la ligne de base, à la couleur du texte : seule l'encre est gardée, donc le
thème sombre, le survol et le zoom s'appliquent comme au texte.

**Pourquoi pas une vraie reconnaissance, en LaTeX.** Relire une formule dessinée, c'est la deviner : un indice pris pour un
facteur, une barre de fraction manquée, et l'écran affiche une formule fausse, bien composée, que rien ne signale. Dans un
manuel, c'est pire qu'un trou. Le morceau de page ne peut pas être faux. Une composition de type LaTeX garde son sens là où la
source dit la formule sans la deviner (MathML d'un EPUB ou d'une page web, `$…$` d'un texte) : c'est l'étape suivante, pas
celle-ci.

**Ce qui est écarté, exprès.** Les tracés clairs (fonds teintés), les aplats (pastilles, cases), l'encre posée sur les mots
(soulignés), les petites marques placées devant une ligne (puces, pictogrammes d'encadré) et tout ce qui touche un dessin : un
graphique a des axes qui se croisent, un schéma des courbes, un tableau des filets dans les deux sens. Les nombres le long d'un
axe restent donc au graphique. Une page de plus de 6 000 tracés est un dessin et n'est pas analysée.

**Limites connues.** Les formules des cellules d'un tableau ne sont pas reprises (le tableau est du texte brut). Les PDF
composés avec LaTeX, dont les formules sont du texte, ne changent pas : leurs formules restent du texte à plat, exposants
compris. La voix ne lit pas une formule : elle dit « Formule, voir l'écran » pour une ligne à part et passe sur celles d'une
phrase. Les questions et les cartes tirées d'une phrase montrent « […] » à la place de la formule. Une traduction garde la
formule seulement si elle garde le signe. Une formule en couleurs est rendue dans la seule couleur du texte. Sans le fichier
d'origine, un cadre vide marque la place. Un document importé avant cette version garde ses trous : il faut l'importer de
nouveau, et le supprimer d'abord efface sa position de lecture et son historique.

## 25. Repères IA : l'IA désigne la phrase à mettre en avant, sur demande ou au fil de la lecture

Le survol met en avant la première phrase de chaque paragraphe (voir 15). C'est une règle, et elle se trompe souvent : la
première phrase est fréquemment une transition ou l'annonce d'un exemple, pas l'idée du paragraphe. Cette version essaie de
laisser un modèle choisir la phrase, et se donne d'abord les moyens de juger si cela vaut la peine.

**Ce qui est fait.** En mode survol, un bouton « Repères IA » (ligne du survol et menu) ouvre un panneau qui dit ce qui
partirait : la page où se trouve le lecteur, en entier, ses mots, et le nombre de paragraphes où il y a une phrase à choisir
(ceux dont le survol ne garde que la première). Un appui sur « Demander à l'IA » envoie une seule demande. Le modèle lit la
page, où les phrases des paragraphes à choisir sont numérotées ; il répond par des numéros (`core/highlight`). Le lecteur
dessine alors la phrase choisie à la place de la première : elle porte la graisse du survol, et le reste du paragraphe est
atténué des deux côtés. Deux phrases au plus par paragraphe. Là où le modèle garde la première phrase, rien ne change.

**La page entière, pour juger en contexte.** La première version n'envoyait que les paragraphes où choisir, avec les titres :
le modèle choisissait sans voir ce qui les entoure. Il reçoit maintenant la page comme une personne la lit. Ce où il n'y a
rien à choisir (paragraphes d'une phrase, listes, légendes, ce qui a déjà été demandé) est donné tel quel, sans numéro ; un
listing, un tableau ou un très long paragraphe sont abrégés ; notes de bas de page, références et images sont laissées de
côté. Avant la page viennent le titre de la partie où elle se trouve, quand il est plus haut, et la fin du paragraphe qui la
précède, quand elle s'ouvre au milieu du texte. Une page est celle du livre pour un PDF (une page presque vide, titre ou
figure, est jointe à la suivante) ; pour un autre document, un passage d'environ une page imprimée (3 000 caractères), coupé
à un titre quand il y en a un. Le découpage ne dépend que du document, jamais de l'écran : la même page se retrouve à chaque
visite, et part une seule fois. Le prix est un peu plus de texte lu par demande ; ce que le modèle écrit ne change pas.

**L'IA désigne, elle n'écrit pas.** Aucun texte du modèle n'est affiché : seulement des numéros, vérifiés (paragraphe
demandé, phrase qui existe). Une réponse fausse coûte une phrase mal choisie, jamais un texte inventé. Un toucher ouvre
toujours le paragraphe entier, et les titres, résumés et conclusions restent affichés comme avant.

**Mesurer avant d'automatiser.** Après chaque demande le panneau donne trois chiffres : dans combien de paragraphes le
modèle a choisi une autre phrase que la première, la durée, et le coût réel (d'après ce que le service dit avoir consommé et
la table de prix de l'application, `CloudPricing`). Un interrupteur remet les premières phrases, pour comparer les deux sur la
même page. Si le modèle confirme presque toujours la première phrase, l'idée ne vaut pas son prix : ces chiffres restent
affichés dans le mode automatique pour en juger.

**Deux modèles, au choix du lecteur.** Choisir une phrase parmi celles qu'on lui donne est une tâche simple. Le panneau
propose donc, en plus du modèle de l'application (Claude Opus 5.5), un petit modèle environ quarante fois moins cher (Claude
Haiku 5.5), pour comparer qualité et coût sur ses propres pages. `LlmRequest.cloudModel` porte ce choix ; aucune autre
demande de l'application ne l'utilise, et rien ne bascule sur le petit modèle sans que le lecteur l'ait choisi. Le service
n'a pas de repli pour ce modèle quand il décline une demande : elle échoue, et le panneau le dit.

**Rien ne part tout seul sans que le lecteur l'ait dit.** Par défaut, une demande part par appui, pour la page affichée.
Il faut la clé et l'accord du lecteur (voir 4), comme pour la traduction et le tuteur.

**Le mode automatique.** Un interrupteur du panneau, éteint par défaut, laisse le lecteur demander de lui-même pendant le
survol. Les règles sont celles de la traduction (voir 20) : ce qui est lu et un peu d'avance, jamais un chapitre ni le
document. Une demande part quand la page est restée en place un peu plus d'une seconde (les pages seulement traversées ne
sont pas envoyées), une à la fois. La page à l'écran part d'abord, seule, pour que sa réponse n'attende pas ; puis la page
suivante, pour qu'elle soit prête quand le lecteur y arrive. Dès que ses premières lignes sont à l'écran, celle d'après part
à son tour : l'avance est d'une page entière. Sur un écran qui montre plus d'une page (deux côte à côte), l'avance est de ce
que l'écran contient. Une page où il n'y a rien à choisir (figure, tableau, liste) n'est pas « la suivante » : l'avance passe
à celle d'après, deux fois au plus. Le réglage vaut pour tous les documents ; une sauvegarde ne l'emporte pas, il se rallume
sur chaque téléphone.

**Payé une fois.** Les choix sont gardés avec le document (`key-sentences.json` dans son dossier, effacé avec lui, emporté
par une sauvegarde et, compte Google relié, tenu à jour sur les autres appareils : voir 28) : un paragraphe demandé n'est jamais redemandé, à cette visite ou à une autre, qu'il ait reçu une réponse
ou non. Une page dont une partie seulement a été demandée (par la version précédente, écran par écran, ou parce qu'elle
contenait plus de quarante paragraphes à choisir) repart entière une fois, pour le reste : son texte est relu, ses
paragraphes déjà demandés ne sont pas redemandés. Cela vaut aussi pour une demande que le service a facturée sans réponse utilisable (coupée, déclinée, vide) : ses
paragraphes gardent leur première phrase, et le panneau le dit ; la renvoyer serait le plus souvent repayer le même échec.
Une panne de réseau, qui ne coûte rien, laisse les paragraphes à demander. Chaque choix porte l'empreinte du texte envoyé : un paragraphe dont le texte a changé n'est pas cru et se redemande.
Une réponse en route quand on quitte l'écran est attendue, gardée et comptée. « Effacer les repères de ce document » oublie
les choix, pas ce qu'ils ont coûté : c'est le moyen de faire choisir les mêmes pages par l'autre modèle.

**La dépense se voit et s'arrête.** Le panneau donne ce que les repères du document ont coûté depuis le premier. Les
demandes automatiques s'arrêtent à chaque dollar de plus et attendent « Continuer » ; le bouton, lui, reste disponible. Elles
s'arrêtent aussi sur tout échec, pour ne pas renvoyer (et repayer) une demande qui échoue ; seule une coupure de réseau,
qui ne coûte rien, se retente d'elle-même une minute plus tard, à la page suivante. La ligne du survol montre qu'une demande
est en cours, ou que le mode automatique attend.

**Honnêteté.** Ces repères aident à s'orienter. Rien ne montre qu'ils aident à retenir : le bénéfice connu du survol tient à
la couverture de tout le texte (voir 15), et le panneau le rappelle.

**La voix du survol lit ce qui est mis en avant.** La première version des repères laissait la voix lire la première phrase
de chaque paragraphe, même là où l'écran en mettait une autre en avant : on entendait la phrase atténuée, pas celle en gras.
La voix dit maintenant, dans chaque paragraphe dont le survol garde une phrase, celle que l'écran met en avant : la phrase
choisie par l'IA quand il y en a une (les deux, dans l'ordre du texte, quand elle en a choisi deux), sinon la première. La
règle est la même que celle de l'affichage (`chosenSentences`), et le surlignage de la voix va sur la phrase dite. Les choix
arrivent au fil de la lecture : la voix les lit au moment où elle prépare chaque paragraphe, et quand ils changent pendant
l'écoute (une réponse de l'IA arrive, ou le lecteur remet les premières phrases pour comparer), ce qui est préparé mais pas
encore dit est refait ; la phrase en cours n'est pas coupée. Une voix lancée avant tout repère repart une fois pour les suivre.
Cela vaut aussi quand la voix lit la traduction (voir 20). Tant qu'une IA choisit les phrases, « Préparer tout l'audio »
n'est pas proposé pour le survol : les choix des pages suivantes ne sont pas encore connus.

**Limites connues.** Le budget de temps suit encore les premières phrases. La voix ne demande rien à l'IA elle-même : écran
éteint, les pages qui n'ont pas encore de repères sont lues par leurs premières phrases, et la voix s'aligne à la phrase
suivante quand les repères arrivent ; un repère qui arrive pendant que son paragraphe est dit ne change pas la phrase en
cours. Quand deux phrases sont choisies, la voix les dit l'une après l'autre et le surlignage reste sur la première. Seul le cloud répond ; le
modèle du téléphone n'a pas été mesuré sur cette tâche. Quand une réponse arrive pendant que la page est lue, la phrase mise
en avant change sous les yeux ; l'avance prise sert à l'éviter, sans le garantir à la première page ni après un saut. Seule
la page suivante est préparée : un lecteur qui survole une page plus vite que le modèle ne répond la rattrape. Le modèle ne
dit pas quels paragraphes sont essentiels : il choisit une phrase dans chacun, et aucun paragraphe n'est masqué sur son seul
jugement. Le pas de la pause (un dollar) n'est pas un réglage. Un document importé de nouveau reçoit un nouveau dossier : ses repères ne
suivent pas. Rien de tout cela n'a tourné avec une vraie clé : la qualité des choix, la durée et le coût réels restent à
mesurer sur un téléphone.

## 26. Figures : le morceau de la page, avec sa légende, à sa place dans le texte

Un PDF ne dit pas où sont ses figures. Une photographie est une image posée sur la page, un graphique des centaines de traits,
et dans un livre numérisé tout cela n'est qu'une partie de l'image de la page. L'import ne gardait que le texte : sur huit
manuels examinés, aucune de leurs 296 figures n'arrivait au lecteur. Les étiquettes des graphiques se mêlaient aux phrases, les
légendes devenaient des titres ou des paragraphes, et les pages qui ne sont qu'une image disparaissaient sans un mot.

**Ce qui est fait.** La passe qui lit le texte d'une page note aussi ce qu'elle dessine : les images, avec le numéro que le
fichier leur donne, les tracés, les aplats, et ce qu'une découpe en laisse voir (`PdfShapeTracker`). `PdfFigures` en fait des
figures. Les images qui se touchent et les tracés qui se croisent forment une figure ; les mots imprimés dessus et tout contre
(les nombres d'un axe, une légende de couleurs, la lettre d'un panneau) sont les siens et quittent le texte. La légende est la
ligne qui commence comme une légende (« Figure 3.2 », « Schéma 4 ») près de la figure : dessous, dessus, ou dans la marge. Le
livre est lu deux fois, la première pour apprendre où il met ses légendes ; un livre qui les met toujours dessous n'en a jamais
une dessus. Entre le texte courant et une légende, ce que la page dessine est cette figure : ses panneaux, ses rangées, son
titre. Le bloc image porte le rectangle de la page (`PageClip`), et le lecteur le dessine depuis le PDF d'origine, dans ses
couleurs, sur fond blanc, à l'échelle de son texte ; une touche l'ouvre dans la visionneuse. La légende le suit, ou le précède
quand la page l'imprime au-dessus. Une figure posée au milieu d'une phrase vient après la fin du paragraphe.

**Ce qui n'est pas une figure.** Ce qui revient de page en page (un logo, un pictogramme d'encadré, un onglet) est un
ornement ; un cadre ou un fond teinté qui contient des paragraphes est un encadré de la mise en page ; une image sous le texte
courant est le fond d'un encadré ; un tableau tracé au trait est un tableau (voir 27), sauf si une légende l'appelle figure.

**Les livres numérisés.** Une page numérisée est une seule image, avec ou sans texte lu par une machine. L'import la regarde
(`PagePictures`) : le papier est le ton le plus courant, l'encre ce qui s'en écarte, l'encre du texte est retirée ligne par
ligne, et ce qui reste, regroupé, est ce que la page dessine. Une « ligne » lue dans un dessin (les cases d'une grille prises
pour des puces) remplit sa boîte d'encre, ce que des lettres ne font jamais : elle n'efface pas le dessin. L'encre trop petite
pour être une image (les points d'un nuage, un trait fin) est notée à part, et ne devient figure que si une légende la nomme.
Plusieurs règles viennent de ce que la machine lit mal :
- les tailles du texte sont celles qu'elle a devinées, page par page ; le texte courant de chaque page est ramené à la taille
  du livre (`PdfScans`), sans quoi les paragraphes de pages entières deviennent des titres ;
- le texte courant se reconnaît aussi à l'écart entre ses lignes, le même dans tout le livre : les mots d'un graphique posés
  sur deux lignes ne sont pas un paragraphe ;
- « FIGURE 3-13 » devient « FIGURE l 13 », « flGURE 2 22 », « FIGURE6 14 » : ces formes sont reconnues ; quand le mot a
  disparu, la ligne composée comme les légendes du livre, là où une légende se tient, en est une ;
- une légende qui dit « (page suivante) » ou « (ci-contre) » désigne la page voisine, montrée entière si elle n'a pas de
  texte courant ; une page imprimée d'un bord à l'autre (l'ouverture d'un chapitre) est montrée entière, et la ligne que les
  pages suivantes reprennent dans leur titre courant est rendue au texte : le chapitre garde son titre ;
- un PDF de texte où quelques pages sont des images est lu par l'OCR pour ces pages-là, au lieu de les perdre.

**Les EPUB et les pages web.** Leurs images étaient déjà des blocs. Quatre défauts sont corrigés : une formule gardée en image
sans texte de remplacement était jetée (elle est montrée) ; une petite image posée dans un titre à côté de ses mots (une
flèche) devenait une figure (elle est écartée, et le titre n'est plus coupé en deux) ; « image » ou « Figure » écrits par un
outil à la place d'une description entraient dans les phrases (ils sont ignorés) ; les images des cellules d'un tableau
disparaissaient (elles suivent le tableau, sauf la petite marque répétée qui dessine une note).

**Pourquoi le morceau de page, et pas l'image extraite du fichier.** Une figure est rarement une seule image : des tuiles,
des traits par-dessus une photographie, du texte posé dessus. Le rectangle de la page montre ce que le livre imprime, sans
rien recomposer, comme pour les formules (voir 24).

**Pourquoi pas un modèle de détection sur le téléphone.** La question a été posée. La structure du fichier, quand il en a
une, et le traitement d'image classique, quand il n'en a pas, donnent déjà l'essentiel, sans poids ajouté à l'application, en
quelques millisecondes par page et sans rien deviner. Les erreurs qui restent sont des cas de composition (deux figures
collées, une figure faite seulement de texte) qu'un modèle de mise en page ne règle pas à coup sûr. Un tel modèle reste une
option si les livres réels montrent un plafond.

**Ce qui a été mesuré.** Huit livres, relus page par page par des relecteurs indépendants, deux fois : au premier essai,
65 % des figures étaient entièrement justes (le bon rectangle, rien du texte courant dedans, la légende à côté) ; à la
relecture de cette version, 80 % sur 901 figures, et 79 % contre 50 % pour le livre numérisé qui a servi d'exemple. Les deux
manuels les mieux composés sont à 98 %. Les fautes relevées par cette relecture où du texte courant partait dans une figure
ont été corrigées ensuite, et ne sont pas dans ces chiffres.

**Limites connues.** Un livre importé avant cette version n'a pas ses figures : il faut l'importer de nouveau. Sans le fichier
d'origine, un cadre marque la place de la figure. Deux figures qui se touchent sur une page chargée peuvent n'en faire qu'une,
et une figure imprimée sur deux pages est montrée en deux images. Une figure faite seulement de texte reste du texte, avec sa
légende. Un schéma fait de cases pleines de phrases peut rester du texte, et dans un manuel d'exercices un tableau d'étapes
peut passer pour une figure. Dans un livre numérisé, une figure très pâle peut être manquée ou coupée, une légende garde les
fautes de lecture de la machine, et une page tournée perd sa légende. Les tableaux tracés au trait restent du texte brut. La
voix ne décrit pas une figure. Rien de tout cela n'a encore tourné sur un téléphone : le rendu des figures par le lecteur est
couvert par des tests, pas par un essai sur l'appareil.

## 27. Tableaux : la grille que la page dessine, rendue en lignes et en colonnes

Un PDF ne dit pas non plus où sont ses tableaux. Chaque rangée arrive comme une ligne de texte avec de larges blancs, et
l'import en faisait un paragraphe, un élément de liste ou un titre : sur sept manuels examinés, aucun tableau de PDF n'arrivait
au lecteur comme un tableau, et des rangées se perdaient. Dans les EPUB, les tableaux existaient déjà, mais sur les 1 124
tableaux de deux livres, les cellules fusionnées en largeur étaient ignorées dans 205 (les en-têtes tombaient sur la mauvaise
colonne), celles fusionnées en hauteur dans 24, la première rangée était montrée en en-tête à tort dans 143, et les retours à
la ligne dans une cellule étaient écrasés.

**Ce qui est fait pour les PDF.** `PdfTables` cherche les tableaux dans ce que la page dessine, avant les figures : les cases
(un fond ou un contour par cellule), des filets qui se croisent, des filets en travers du texte qui ont les mêmes extrémités
(même tracés en morceaux), un panneau teinté sous un bandeau d'en-tête. Le texte d'une rangée est coupé à ses blancs, et chaque
morceau va dans la case où il est imprimé. Les colonnes sont celles des traits, ou à défaut les bandes de blanc qui descendent
le long des rangées ; les rangées sont celles des traits, ou à défaut les lignes imprimées. Une cellule sur plusieurs lignes
reste une cellule, et garde ses retours à la ligne (`CELL_BREAK`) ; le texte d'une cellule fusionnée va dans sa première
case ; les noms de colonnes imprimés juste au-dessus de la grille sont la première rangée. Le bloc tableau porte le rectangle
de la page (`clip`), et le lecteur propose « Voir l'original » sous un tableau reconstruit : le morceau de la page s'ouvre dans
la visionneuse des figures.

**Quand le tableau est montré tel qu'il est imprimé.** Si ses cases contiennent ce que le texte ne dit pas (des formules
tracées, des images), si le texte ne tient pas dans la grille, si la grille contient un dessin (un organigramme dans ses
couloirs, des traits en biais), ou si, faute de traits entre les rangées, on ne peut pas dire où une rangée finit (des
cellules sur plusieurs lignes dans toutes les colonnes), le morceau de la page est montré comme une figure. Une image de
tableau n'est jamais fausse ; un tableau mal reconstruit l'est.

**Ce qui n'est pas un tableau.** Ce que le livre appelle une figure : une grille dont la légende (« Schéma 4.1 », « Figure 3 »)
est imprimée dans son cadre, tout contre elle, ou juste au-dessus ou au-dessous sans texte courant entre les deux, est laissée
à la recherche des figures, et quand aucune figure ne la montre ses mots sont lus comme avant. De même une grille située
dans une figure que cette recherche montre déjà : une figure de la version précédente ne doit pas devenir moins bonne.
L'étiquette d'un encadré (« Encadré 5.3 ») n'est pas une légende de figure : un tableau dans un encadré reste un tableau. Du
texte courant sur deux colonnes dans un encadré ; une liste numérotée posée sur deux colonnes ; deux boîtes côte à côte dans un schéma ; des cartes de plusieurs lignes ; une liste dont les puces
sont dans une colonne ; ce que la mise en page dessine dans les marges de page en page (des onglets) ou d'un bord à l'autre
de la page (le bandeau d'une ouverture de chapitre) ; les filets de la mise en page, d'une autre encre que ceux du tableau.
Un encadré qui contient du texte puis un tableau donne le tableau seul ; un bandeau posé contre la grille (le titre d'un
chapitre) n'en est pas une rangée. Un tableau qu'une étiquette nomme (« Tableau 2.1 ») est un tableau où qu'il soit ; sans
étiquette ni grille tracée, il en faut plus pour en être un (trois rangées, des cellules courtes, une seule colonne de
phrases). Une page qui n'est qu'une image (numérisée) n'a pas de grille à lire.

**Les EPUB et les pages web.** Les cellules fusionnées sont développées en une grille rectangulaire, le texte dans la première
case ; une fusion en hauteur s'arrête à la fin de son groupe de rangées (l'en-tête, un corps, le pied), comme dans un
navigateur. Le nombre de rangées d'en-tête vient du fichier (`thead`, rangées de `th`, première rangée toute en gras) ; un tableau
sans en-tête n'en reçoit plus. Les retours à la ligne, les paragraphes et les listes d'une cellule restent des lignes de la
cellule ; un tableau posé dans une cellule y est lu de la même façon, ses cases séparées par un blanc.

**Dans le lecteur et autour.** Les rangées d'en-tête suivent le fichier (`level` du bloc : le nombre de rangées, -1 pour
aucune, 0 quand le fichier ne dit rien, et la première rangée est alors l'en-tête comme avant) ; la largeur d'une colonne suit
sa plus longue ligne. La traduction envoie le tableau avec ses cases et les reçoit de même (un signe tient la place des
retours à la ligne d'une cellule) ; un tableau n'est pas lu à voix haute, il est annoncé.

**Les livres numérisés.** La page est une image : le fichier n'y trace aucune grille. Rien ne change pour eux : un tableau
qu'une légende nomme y est montré en image, comme le fait la recherche des figures (voir 26).

**Ce qui a été mesuré.** Trois relectures indépendantes, par des relecteurs qui regardent les pages rendues de huit manuels,
à trois états du code. Première (105 pages, 109 tableaux imprimés) : 52 % justes (reconstruits sans faute, ou montrés
fidèlement en image), 22 % reconstruits avec un défaut, 23 % manqués, 11 faux tableaux. Deuxième (137 pages, dont 38 jamais
regardées) : 70 %, 12 %, 17 %, 5 faux tableaux. Troisième (122 pages, 130 tableaux) : 76 % (69 reconstruits justes, 30 en
image), 10 % avec un défaut, 12 % manqués, 3 faux tableaux, dont deux corrigés depuis (une ouverture de chapitre, un plan
posé sur deux colonnes) ; le troisième, une liste à cocher numérotée, reste un tableau à deux colonnes. Les manuels aux grilles tracées sont bons
(un manuel aux cases tracées : 25 sur 26 ; un livre aux tableaux à filets : 23 sur 26) ; le point faible reste le manuel dont les tableaux
n'ont ni trait ni fond, où la moitié sont manqués ou montrés en image.

Deux contrôles automatiques complètent ces relectures, et sont repassés après chaque correctif. Le premier compare, ligne
par ligne, ce que l'import garde du texte avant et après ce changement, sur quinze fenêtres de sept manuels (51 000 lignes) :
aucune ligne gardée avant n'est perdue, et environ 120 lignes que l'import perdait sont retrouvées. Les textes manquants que
les relecteurs ont signalés manquaient déjà avant : ils ne viennent pas des tableaux. Le second compare les figures : sur 524
pages, elles sont identiques à la version précédente sauf sur 35, où un tableau ou une grille est désormais montré en image
ou reconstruit ; les relecteurs ont jugé ces pages meilleures ou égales. Ce second contrôle a révélé, en cours de route, que
des schémas d'un guide très illustré étaient coupés par des grilles prises pour des tableaux ; la règle qui en est sortie est
qu'une grille située dans une figure que la recherche des figures montre sans les tableaux reste à cette figure.

**Ce qui est connu et pas fait.** Le modèle n'a pas de cellules fusionnées : leur texte est dans la première case, les autres
sont vides. Un tableau qui continue sur la page suivante donne deux tableaux. Un tableau sans aucun trait ni fond (des
colonnes de nombres sous un simple soulignement) reste du texte. Sans traits entre les rangées, une cellule qui continue sur
la ligne suivante peut être lue comme une rangée de plus ; quand le doute est visible, le tableau est montré en image. Une
rangée qui nomme un groupe, sans trait vertical, peut couper un tableau en plusieurs. Deux nombres trop serrés sont lus comme
une seule case. Quand le fichier mêle les lignes de deux cases d'en-tête, leurs mots peuvent venir dans le désordre. Les
exposants et les indices des cellules sont du texte ordinaire. Un tableau prend place là où le fichier range son texte, ce
qui n'est pas toujours là où la page l'imprime. Une liste numérotée dans des cases (une liste à cocher) peut encore être prise
pour un tableau à deux colonnes.

## 28. Synchronisation : un dossier dans le Drive de la personne, et rien d'autre

**Ce qui était demandé.** Retrouver ses livres et sa configuration sur son téléphone, sa tablette et ses autres appareils sans
rien réimporter, en n'utilisant qu'un dossier créé dans le compte Google de la personne.

**Pas de serveur, pas de bibliothèque Google.** Lectio parle à Google Drive par son interface web (API REST, version 3) avec
OkHttp. Il ne demande qu'une permission, `drive.file` : l'application voit les fichiers qu'elle a créés elle-même, depuis
n'importe quel appareil de la personne, et rien d'autre de son Drive. Google Play Services, qui offre une connexion plus
confortable, est une bibliothèque propriétaire (voir 6) : elle n'est pas liée.

**La connexion se fait dans le navigateur du téléphone.** La personne saisit son adresse Google dans Lectio et touche « Se
connecter » ; la page de Google s'ouvre dans un onglet du navigateur posé sur l'application (un « onglet personnalisé », qui
montre l'adresse de Google et son cadenas), déjà sur ce compte. Elle y accepte que Lectio accède aux fichiers qu'il crée ;
l'application ne voit jamais son mot de passe. C'est le parcours standard des applications installées (code d'autorisation
avec preuve PKCE). L'adresse est facultative : sans elle, Google demande quel compte utiliser. La première version (0.4.13)
faisait saisir un code sur google.com/device et demandait à chacun de créer ses identifiants Google : trop compliqué pour
qui utilise l'application, et ce retour a conduit au parcours actuel.

**Le retour vers l'application.** Google doit renvoyer le navigateur quelque part avec sa réponse. Pour un client de type
« Android », Google n'accepte plus qu'une adresse propre à l'application (les « schémas d'URI personnalisés » sont refusés) et
ne laisse que sa bibliothèque Play Services, propriétaire (voir 6). Reste le retour vers une adresse du téléphone lui-même
(`http://127.0.0.1`, sur un port libre), que Google accepte pour un client de type « Application de bureau » : Lectio ouvre
cette porte le temps de la connexion, y reçoit la réponse, puis renvoie le navigateur vers une adresse que seule
l'application ouvre, ce qui la ramène au premier plan et referme l'onglet. Tout ce qui tourne sur le téléphone peut frapper à
cette porte : elle n'écoute que la réponse qui porte la marque aléatoire partie avec la demande, et le code qui y passe ne
vaut rien sans la preuve restée dans l'application. Un téléphone peut endormir une application qui a quitté l'écran, et
saisir un mot de passe prend parfois plus longtemps qu'il n'attend : un service visible (une notification discrète) garde
Lectio éveillé pendant ces quelques minutes, et pas au-delà. Sans réponse au bout de dix minutes, la porte se referme.

**Un écart à connaître.** Les règles de Google demandent de choisir le type de client « qui correspond le mieux à la
plateforme » ; pour Android, c'est le type « Android », qui impose Play Services. Un client « Application de bureau » dans
une application Android est donc un choix à la marge de ces règles, fait pour rester un logiciel libre ; Google pourrait un
jour le refuser. Si cela arrivait, ou si l'utilisateur préfère la voie officielle, la connexion par Play Services est
l'alternative, au prix de la règle 6.

**Les identifiants de l'application.** Google exige que l'application soit déclarée dans un projet Google Cloud (un « client
OAuth »), une fois, par qui la publie : pas par chaque personne qui l'utilise. Le dépôt est public et n'en contient pas : ils
viennent de l'environnement au moment de la compilation (`LECTIO_GOOGLE_CLIENT_ID`, `LECTIO_GOOGLE_CLIENT_SECRET`), comme la
clé de signature (voir 10). Une version compilée avec eux ne demande que l'adresse Google ; une version compilée sans eux
demande en plus les identifiants, dans les réglages, avec les étapes pour les créer. Pour une application installée, ce
« code secret » ne protège rien (Google le dit lui-même) : il désigne l'application, pas un compte. L'autorisation reçue est
gardée chiffrée par le coffre de clés du téléphone, comme la clé d'API (voir 4), avec une clé à elle. Un appareil relié par
l'ancien parcours (0.4.13) le reste : son autorisation est renouvelée avec les identifiants qui l'ont obtenue.

**La déclaration chez Google.** Depuis la version 0.4.15, le fichier publié embarque ces identifiants : l'application est
déclarée dans un projet Google Cloud de son éditeur (API Google Drive activée, client de type « Application de bureau »), et
l'écran ne demande plus que l'adresse. Un projet commence en mode « Test » : seuls les comptes inscrits comme testeurs
peuvent se connecter, Google affiche d'abord « Google n'a pas validé cette appli », et l'autorisation expire au bout de sept
jours. Pour passer « En production », Google demande une page d'accueil et des règles de confidentialité publiques, sur un
domaine de l'éditeur : elles sont sur https://benidrissa.github.io/lectio/ (branche `gh-pages` de ce dépôt), avec des
conditions d'utilisation. Ces pages décrivent ce que fait le code ; les modifier quand il change fait partie du changement.
Le projet est passé « En production » le 11 décembre 2026 : tout compte Google peut se connecter, et Google ne demande pas
de validation, l'application ne demandant aucun accès qu'il classe comme sensible.

**Ce qui est dans le dossier.** Un dossier « Lectio », retrouvé par une marque privée que Drive attache au fichier, pas par
son nom : la personne peut le renommer ou le déplacer. Dedans, pour chaque document : une archive du livre (son texte, ses
images, sa couverture, son fichier d'origine, les traductions et les repères IA déjà enregistrés), écrite une fois ; un
petit fichier d'état (titre, langue, type, « terminé », position, blocs déjà vus) ; et, dès qu'une IA a écrit quelque chose
pour lui, un fichier « travail de l'IA », tenu à jour. Plus un fichier pour les réglages et le dictionnaire de
prononciation, et un fichier chiffré pour la clé d'API. Pas de fichier d'index commun : deux appareils qui écrivent en même temps ne peuvent se marcher
dessus que sur un seul document, et la fusion répare.

**La fusion.** Chaque appareil garde, pour chaque fichier, ce sur quoi il était d'accord avec le dossier la dernière fois. Ce
qu'un seul côté a changé depuis est gardé, quel qu'il soit. Les blocs vus s'additionnent. La position suit cette même règle, et
non « la date la plus récente » : ouvrir un livre le date, même sans y avancer, et un appareil resté en arrière, sur lequel on
a seulement rouvert le livre, renverrait sinon son ancienne position par-dessus la page atteinte ailleurs. Le fichier d'état
porte donc deux dates : celle de la dernière ouverture, et celle où la position a réellement bougé, qui voyage avec elle d'un
appareil à l'autre et départage deux appareils qui ont tous deux avancé. Ce n'est pas non plus « la plus avancée » : on peut
être revenu en arrière exprès, et ce retour est un déplacement comme un autre. Quand les
deux côtés ont changé la même chose, l'appareil qui a lu en dernier l'emporte pour un document, et l'appareil en main pour un
réglage. Quand rien ne dit lequel a lu en dernier
(un livre jamais ouvert, renommé des deux côtés), les deux appareils appliquent la même règle arbitraire et tombent d'accord,
au lieu de garder chacun le sien et de se réécrire sans fin. Un appareil qui se connecte pour la première fois prend les
réglages du dossier : c'est ce pour quoi on le connecte. Ce que la personne fait pendant qu'une synchronisation échange avec
Drive (renommer un livre, avancer dans sa lecture, ajouter un mot au dictionnaire) n'est jamais défait par elle : la
synchronisation suivante l'envoie. Chaque fusion s'écrit dans cet ordre : le dossier d'abord, l'appareil ensuite, la mémoire
de l'accord en dernier. Interrompue après la première étape, la synchronisation suivante retrouve dans le dossier ce qu'elle
allait prendre ; dans l'autre ordre, l'appareil tiendrait une valeur venue d'ailleurs sans le savoir, et la prendrait pour un
changement fait ici.

**Ce que l'IA a écrit, et qui a été payé.** Demandé le 12 décembre 2026 : la synchronisation doit emporter ce que des appels
payants à l'IA ont produit, pour que rien ne soit payé deux fois. L'archive d'un livre est écrite une fois, avec les traductions
du jour de l'envoi ; ce qui est traduit ensuite n'y entrait pas, et l'autre appareil le payait de nouveau. Chaque document a
donc, à côté de son archive, un petit fichier « travail de l'IA » (`… .ia.zip`) : ses traductions (celles du cloud comme
celles du modèle du téléphone), les termes qu'elles ont fixés, ce qu'elles ont coûté, la langue corrigée par la personne, et
les repères IA du survol. Chaque appareil le complète avec ce qu'il a et y prend ce qui lui manque, à chaque
synchronisation. La règle est l'ajout : ce qu'un appareil a et que l'autre n'a pas est pris ; un même paragraphe traduit des
deux côtés garde la traduction la plus récente, sur les deux appareils (la personne l'a redemandée) ; rien n'est retiré. Un
appareil n'envoie jamais ce fichier sans avoir d'abord lu et fusionné celui du dossier : ce qui monte contient toujours tout
ce qui y était. Deux appareils qui écrivent au même instant se recouvrent, comme pour tout fichier du dossier ; aucun n'a rien
perdu, et la synchronisation suivante de celui dont le fichier a été remplacé y remet sa part. Le ménage qu'un appareil fait
de lui-même (les traductions les plus anciennes, quand elles dépassent leur place) ne retire rien du dossier : elles reviennent.
Un fichier du dossier qui n'est pas une archive de l'application est remplacé par ce que l'appareil possède ; un fichier que
l'appareil n'arrive pas à déballer parce que son propre stockage fait défaut ne l'est jamais : rien n'est envoyé, et c'est
retenté. Deux appareils qui créent ce fichier au même instant en font deux : tous utilisent le plus ancien, l'autre va à la
corbeille, et ce qu'il contenait, resté sur l'appareil qui l'avait écrit, rejoint le plus ancien à sa synchronisation suivante.

**Effacer est un souhait, et il voyage.** « Effacer les traductions » et « Effacer les repères de ce document » sont des gestes
de la personne. S'ils restaient sur l'appareil, la synchronisation suivante rapporterait du dossier ce qui vient d'être
effacé. L'effacement est donc daté (traductions) ou compté (repères) et suit les autres appareils : ce qui a été écrit avant
y est effacé aussi ; une traduction faite après, même sur un appareil qui ne le savait pas encore, est gardée. « Avant » et
« après » se lisent à l'horloge de chaque appareil : si celle de l'appareil où l'on efface avance d'une heure, une
traduction faite ailleurs dans cette heure part avec les autres. Pour les
repères, qui ne portent pas de date, ceux qu'un autre appareil a demandés entre l'effacement et sa synchronisation suivante
partent avec les autres. Le texte de confirmation des traductions le dit. Ce que le document a coûté n'est pas oublié avec.

**Ce que ce fichier ne fait pas.** Les montants dépensés sont, entre deux appareils, le plus grand des deux chiffres : ce
qui a été dépensé sur les deux au même moment, entre deux synchronisations, n'est compté qu'une fois ; le chiffre reste une
estimation, comme avant. Ce qui a été payé sans être fini (quelques phrases d'un paragraphe dont la traduction a été
interrompue) reste sur l'appareil qui l'a demandé. La façon d'afficher un document (original, traduction, les deux) n'est
prise d'un autre appareil que par celui qui n'en a aucune : c'est une manière de lire, choisie sur chacun. L'appréciation
des rappels vit avec l'historique d'apprentissage, et voyage avec lui depuis la version 0.4.22 (voir plus bas). Le son préparé par les
voix non plus : aucune voix de Lectio n'est payante (elles tournent toutes
sur l'appareil), et ce son pèse des centaines de mégaoctets. Tant que ce fichier pèse moins de deux mégaoctets, il passe par
tout réseau, comme les positions de lecture : c'est du texte, et ne pas l'envoyer, c'est le payer de nouveau. Au-delà (un
très gros livre traduit presque en entier), il suit la règle des livres.

**Les questions écrites par l'IA.** Demandé le même jour, à la suite. Les questions d'un document sont dans la base, avec
ce que la personne en a fait (sa réponse, « réponse montrée », ses fiches) ; seul ce que le modèle a écrit voyage, dans le
même fichier « travail de l'IA », sous un nom à lui : la question, sa réponse, le passage qui y répond, et le signalement
« Question incorrecte ». Une question qui arrive est une question neuve sur l'appareil, sans réponse : ce que la personne a
répondu reste son historique, sur chaque appareil. Comme l'application n'écrit de questions que pour une section qui n'en a
pas, une section payée sur un appareil n'est pas payée sur l'autre. Les questions des règles intégrées ne voyagent pas :
elles ne coûtent rien, et portées sur un appareil où un modèle est prêt elles prendraient la place de celles, meilleures,
qu'il écrirait. La règle est la même que pour les traductions : l'ajout. Deux appareils qui ont chacun fait écrire les
questions d'une même section avant de se connaître les gardent toutes ; rien de payé n'est retiré. L'inverse arrive aussi :
un appareil qui avait déjà les questions des règles pour une section reçoit en plus celles du modèle, et la section porte
alors les deux. Ce qu'aucun appareil ne prendrait du dossier (voir plus bas) n'est pas envoyé non plus, pour que deux
appareils ne se renvoient pas le fichier sans fin. Un signalement est la
parole de la personne sur la question : il suit, et la fiche de la question disparaît aussi là-bas. Ce qui vient du dossier
n'est pas cru sur parole : un passage au-delà de la fin du texte, un genre de question inconnu, un texte démesuré ou plus de
soixante questions pour une section sont laissés de côté. Un appareil resté à la version 0.4.20 ne connaît pas ces
questions : il les renvoie telles qu'il les a trouvées quand il complète le fichier. Une conséquence à connaître : à la fin
d'une séance où les révisions sont allumées, l'application fait une fiche pour chaque question du document qui n'en a pas,
celles venues d'un autre appareil comprises. Les fiches et leurs révisions ne sont pas synchronisées : une même question
peut donc être révisée sur deux appareils, chacun avec son calendrier. N'avoir qu'un seul calendrier demande de synchroniser
l'historique d'apprentissage (fiches, journal des révisions, séances) : c'est fait dans la version 0.4.22, ci-dessous.

**L'historique d'apprentissage.** Demandé le 12 décembre 2026, à la suite des questions. Ce que la personne a fait d'un
document suit maintenant ses appareils : ses réponses aux questions (la réponse donnée avant la lecture, « réponse
montrée », son propre jugement), « Question incorrecte », ses fiches de révision avec leur place dans le calendrier, le
journal de ses révisions, ses séances terminées et ses rappels libres. Il voyage à part de ce que l'IA a écrit, dans un
second petit fichier par document (« … .historique.zip ») : il change tous les jours et pèse peu, alors que les traductions
d'un livre peuvent peser lourd et ne changent que lorsqu'on paie. Réunis, une révision faite sur le téléphone aurait renvoyé
toutes les traductions du livre, et attendu le Wi-Fi avec elles. Le moteur est le même pour les deux fichiers (télécharger,
fusionner, puis seulement envoyer) : ce qu'un appareil envoie contient toujours ce qu'il a trouvé dans le dossier.

Rien dans la base n'a de numéro qui vaille sur un autre appareil. Chaque chose est donc nommée par ce qu'elle est : une
question par sa section et ses mots, une séance par l'instant où elle a commencé, un rappel par son instant et son texte,
une révision par son instant et son résultat. La fiche n'est pas une chose à part : c'est l'état d'une question.

Les règles de fusion sont choisies pour que deux appareils arrivent au même résultat, quel que soit celui qui fusionne le
premier. Une question que l'autre appareil a et que celui-ci n'a pas arrive entière, qu'elle vienne des règles ou d'un
modèle, avec ce que la personne en a fait. De deux réponses à la même question, la plus récente reste. Une réponse montrée
sur un appareil l'est sur les deux. Un signalement vaut partout et retire la fiche partout ; « Retirer cette question »,
dans les révisions, est un signalement : une fiche retirée ne revient donc pas de l'autre appareil. De deux états d'une même
fiche, celui de la révision la plus récente donne le calendrier, et les compteurs de révisions et d'oublis sont les plus
grands des deux. Révisions, séances et rappels s'ajoutent. Seules les questions dont la personne a fait quelque chose
voyagent ici : une question intacte n'est pas de l'historique. Une conséquence, voulue : les questions des règles
intégrées, que le fichier « travail de l'IA » ne porte pas, arrivent ici dès que la personne y a répondu ou en a une fiche.
La section est alors tenue pour pourvue sur l'autre appareil aussi, et un modèle n'y écrit pas d'autres questions : c'est
déjà la règle sur un seul appareil, et la personne retrouve partout les questions qu'on lui a posées.

Limites assumées. Une séance en cours reste sur son appareil jusqu'à ce qu'elle soit terminée : la reprendre ailleurs
demanderait d'emporter aussi où elle en est. Un rappel écrit dans une séance en cours part seul, et est rattaché à sa
séance quand elle arrive. Une même fiche révisée sur deux appareils entre deux synchronisations garde le calendrier de la
révision la plus récente, et son compteur compte alors une révision de moins que le journal. Une séance notée
différemment sur deux appareils garde la même note sur les deux, sans que l'on sache laquelle était la dernière. Une date
encore à venir (une horloge fausse un jour) n'est ni crue ni envoyée : elle l'emporterait sur toutes les suivantes, pour
toujours ; seule la partie qui porte cette date est écartée, et c'est ce que tient l'autre appareil qui la corrige. Ce
qui vient du dossier n'est pas cru sur parole, comme pour les questions. Ce qu'un appareil garde et qu'aucun autre ne
prendrait n'est pas envoyé, et n'est jamais une raison d'envoyer. Par précaution, le moteur lui-même borne la chose, pour
les deux fichiers : un appareil chez qui rien n'a changé ne renvoie pas le même fichier plus de trois fois de suite, si
bien que deux appareils qui ne s'accorderaient pas sur ce qui est acceptable ne se le renvoient pas sans fin. Flux
(points, série, niveaux des idées) tient son propre journal, dans une autre base : dans la version 0.4.22 il ne voyage pas
encore, et chaque appareil compte les siens ; il suit depuis la version 0.4.23, ci-dessous. Comme Flux reporte ses
réponses sur les fiches, le calendrier des fiches, lui, est commun dès la 0.4.22. Un appareil resté à une version antérieure ne connaît pas ce fichier et le laisse intact ; s'il supprime
un livre, le fichier reste, et le premier appareil à jour qui passe le met à la corbeille.

**Flux suit aussi.** Version 0.4.23. Flux tient son propre journal : chaque réponse jugée, avec ce qu'elle a rapporté.
Les points, la série de jours et le niveau de chaque idée ne sont jamais enregistrés : ils sont recomptés depuis ce
journal à chaque lecture. Synchroniser Flux, c'est donc donner le même journal à tous les appareils ; rien d'autre n'est à
réconcilier, et deux appareils qui tiennent le même journal affichent le même tableau. Le journal n'appartient pas à un
document (une réponse garde ses points quand son livre est supprimé) et grandit sans fin : il voyage par mois (« Flux
2026-12.journal.zip », le mois étant pris en temps universel pour que tous les appareils coupent au même endroit), si bien
que seul le mois en cours est renvoyé. Un fichier à part, « Flux etat », porte ce qui n'est pas une réponse : le but du
jour, qui juge les réponses, l'affichage sobre, la pause, la remise à zéro, le premier jour d'utilisation, les idées
écartées, le nombre d'idées disponibles chaque jour et les quêtes du jour. Le moteur de synchronisation traite chacun de
ces fichiers comme les petits fichiers d'un document : il prend et fusionne celui du dossier avant d'envoyer le sien.

Les règles. Une réponse est la même sur deux appareils quand elle a été donnée à la même milliseconde sur la même idée,
sous la même forme, avec le même verdict ; celle qui manque est ajoutée. Tout ce que la personne a fait compte une fois :
deux appareils utilisés le même jour additionnent leurs réponses de ce jour. « Ma réponse était juste » marque la réponse
sur les deux appareils, et sa ligne de correction suit. Les choix (but, juge, affichage sobre, pause) sont datés depuis
cette version : le dernier fait l'emporte ; entre deux choix non datés, celui qui n'est pas le réglage d'origine, que
personne n'a choisi. Une remise à zéro vaut partout. Une idée écartée sur un appareil l'est sur les autres. Du nombre
d'idées disponibles un jour donné, c'est le plus petit des deux qui reste : le but d'un jour ne dépasse jamais ce qu'il y
avait à retrouver, si bien que le plus petit nombre ne peut pas faire d'un jour réussi sur un appareil un jour manqué. Ce
qui a été fait sur un autre appareil ne casse jamais la série. Une réponse contestée sur deux appareils avant qu'ils se
retrouvent garde une seule ligne de correction, la plus forte des deux. Ce qu'un fichier contient et que cette version ne
sait pas lire (une forme de question ajoutée par une version plus récente, une réponse datée par une horloge en avance)
est récrit tel quel : un appareil ne retire pas du dossier ce qu'il ne comprend pas. Restent propres à chaque appareil :
Flux activé ou non (c'est l'écran d'ouverture), ses notifications et leurs heures, les sons et les vibrations, la dictée.

Un changement dans le moteur du jeu. Le journal était rejoué dans l'ordre des numéros de ligne, qui est l'ordre
d'écriture sur un appareil. Une réponse d'hier arrivée aujourd'hui d'un autre appareil reçoit un numéro plus grand sans
être plus récente : le journal est maintenant rejoué dans l'ordre des instants, le numéro ne départageant que deux lignes
du même instant (une réponse et sa correction). Sur un seul appareil dont l'horloge n'a pas reculé, c'est le même ordre.

Limites assumées. Ce qu'une réponse a rapporté a été calculé sur l'appareil où elle a été donnée, avec ce qu'il savait
alors : deux appareils qui ne s'étaient pas synchronisés peuvent avoir payé chacun au tarif de « la première réponse du
jour », et le total les additionne tels quels. Les quêtes du jour sont choisies une fois par jour : si deux appareils les
ont choisies le même jour avant de se synchroniser, les deux gardent les mêmes, qui pour l'un des deux ne sont plus celles
qu'il affichait ; leur avancement, lui, est recompté depuis le journal. Un choix changé sur un appareil à l'instant même où
une synchronisation en apporte un autre peut être repris par celui qui arrive. Une date encore à venir n'est ni crue ni
envoyée. Si le fichier de Flux est
illisible sur un appareil, le reste de la synchronisation continue et l'écran ne parle pas d'un livre en échec. La
sauvegarde chiffrée, elle, n'emporte toujours pas le journal de Flux.

**La clé d'API suit la personne.** Demandé le même jour. Saisie une fois, la clé de l'IA cloud est sur tous les appareils
reliés. Celui qui a entendu la personne en dernier l'emporte : la clé a été donnée, changée ou retirée là à un moment plus
récent (chaque geste est daté). Retirer la clé est un souhait comme un autre et atteint les autres appareils. Un appareil
qui a seulement perdu sa clé (téléphone restauré, coffre de clés réinitialisé) ne retire rien nulle part : il la reprend du
dossier. Une clé dont la date est dans le futur (l'horloge d'un appareil était fausse) cède à toute clé dont la date est
connue ; une clé saisie avant que cette date soit gardée cède à celle du dossier. Seule l'absence de clé est un retrait :
ce qui ne peut pas être une clé (vide, bien trop long, avec un caractère qu'aucune clé n'a) n'est pas cru, et aucun
appareil ne perd la sienne pour cela. Une clé saisie pendant que la synchronisation regardait n'est pas défaite par une
plus ancienne venue du dossier. Deux appareils qui créent le fichier de la clé au même instant en font deux : tous lisent
le plus ancien, et l'autre va à la corbeille, pour qu'une clé retirée ne reste pas scellée dans un fichier que plus
personne ne lit.

**Comment la clé est rangée.** Jamais en clair. Le contenu du fichier est chiffré (AES-256-GCM), et ce qui l'ouvre est une
marque privée du fichier (`appProperties`), que Drive ne remet qu'à cette application autorisée par la personne : ni la page
de Drive, ni une copie du fichier faite par un autre outil (le dossier recopié sur un ordinateur, un export du compte), ni
une autre application à qui la personne aurait donné accès à tout son Drive ne donnent la clé. Ce n'est pas un coffre :
qui peut entrer dans le compte Google et y autoriser Lectio peut la lire, et Google détient le fichier et sa marque. C'est
le compte Google qui la protège, comme il protège les livres. Un mot de passe propre à Lectio, à saisir sur chaque appareil,
ferait mieux ; il a été écarté pour la raison donnée plus bas, et parce qu'une clé d'API se révoque chez son fournisseur
en un geste si le compte est compromis. Le journal que l'appareil garde de son dernier accord avec le dossier n'est pas
chiffré : il ne contient qu'une empreinte de la clé, jamais la clé. Jusqu'à la version 0.4.19 la clé ne quittait pas le
module de l'IA ; elle en sort désormais par une seule porte, pour être scellée dans le dossier de la personne.

**Ce qui ne voyage pas.** Les voix (elles tiennent aux moteurs de chaque appareil), les notes montrées une seule fois, l'accord
pour l'envoi de texte à l'IA, l'interrupteur des repères automatiques et le choix de ne traduire que sur l'appareil (donnés
appareil par appareil, voir 20 et 25 : un autre appareil ne doit pas pouvoir lever un « n'envoie pas mon texte »). La clé
arrive donc sur un nouvel appareil sans l'accord : rien n'y part vers l'IA tant que la personne ne l'a pas donné là.

**Deux appareils qui n'ont pas la même version.** C'est le cas ordinaire le jour d'une mise à jour. Un réglage, ou une valeur de
réglage, qu'une version plus récente a écrit et que cet appareil ne connaît pas se lit ici comme la valeur par défaut. L'appareil
ne l'a pas changé pour autant : il ne sait que ne pas le montrer. Il note donc, à chaque accord avec le dossier, ce qu'il tenait
lui-même à ce moment ; ce que la personne a changé ici est la différence avec cela, non avec le dossier. Sans cette distinction,
l'appareil en retard d'une mise à jour renverrait sa lecture appauvrie par-dessus les réglages des autres. De même, ce qu'une
version plus récente range dans le fichier d'état d'un livre est réécrit tel quel. Un fichier d'un format plus récent est
laissé intact et l'écran le dit ; un fichier qui n'en est plus un (coupé, modifié à la main) est remplacé par ce que
l'appareil possède.

**Les suppressions.** Un livre supprimé sur un appareil est supprimé sur les autres, et son archive va dans la corbeille de
Drive, où elle reste récupérable trente jours. Rien n'est jamais supprimé sur un appareil par déduction : il faut qu'un autre
appareil ait écrit, exprès, « supprimé », et que cet appareil-ci ait déjà synchronisé ce document. Un dossier vidé ou jeté dans
Drive fait tout renvoyer ; il ne vide pas la bibliothèque. La trace d'une suppression est une marque sur le fichier d'état,
qu'une écriture ordinaire ne touche pas : une position de lecture envoyée au même instant par un autre appareil ne l'efface
pas. Dans le doute (un appareil qui a perdu la mémoire de ce qu'il avait synchronisé), un livre supprimé ailleurs revient
plutôt que de disparaître ici.

**Se déconnecter.** L'appareil oublie son autorisation et ce qu'il savait du dossier ; la bibliothèque et le dossier restent.
Lectio ne demande pas à Google de révoquer l'accès : pour Google l'autorisation est unique par personne et par application,
quel que soit l'appareil, et la révoquer ici déconnecterait tous les autres. Pour retirer l'accès partout, on supprime
l'application depuis son compte Google.

**Quand.** À l'ouverture de l'application, et quand on la quitte (par une tâche de WorkManager, car le système peut arrêter le
processus aussitôt ; une seule tâche attend le réseau, quel que soit le nombre de fois où l'on a quitté l'application). Les
livres n'empruntent que le Wi-Fi, sauf choix contraire ; les positions et les réglages, de quelques kilo-octets, passent
partout. Un envoi coupé par le réseau reprend là où Drive s'était arrêté, tant que la synchronisation en cours continue ; il
n'est abandonné qu'après plusieurs échecs de suite sans qu'un octet de plus soit passé. Un livre reçu est comparé à la taille
et à l'empreinte que Drive annonce avant d'entrer dans la bibliothèque ; un livre dont l'archive est abîmée est compté,
signalé, et n'arrête pas les autres. Une synchronisation que l'on arrête (déconnexion, fin de la tâche de fond) coupe la
requête en cours sur-le-champ.

**Écarts et limites.** La conception parlait d'une synchronisation « facultative et chiffrée » : elle est facultative, mais les
fichiers du dossier ne sont pas chiffrés par un mot de passe. Ils sont protégés par le compte Google de la personne, comme ses
autres fichiers ; un mot de passe à saisir sur chaque appareil, et dont la perte rend la copie illisible, a paru un prix trop
élevé pour une première version. Les séances, ce que la personne a répondu aux questions, les fiches de révision et le
journal de Flux ne sont pas synchronisés : ils ne sont dans le dossier d'aucune façon, et la sauvegarde chiffrée (voir 9) reste le moyen de les emporter.
Les traductions faites après l'envoi d'un livre ne rejoignent pas son archive : elles voyagent dans le fichier « travail de
l'IA » du document (voir plus haut). Un appareil resté à une version d'avant la 0.4.20 ne connaît ni ce fichier ni celui de
la clé : il les laisse intacts, ne reçoit pas ce qu'ils contiennent, et laisse derrière lui le fichier de travail d'un livre
qu'il supprime (un appareil à jour le met à la corbeille). La tâche de fond dispose d'une dizaine de minutes :
une grande bibliothèque finit de partir application ouverte, et un livre dont l'envoi est interrompu par l'arrêt de la tâche
ou de l'application repart de son début la fois suivante. Drive n'offre pas d'écriture « seulement si personne n'a écrit
depuis » : deux appareils qui écrivent le même petit fichier au même instant se recouvrent, et c'est la fusion de la
synchronisation suivante qui répare. Un livre resté ouvert à l'écran n'est pas déplacé par une position venue d'ailleurs : si
l'on ouvre un livre dans les toutes premières secondes après le lancement, avant que la synchronisation ait rapporté la page
atteinte sur l'autre appareil, et que l'on y lit, c'est la position de l'appareil en main qui l'emporte (les passages vus
ailleurs restent marqués). La bibliothèque elle-même ne garde pas la date où la position a bougé : la synchronisation la
déduit de son dernier accord avec le dossier, si bien qu'un aller-retour à la page de départ passe pour « pas bougé », et
qu'un déplacement suivi d'une simple réouverture est daté de cette réouverture ; entre deux appareils qui ont tous deux avancé
depuis leur dernier accord, cela peut donner la position de l'un pour celle de l'autre. Tous finissent d'accord dans tous
les cas. Tant que le projet Google Cloud est en mode « Test », Google fait expirer l'autorisation au
bout de sept jours. Rien ne prévient l'application quand Google affiche une erreur
sur sa propre page au lieu de poser la question (des identifiants du mauvais type), ni quand la personne ferme l'onglet :
l'écran attend jusqu'à ce qu'elle annule, ou dix minutes. Enfin, ce qui a été vérifié contre le vrai
Google l'a été le 11 décembre 2026, depuis un ordinateur, avec les identifiants de l'application : la demande d'autorisation
telle que l'application la construit, le retour sur `127.0.0.1`, l'échange du code, le renouvellement de l'accès, la lecture
du compte et la recherche du dossier. Aucune écriture dans Drive (création du dossier, envoi des livres, remplacement du fichier de
travail de l'IA, marque privée du fichier de la clé) n'a encore tourné
contre le vrai Google, et rien n'a tourné sur un téléphone : ces parties sont vérifiées contre un serveur simulé, d'après la
documentation, et le retour du navigateur vers l'application par un navigateur joué par les tests.

## 29. Bibliothèque : les couvertures côte à côte, le titre dessous

**Ce qui était demandé.** Une bibliothèque qui se parcourt par les couvertures, comme une étagère, et où l'on choisit le type
de livre sans chercher.

**Ce qui est repris de l'étagère.** Les couvertures en grand, trois de front sur un téléphone tenu droit et davantage sur un
écran plus large (colonnes d'au moins 100 dp), et l'avancement écrit sur la couverture. L'image existait déjà : l'import garde
la première page d'un PDF et la couverture d'un EPUB, que la liste montrait en petit. Elle est lue à la taille où elle est
montrée (240 à 600 pixels de large), et la mémoire qui garde les images décodées se compte en octets, pas en images : une
couverture de la grille pèse plusieurs fois celle d'une ligne.

**Ce qui n'en est pas repris.** Une couverture seule ne suffit pas : la première page d'un PDF est parfois presque blanche,
et une page web ou un texte collé n'ont pas d'image du tout. Le titre reste donc écrit sous chaque couverture, sur deux lignes,
et les documents sans image gardent leur carte colorée avec leurs initiales. Pas de décor d'étagère : il prend la place des
livres.

**Le type en haut, la source derrière un bouton.** Le filtre par type était rangé avec celui par source derrière « Filtres »,
à trois touchers. Il est maintenant visible au-dessus des documents dès que la bibliothèque en compte deux, et ne propose que
les types qui ont des documents. Le filtre par source, plus rare, s'ouvre par un bouton de l'en-tête ; une source choisie reste écrite quand il est
replié. Le « type » est la nature du document que Lectio reconnaît à l'import (manuel, article, rapport, essai, récit), pas
une matière : des étagères par matière, que la personne composerait elle-même, n'existent pas.

**La liste reste.** La grille n'a pas la place de l'auteur, du type ni de la durée de lecture. Un bouton de l'en-tête passe
de la grille à la liste et retour ; le choix est gardé, appareil par appareil (un téléphone et une tablette n'ont pas la même
place) : il n'est ni synchronisé, ni apporté par une sauvegarde. Sur une couverture, les actions (renommer, changer la couverture, marquer comme terminé,
supprimer) s'ouvrent par un appui long ; le menu rappelle le titre, parce qu'il peut s'ouvrir par-dessus d'autres couvertures.

**Limites.** Rien de cela n'a tourné sur un téléphone : l'écran est vérifié par des tests et par des images rendues en clair
et en sombre. L'appui long n'est annoncé nulle part à l'écran. Un PDF dont la première page n'a pas pu être dessinée à
l'import montre sa carte colorée.

## 30. Couvertures : la première page imprimée, et le choix laissé à la personne

**Ce qui était demandé.** Des couvertures qu'on reconnaît : certaines premières pages sont blanches, et l'application d'où
venait l'idée de l'étagère propose de télécharger la couverture d'un livre.

**À l'import, la première page qui n'est pas blanche.** La couverture d'un PDF était sa page 1, quelle qu'elle soit. Lectio
regarde maintenant ses cinq premières pages et garde la première qui est imprimée ; si les cinq sont blanches, la page 1
reste la couverture. Une page est dite blanche quand moins de 0,2 % de ses points diffèrent de la couleur du papier (la
couleur que porte le plus gros de la page, ce qui vaut aussi pour un fond sombre ou teinté) : une page vide, un simple numéro,
une ligne « page laissée blanche ». Un titre en grandes lettres est bien au-dessus de ce seuil. Les bords ne comptent pas :
un scan y laisse souvent une ombre. La règle ne dit pas qu'une page est une belle couverture, seulement qu'elle n'est pas
vide : une page presque blanche mais annotée reste la couverture, et c'est à la personne d'en choisir une autre.

**« Changer la couverture ».** Le menu d'un document (appui long sur une couverture, bouton ⋮ dans la liste) ouvre une feuille
à trois ou quatre choix : une page du livre, pour un PDF (ses douze premières pages en petit, puis les suivantes à la
demande) ; une image du téléphone ; une couverture cherchée sur Internet ; et, quand la couverture a déjà été changée, le
retour à celle de l'import. Quelle que soit sa source, la couverture est rangée comme celle de l'import : un JPEG d'au plus
600 points de large et 1 000 de haut, droit (une photo dit comment le téléphone était tenu), sur fond blanc là où l'image est
transparente. Celle de l'import est gardée à côté, pour pouvoir y revenir.

**Le nom du fichier.** Une couverture choisie s'appelle `cover.u` suivi de quatre signes au plus, jamais deux fois les mêmes
tant que l'application tourne. Les écrans reconnaissent une couverture à son chemin et gardent l'image décodée : un nouveau
nom est ce qui leur dit qu'elle a changé. Et un nom de cette forme est de ceux que la sauvegarde et la synchronisation
emportent déjà, dans cette version comme dans les précédentes ; aucune table ni aucun format n'a changé.

**Sur Internet : Open Library, et rien sans un geste.** La recherche interroge Open Library, le catalogue ouvert de
l'Internet Archive, qui ne demande ni clé ni compte. Google Books exige une clé qu'il aurait fallu livrer dans l'application :
écarté. Lectio lit l'ISBN dans le livre lui-même (ses douze premières pages, chiffre de contrôle vérifié : plus loin, les ISBN sont
ceux des livres qu'il cite) ; il n'était jusque-là lu nulle part. Avec un ISBN que le catalogue connaît, la recherche est
sûre. Sans ISBN, ou avec un ISBN que le catalogue ne connaît pas, elle se fait par le titre et l'auteur, et peut ramener une
autre édition ou un autre livre : c'est pourquoi les couvertures trouvées sont toujours montrées, avec leur
titre, leur auteur et leur année, et que la personne choisit. Ce qui part : l'ISBN, puis le titre et l'auteur quand l'ISBN manque ou
n'a rien donné, et rien d'autre (pas de compte, pas d'identifiant, pas de texte du livre). La première fois, la feuille le
dit avant de chercher. La réponse du catalogue est gardée tant que la feuille est ouverte : tourner le téléphone ou revenir
aux choix ne renvoie pas la demande.

**L'automatisme est un réglage, éteint.** « Chercher les couvertures à l'import » (Réglages › Confidentialité) fait cette
recherche après chaque import, mais seulement par l'ISBN : un livre sans ISBN, un article, une page web ne déclenchent aucune
demande. Il est éteint au départ et se règle appareil par appareil, comme tout ce qui fait sortir quelque chose du
téléphone : ni la synchronisation ni une sauvegarde ne l'allument ailleurs.

**Limites.** Une couverture choisie reste sur l'appareil où elle a été choisie : la synchronisation envoie le livre une
fois, avec la couverture qu'il a ce jour-là, et ne renvoie pas une couverture changée ensuite. Open Library ne connaît que les
livres publiés, et pas tous ; son image la plus grande fait environ 500 points de haut. Un livre importé avant cette version
garde sa page 1 pour couverture, même blanche, jusqu'à ce qu'on la change. Rien de cela n'a tourné sur un téléphone, et la
recherche n'a été essayée contre le vrai catalogue que depuis un ordinateur, avec cinq livres connus.

## 31. Livres numérisés de mathématiques : la page est remise en page depuis son image

Un manuel de mathématiques numérisé arrive avec un texte lu par une machine qui connaît les mots, pas les formules. « 10³ »
devient « 10° » ou « 103 », « ÷ » devient « + », une fraction devient deux nombres sur deux lignes ; les items d'un exercice
posés sur quatre colonnes sont lus en travers, d'un seul trait ; un dessin est lu comme un mot ou deux qui ne veulent rien dire.
Affichée comme du texte, une telle page est fausse, et rien ne le signale. Sur le livre qui a servi d'exemple (392 pages, un
manuel de sixième), l'import donnait soit ce texte faux, soit la page entière en une seule image, sans aucun texte : les
calques que le scanner pose sur la feuille pour y peindre l'encre du texte étaient pris pour des figures.

**Ce qui est fait.** L'image de la page ne peut pas être fausse : la page est donc découpée depuis son encre (`PageCut`,
core/parsing). Le papier, et la teinte pâle d'un encadré, est le ton que la plus grande part de la page a ; le reste est de
l'encre. Des rangées séparées par un blanc, puis des colonnes séparées par un blanc large, donnent les cellules de la page dans
l'ordre où on les lit : la ligne qui ouvre un exercice, puis ses items, colonne par colonne. Chaque cellule est alors l'une de
trois choses :
- du **texte**, quand chaque ligne que la machine y a lue est faite de mots (un nombre peut s'y trouver) : elle est lue comme
  du texte, remise en page à la largeur de l'écran, et ce qui n'est pas sûr dans une ligne de mots (une expression, une
  fraction) y est montré à sa place comme le morceau de la page ;
- un **morceau de la page** montré comme il est imprimé, à l'encre du texte et à sa taille : une expression, les items d'un
  exercice côte à côte (les colonnes d'une grille gardent leurs rangées alignées et passent à la ligne quand l'écran est
  étroit), les étapes d'un calcul l'une sous l'autre ;
- une **image** : un dessin, une photographie, la barre de titre d'un encadré, un tableau tracé au trait, gardés entiers.

Rien n'est reconnu et rien n'est deviné : une cellule qui n'est pas sûrement du texte est montrée, pas lue. C'est la règle des
formules (voir 24) étendue à la page entière. Le lecteur n'a pas changé : il savait déjà dessiner un morceau de page dans une
phrase, à l'encre du thème, et une figure.

**Ce qui décide qu'un mot est sûr.** Sa forme (des lettres, ou un nombre simple ; une lettre seule qui n'est pas un mot, une
majuscule au milieu d'un mot, la même lettre trois fois de suite sont des erreurs de lecture) et l'encre : un mot posé là où
l'encre est bien plus haute que ses caractères a été lu sur un dessin ou sur une fraction. Un nombre voisin d'un signe mal lu
part avec lui : l'expression entière est montrée. Une ligne faite surtout de mots, avec une expression au milieu, reste une
phrase ; une ligne sans vrais mots est un morceau de page. Les courtes pièces posées côte à côte sur une ligne (les items d'un
exercice) sont toujours montrées telles quelles : la lettre qui nomme chacune est ce que la machine lit le plus mal.

**Les encadrés, les tableaux, les dessins.** Un encadré teinté est un bloc de la page, découpé à son tour de l'intérieur ; son
cadre et ses filets sont écartés, sa barre de titre est une image. Des filets qui se croisent, trois dans un sens et deux
dans l'autre au moins, sont un tableau : il est gardé entier, en image. Un trait seul, ou deux qui se rencontrent, restent de
l'encre : la droite graduée d'un exercice et les axes d'un graphique sont des dessins. Un dessin posé dans un bloc de texte
(un personnage et sa bulle dans le coin d'un encadré) ne s'en sépare ni par une rangée ni par une colonne blanche : l'encre
dont aucun mot ne rend compte est retirée de la page comme une image à part, avec les mots imprimés dedans, et le reste est
découpé de nouveau comme du texte.

**Quelles pages.** Seulement les pages qui sont une image d'elles-mêmes et dont le texte a été lu par une machine : celui que
le fichier écrit sans le peindre par-dessus l'image, ou celui que Lectio a lu lui-même. Le texte qu'un fichier imprime sur une
image de fond (une diapositive sur une photographie) est juste tel quel, et n'est jamais touché. Et seulement quand il le
faut : une page dont le texte se lit bien est laissée à ce qui lit ces pages, avec ses figures et leurs légendes (voir 26).
Enfin, rien de ce que la machine a lu ne doit disparaître sans être montré : si des mots ne se retrouvent ni dans le texte
rendu ni dans un morceau ou une image montrés (des caractères trop pâles pour compter comme de l'encre), le découpage a manqué
une partie de la page, et la page est laissée telle qu'elle a été lue. Mais un livre dont la plupart des pages ont dû être remises en page l'est d'un bout à
l'autre, pour que ses bandeaux, ses encadrés et ses listes soient traités partout de la même façon. Une page qui n'est qu'une
image (l'ouverture d'un chapitre) reste montrée entière. La taille du texte de la page est mesurée sur son encre : celle
qu'annonce la couche de texte est fausse d'un tiers d'une page à l'autre dans certains livres, et toutes les mesures du
découpage se comptent en tailles du texte.

**Trois défauts corrigés au passage.** L'import d'un tel fichier manquait de mémoire : chaque page y porte sa propre police
invisible, avec une table de 65 536 caractères, et l'import les gardait toutes (plus de 4 Go pour 392 pages ; il passe
maintenant avec la mémoire d'un téléphone). Les calques d'encre d'une numérisation ne sont plus pris pour des images (sur une
page née numérique, un tel calque reste un dessin). Et le
papier jauni d'un vieux livre est du papier : les seuils se comptent à partir du ton de la feuille, pas du blanc.

**Ce qui a été mesuré.** Le livre d'exemple entier passe : 392 pages, toutes remises en page sauf les 21 qui ne sont qu'une
image (la couverture, les ouvertures de chapitre), 190 titres au lieu de 680 (les énoncés numérotés des exercices n'en sont
plus). Un second manuel numérisé, sur papier jauni, passe de même. Une vingtaine de pages ont été relues une à une sur un
écran simulé, pas le livre entier. L'analyse coûte environ 70 ms par page sur un ordinateur : compter une à trois minutes de
plus à l'import d'un livre de 400 pages sur un téléphone.

**Limites connues.** Un livre importé avant cette version garde son ancien rendu : il faut l'importer de nouveau. Les mots
restent ceux que la machine a lus : une faute de lecture dans un mot (« rn » lu « m ») reste, et un mot lu sur le bord
d'un dessin peut rester dans le texte. Un bloc où texte et dessin s'emboîtent trop est montré entier, en image, donc en petit
sur un téléphone ; une touche l'ouvre dans la visionneuse. Les bandeaux de section sont des images : ils ne sont pas des
titres dans la table des matières, qui se fait avec les titres imprimés en capitales (ceux des exercices, par exemple). Les items d'un
exercice sont lus colonne par colonne. La voix ne lit pas un morceau de page, la recherche ne trouve pas ce qu'il montre, et
une traduction le garde tel quel. Rien de tout cela n'a encore tourné sur un téléphone : le rendu a été vérifié sur un écran
simulé à partir des blocs que l'import produit, et le tracé des morceaux de page par le lecteur est celui des formules et des
figures, inchangé.

## 32. Le tuteur socratique : maîtriser un document en dialoguant, chapitre par chapitre

Le tuteur du lecteur (voir 23) travaille un passage que la personne a sous les yeux. Le tuteur socratique est un autre mode,
avec sa propre entrée sur la fiche du document : il sert à maîtriser un document sans le lire. Le tuteur a le texte, pas le
lecteur ; il fait trouver les idées par des questions, dit ce que le texte établit une fois que le lecteur a cherché, puis le
lui fait redire. Le tuteur du lecteur reste tel qu'il est, modèle du téléphone compris.

**Chapitre par chapitre.** Un livre entier coûterait à chaque message le prix de tout son texte, et une conversation sur un
livre entier perd son fil. Le document est donc découpé en unités d'une conversation (`SocraticUnits`) : un chapitre qui tient
(6 000 mots au plus) est une unité ; un chapitre trop long est divisé le long de ses propres intertitres ; des sections courtes
qui se suivent sont prises ensemble jusqu'à valoir une conversation ; un long texte sans intertitres est coupé par la taille,
entre deux blocs. Le texte de l'unité est donné en Markdown (`SocraticMarkdown`) : titres, listes, citations, code et tableaux
gardent leur forme. Avec lui partent le titre du document, son auteur et la table des matières (les deux premiers niveaux de
titres), pour que le tuteur sache où il est. Il lui est dit de ne rien affirmer sur les autres chapitres, même s'il croit
connaître le livre : ce que le lecteur retient est ce que le tuteur lui dit, et la mémoire qu'un modèle a d'un livre n'est pas
le livre.

**Le plan est écrit d'abord, et l'application tient le fil.** Les tuteurs dont la tenue a été mesurée ne s'en remettent pas à
leurs seules consignes : le tuteur de physique de Harvard reçoit la solution pas à pas et c'est la plateforme qui tient l'ordre
des parties ; celui de Google et Eedi écrit un plan d'enseignement privé avant son premier message, réinjecté à chaque tour ;
CS50 observe que des consignes longues se diluent au fil d'une conversation. Ici, le premier message du tuteur commence par un
plan entre `<plan>` et `</plan>` : trois à huit idées du chapitre, une phrase chacune. Chaque message se termine par une marque
(`[idée 2/5]`, puis `[chapitre terminé]`). L'application retire le plan et les marques de l'écran, lit où en est le travail
(`Socratic.progress`), l'affiche (« Idée 2 sur 5 »), et le rappelle au tuteur sous chaque message du lecteur : l'idée en cours,
avec son texte, et les deux règles de forme qui s'usent le plus vite. Au troisième message du lecteur sur une même idée,
l'application dit au tuteur de donner ce que le texte établit et d'avancer : c'est le plafond que les tuteurs à script
appliquent pour ne pas tourner en rond.

**Pour chaque idée :** amener (ce qu'il faut pour réfléchir, puis une seule question), réagir (ce qui est juste, ce qui
manque, un indice tiré du texte, deux essais au plus), dire ce que le texte établit, vérifier par une tâche (redire avec ses
mots, appliquer à un cas nouveau). Le tuteur ne demande jamais « avez-vous compris ? » : la réponse à cette question ne dit
rien. Tenter de répondre avant de recevoir le contenu aide à le retenir, à condition que le contenu vienne ensuite : c'est
pour cela qu'il est dit après l'essai, et non à la place.

**Les pages d'origine, pour un PDF.** Le Markdown ne porte ni les figures ni les formules que le livre dessine : il en garde
une légende, ou le signe « […] ». Pour un PDF dont l'original est gardé, le chapitre peut donc partir avec ses pages
elles-mêmes. Elles sont découpées dans le fichier d'origine (`LectioChapterPages`, par la bibliothèque PDF déjà là) : ce sont
les pages du livre, avec leurs polices et leurs images, et non un dessin refait. Le service lit chaque page deux fois, comme
image et comme texte ; le tuteur voit donc ce que le lecteur verrait. Le texte du chapitre part toujours avec elles : c'est
lui qui dit où le chapitre commence et finit, puisque ses pages portent aussi la fin du chapitre d'avant et le début du
suivant. Il est dit au tuteur que la page fait foi, que la personne ne voit pas ces pages, et de dire en mots ce qu'une
figure montre avant d'interroger dessus.

Le fichier entier ne part jamais : un livre de trois cents pages pèserait à chaque message le prix de trois cents images, et
le service ne sait pas prendre quelques pages d'un fichier. Pour la même raison, une unité ne court jamais sur plus de
vingt-quatre pages d'un PDF (`SocraticCut.maxPages`) : au-delà elle est divisée le long de ses intertitres, ou à la fin d'une
page, en parts égales de douze pages au plus. Un livre d'images a peu de mots sur beaucoup de pages, et la limite en mots ne
l'aurait pas coupé. Les mots décident d'abord, comme dans un document sans pages : seule une part qu'ils ont laissée sur
trop de pages est recoupée. Un PDF de texte dense est donc découpé exactement comme avant.

Les pages sont déposées une fois chez le service (`CloudFiles`, l'API de fichiers d'Anthropic), qui les efface de lui-même au
bout de trente jours ; chaque demande les désigne ensuite par le nom de ce dépôt et ne les transporte plus. Ce nom est gardé
avec la conversation (`SocraticChapter.pages`) et voyage avec elle : un autre téléphone, avec la même clé, désigne le même
dépôt et ne renvoie rien. Une fois par visite, le service est interrogé sur le dépôt avant de s'en servir ; s'il ne l'a plus
(effacé, expiré, autre compte), les pages sont découpées et déposées de nouveau depuis le livre. Le nom est enregistré dès le
dépôt, avant la réponse du tuteur : une réponse qui échoue ne coûte pas un second envoi. Seules les pages du chapitre
lui-même sont jamais désignées ou envoyées : une conversation venue d'un autre appareil qui en nommerait d'autres n'est pas
suivie. Le fichier déposé ne porte que les pages : ce que le PDF dit de lui-même (titre, auteur, logiciel qui l'a produit ou
numérisé) est retiré avant le dépôt, et ce qu'une personne a ajouté à son exemplaire aussi (notes, surlignages, dessins,
fichiers joints) ; les liens du livre restent. Le choix fait au départ vaut pour toute la conversation : si le dépôt a expiré quand elle
reprend, les pages repartent sans nouvelle question, et la page de départ le dit.

La personne choisit sur la page qui ouvre le chapitre (« Joindre les pages d'origine »), où sont dits les pages, leur poids
approximatif, ce qu'elles apportent et ce qu'elles coûtent. Le choix est proposé d'office là où le texte seul laisserait le
tuteur aveugle (une figure, une formule, un morceau de page montré à la place des mots), et pas ailleurs : un chapitre de
texte courant dit la même chose en Markdown pour plusieurs fois moins cher. Une conversation garde jusqu'au bout ce avec quoi
elle a commencé. Un PDF verrouillé, de quelque façon que ce soit, n'est pas découpé : le chapitre se travaille sur le texte.
Un EPUB ou une page web n'ont pas de pages : rien ne change pour eux.

**Une image dans la réponse du lecteur.** Poser un calcul, tracer une figure ou un schéma ne se tape pas. À côté du champ,
un bouton joint une image à la réponse : une photo prise sur le moment, une image du téléphone, ou un dessin fait sur une
feuille de l'écran, au doigt ou au stylet (encre noire sur papier blanc quel que soit le thème, puisque c'est l'image que le
tuteur verra). Ni l'appareil photo ni les images du téléphone ne demandent d'autorisation : ce sont l'application photo et le
sélecteur du téléphone qui font le travail et remettent la seule image choisie (`SocraticCaptureProvider` ne sert qu'à dire à
l'application photo où écrire). Une image par message, avec ou sans texte ; huit au plus par chapitre, parce que chacune
repart avec tous les messages qui la suivent.

L'image n'est jamais gardée telle qu'elle a été prise (`SocraticPictureStore.prepare`) : elle est redressée, réduite à 1 280
points de grand côté, posée sur du blanc et récrite en JPEG. Rien de ce que la photo disait de sa prise n'y reste : ni le
lieu, ni l'heure, ni l'appareil. Elle attend à côté du champ et ne part qu'avec le message. Elle est alors gardée avec le
document (`socratic-pictures/<référence>.jpg`), déposée une fois chez le service comme les pages d'origine, effacée là-bas
au bout de trente jours et déposée de nouveau si la conversation reprend après ; chaque demande la désigne ensuite dans le
message auquel elle était jointe. Il est dit au tuteur de dire d'abord ce qu'il y lit (« Je lis : … »), pour que le lecteur
puisse le corriger s'il a mal lu, puis de juger la réponse comme une réponse écrite ; de dire qu'une image est illisible
plutôt que de deviner ; et de ne rien dire de la personne ni de ce qui l'entoure.

Les images sont gardées à part des conversations, sous un nom à elles dans la synchronisation (`socraticpictures`) : une
version de l'application qui ne les connaît pas les renvoie comme elles sont venues, alors qu'un champ ajouté aux
conversations aurait été perdu au premier passage par un appareil resté à la version précédente (voir 28). Un message
retrouve son image par la référence que l'application écrit sous lui, dans la ligne qu'elle seule écrit et que le tuteur
reçoit : « image jointe à ce message (réf. …) ». Seule la première ligne de ce que l'application écrit sous un message
est lue pour cela, et elle doit être cette ligne-là et rien d'autre : ni ce que la personne tape, ni ce que dit le tuteur, ni
l'idée du plan que l'application recopie plus bas (un texte du modèle, qui lit le livre) ne peuvent joindre une image.

Une image vit tant qu'un message d'une conversation gardée la désigne. La retirer avant l'envoi, ou recommencer le
chapitre, l'efface de l'appareil aussitôt et la note comme effacée : elle ne revient pas d'un autre appareil, et y est
effacée à la synchronisation suivante. Une image que plus aucun message ne désigne sans qu'elle ait été effacée (son message
n'est jamais parti : l'écran a été fermé, l'application arrêtée) est abandonnée quand elle a un jour, à l'ouverture du
tuteur et quand la synchronisation fusionne ce document ; le jour protège l'image gardée à l'instant pour un message qui
part encore, et une image qui attend à côté du champ un nouvel essai est datée de nouveau à cet essai. Les conversations
ont le dernier mot : une image qu'une conversation gardée désigne n'est jamais abandonnée, même notée comme effacée. C'est
le cas d'un chapitre recommencé sur un téléphone et poursuivi sur l'autre : la conversation gardée est celle qui a
continué, et ses images reviennent avec elle. Une première version effaçait sur la seule foi de la note, et perdait alors
les images de la conversation gardée. Si le fichier des conversations ne peut pas être lu, rien n'est abandonné : un
fichier abîmé n'est pas un document sans conversations. De deux noms de dépôt pour une même image, les deux appareils
gardent le plus récent : le service a pu effacer l'autre.

Sur un appareil où l'image n'est pas encore arrivée, la bulle le dit, et le tuteur est interrogé sans elle. Il lui est
alors dit, dans le message même, que l'image n'est pas disponible et de ne pas dire ce qu'elle montre : sans cela il
décrirait, sur la foi de la ligne qui annonce une image, ce qu'il n'a jamais vu.

**Entre deux chapitres.** Une conversation par chapitre : la suivante repart à neuf, ce qui borne son coût et lui évite de
perdre son fil. Elle reçoit ce que le tuteur a conclu sur les chapitres déjà fermés (huit au plus, 500 caractères chacun) et
s'ouvre sur une question de rappel, de mémoire, sur le chapitre travaillé juste avant.

**Seule l'IA en ligne répond.** Un chapitre ne tient pas dans un modèle de téléphone, et mener ce dialogue lui demande plus
qu'il ne donne. Sans clé ou sans accord, l'écran dit ce qu'il faut et mène aux réglages. Si la personne a choisi « IA sur le
téléphone », ce mode ne fonctionne pas, le dit, et n'envoie rien, même avec une clé.

**Ce qui est envoyé, et quand.** Ouvrir l'écran ou un chapitre n'envoie rien. Le modèle est appelé quand la personne appuie
sur « Commencer ce chapitre », puis à chacun de ses messages, et quand elle demande de terminer. Partent alors les consignes,
le titre, l'auteur, la table des matières, le texte du chapitre (150 000 caractères au plus) et la conversation de ce
chapitre. Si la personne a choisi de joindre les pages d'origine, elles sont déposées chez le service juste avant, à ce même
geste et jamais plus tôt, sous un nom qui ne dit rien du livre (`pages-41-55.pdf`). Un dépôt passe par les mêmes contrôles
qu'une demande : la clé, l'accord, et rien pour qui a choisi « IA sur le téléphone », ce que le module d'IA vérifie lui-même.

**Coût.** Les consignes et le chapitre forment un préfixe qui ne change pas tant que le chapitre est le même : il est marqué
pour le cache du service. La conversation l'est aussi (`LlmRequest.cacheConversation`) : elle repart entière à chaque message,
et la marque posée sur le dernier fait que le suivant relit tout ce qui précède au prix du cache. Le cache dure cinq minutes
et se prolonge à chaque lecture : après une pause plus longue, le chapitre est payé une fois de plus au prix d'écriture. Ce
que chaque réponse a consommé est additionné chapitre par chapitre, et la somme est montrée pour le document, comme une
estimation : deux appareils qui travaillent deux chapitres s'additionnent, et un chapitre recommencé garde ce qu'il a coûté.
Une seule demande est en route à la fois, quel que soit le chapitre affiché : tant que le tuteur écrit, rien d'autre ne part.
Un chapitre est fermé d'office à la réponse au soixantième message du lecteur, que le tuteur ait écrit sa marque ou non.

**Ce qui est gardé.** Chaque réponse est enregistrée aussitôt dans le dossier du document (`socratic.json`), la conversation
telle qu'elle a été tenue : les messages du tuteur avec leur plan et leurs marques, ceux du lecteur avec la ligne que
l'application avait ajoutée, pour qu'elle puisse repartir exactement comme elle était. Un chapitre se reprend donc où il a été
laissé. La sauvegarde l'emporte, et la synchronisation aussi (`DocumentWork` nommé `socratic`, voir 28) : sur un autre
téléphone le chapitre se reprend au même endroit, sans rien refaire. De deux versions d'une conversation, celle qui a changé
en dernier est gardée, la même sur les deux appareils ; « Recommencer ce chapitre » laisse une conversation vide et datée,
pour que l'ancienne ne revienne pas d'un autre appareil. Une conversation tenue sur un autre texte (document importé de
nouveau) n'est pas reprise.

**La voix.** Le dialogue peut se tenir sans regarder le texte. Sous chaque message du tuteur, « Écouter » le fait lire par la
voix choisie dans l'application pour sa langue (la langue du message, que le tuteur règle sur celle du lecteur) : aucune voix
nouvelle, aucune voix en ligne. La lecture passe par le lecteur audio de l'application, une phrase par élément, sous le titre
« Tuteur socratique » : c'est à ce titre que l'écran reconnaît sa propre demande, et il n'arrête jamais la lecture d'un livre
qui aurait repris le lecteur audio entre-temps. Ce qui est dit est ce qui est affiché : ni le plan ni les marques. Un réglage
du menu, « Lire les réponses à voix haute », fait lire chaque réponse dès son arrivée ; il est gardé avec les réglages. Sans
voix prête pour la langue, l'écran le dit et mène au choix des voix. Le micro, à côté du champ, dicte la réponse par le
reconnaisseur du téléphone : les mots apparaissent pendant qu'on parle, puis vont dans le champ, où ils restent à relire et à
corriger ; la dictée n'envoie jamais rien d'elle-même, parce qu'un mot mal reconnu deviendrait une réponse fausse jugée comme
telle. Le micro et la voix ne tournent jamais ensemble, et tous deux s'arrêtent quand l'écran est quitté, qu'un message part
ou qu'un autre chapitre est ouvert.

**Ce que la recherche soutient, et ce qu'elle ne soutient pas.** Faire chercher avant de dire, faire redire, interroger de
mémoire plus tard : ces gestes ont des preuves. Qu'un dialogue remplace la lecture d'un texte avec un meilleur résultat n'en a
pas : aucune étude lue ne le montre, et aucune ne porte sur un lecteur qui ne lit pas du tout. Le mode est donc bâti autour de
ce que le lecteur produit, et le chapitre reste à une touche (« Lire ce chapitre dans le livre »).

**Limites connues.** Sans les pages d'origine (un EPUB, une page web, un PDF verrouillé ou sans original, ou le choix du
texte seul), les formules et les figures que le livre garde en image ne sont pas dans le Markdown : le tuteur ne les voit
pas, et il lui est dit de ne pas les deviner. Avec les pages, le tuteur les voit mais le lecteur non : l'écran ne montre pas
encore la figure dont le tuteur parle, il faut ouvrir le livre. Les pages coûtent plusieurs fois le texte seul, d'après les
chiffres du service (jusqu'à 1 568 jetons par page pour son image, en plus de son texte), ce qui n'a pas été mesuré ici. Un
dépôt reste chez le service jusqu'à trente jours après le dernier envoi, même si le document est supprimé du téléphone entre-temps.
Une conversation commencée avec des pages que le service n'a plus, sur un téléphone qui n'a pas le fichier du livre, ne peut
pas continuer là, pas plus que sur un téléphone où ce fichier ne se laisse plus découper : il faut la recommencer sur le
texte. La limite de pages ne change le découpage que là où une unité aurait couru sur plus de vingt-quatre pages (peu de mots
par page) : les conversations tenues sur ces chapitres-là avec les deux versions d'essai précédentes ne sont pas reprises. Un
dépôt dont l'envoi est interrompu peut rester chez le service jusqu'à son effacement, sans rien coûter. La lecture
d'une écriture manuscrite par le modèle n'a pas été mesurée : la documentation du service prévient d'erreurs sur une image
floue, tournée ou très petite. Les images du lecteur alourdissent le fichier « travail de l'IA » du document, qui repart
entier à chaque changement (quelques centaines de kilo-octets par image) : sur un réseau limité, la synchronisation attend le
Wi-Fi au-delà d'un seuil. Un dessin en cours est perdu si l'écran pivote. Une image retirée ou dont le chapitre est
recommencé reste chez le service jusqu'à son effacement au bout de trente jours, et sur un autre appareil qui l'avait déjà
reçue jusqu'à sa synchronisation suivante. Les notes d'effacement sont datées par l'horloge de chaque appareil : un appareil
dont l'horloge avance de plus d'un jour peut prendre pour vieille une image gardée à l'instant sur un autre. Une photo en miroir (certains appareils photo frontaux) n'est pas retournée. Rien
ne vérifie encore ce que le tuteur attribue au texte (pas de contrôle
des citations, pas de second appel qui juge) : l'écran le dit avant de commencer. Le plan est écrit par le modèle et suivi par
ses propres marques : s'il oublie une marque, l'avancement affiché prend du retard jusqu'à la suivante. Quitter le tuteur
pendant qu'il écrit abandonne cette réponse (revenir à la liste des chapitres la garde). Le choix « IA sur le téléphone » est
vérifié par le tuteur juste avant chaque demande, pas par le module d'IA lui-même. Une section faite seulement d'images n'est
pas proposée. La voix lit mal ce qui n'est pas de la prose (une formule, un tableau), et la dictée dépend du reconnaisseur du
téléphone, dont les erreurs sur un français parlé avec accent n'ont pas été mesurées. L'enchaînement mains libres (le micro
qui s'ouvre seul après la voix) n'existe pas : chaque geste reste au lecteur. La réponse arrive d'un bloc. Rien de tout cela
n'a encore tourné avec une vraie clé ni sur un téléphone.

## 33. Ce que cette version ne fait pas

- Étude pilote et mesure de l'efficacité réelle (conception 2.11 et 2.12) : hors de portée d'un logiciel seul.
- Version iOS.
- Voix cloud, import par une connexion Google intégrée (voir 7, 8).
