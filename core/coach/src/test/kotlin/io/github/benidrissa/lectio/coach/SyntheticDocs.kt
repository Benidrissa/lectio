package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocumentContent

/** One synthetic document for each type, written with the clues the design lists in 2.4. */
internal object SyntheticDocs {
    fun article(): DocumentContent =
        doc {
            h(1, "Effets du survol sur la mémoire des idées principales")
            p("DOI : https://doi.org/10.1037/a0016995")
            p("Mots-clés : lecture, survol, mémoire")
            h(2, "Résumé")
            p("Nous comparons trois conditions de lecture auprès d'étudiants. " + filler(90))
            h(2, "Introduction")
            p("Les travaux antérieurs (Duggan et Payne, 2009) décrivent le survol. " + filler(80))
            p("D'autres équipes (Rayner et al., 2016) étudient la vitesse. " + filler(80, 3))
            h(2, "Méthode")
            h(3, "Participants")
            p("Trente-deux étudiants ont pris part à l'étude (Pan et Sana, 2021). " + filler(70))
            h(3, "Procédure")
            p(filler(90, 2))
            h(2, "Résultats")
            p("Le groupe qui survolait a mieux retenu les idées importantes (Myers et al., 2024). " + filler(80))
            image()
            caption("Figure 1. Temps passé sur chaque paragraphe selon la condition.")
            h(2, "Discussion")
            p("Ces résultats confirment ceux de Bugg et McDaniel (2012) et de Dunlosky et al. (2013). " + filler(90))
            h(2, "Conclusion")
            p("Le survol aide à retenir l'essentiel, pas les détails. " + filler(40))
            h(2, "Références")
            ref("Duggan, G. B., et Payne, S. J. (2009). Text skimming. https://doi.org/10.1037/a0016995")
            ref("Rayner, K. et al. (2016). So much to read. https://doi.org/10.1177/1529100615623267")
            ref("Dunlosky, J. et al. (2013). Improving students' learning. https://doi.org/10.1177/1529100612453266")
        }

    fun textbook(): DocumentContent =
        doc {
            h(1, "Chapitre 1 : Les fractions")
            p("Objectifs d'apprentissage : savoir additionner deux fractions. " + filler(60))
            h(2, "Définitions")
            p("Définition 1.1 : une fraction est un quotient de deux entiers. " + filler(30))
            p("Définition 1.2 : le dénominateur ne peut pas être nul. " + filler(30, 2))
            p("Exemple 1 : la moitié de six vaut trois. " + filler(30, 4))
            p("À retenir : on additionne les numérateurs quand les dénominateurs sont égaux. " + filler(25))
            p("Remarque : une fraction peut se simplifier. " + filler(25, 5))
            h(2, "Exercices")
            li("Exercice 1 : calculer la somme de deux fractions simples.")
            li("Exercice 2 : simplifier chaque fraction de la liste.")
            h(1, "Chapitre 2 : Les proportions")
            p("Définition 2.1 : deux grandeurs sont proportionnelles quand leur rapport est constant. " + filler(40))
            p("Théorème 2.2 : le produit en croix donne la quatrième valeur. " + filler(40, 3))
            fillerParagraphs(3, 50)
            h(2, "Exercices")
            li("Exercice 3 : résoudre trois problèmes de proportionnalité.")
        }

    fun report(): DocumentContent =
        doc {
            h(1, "Rapport d'activité du service des achats")
            h(2, "Synthèse")
            p(filler(80))
            h(2, "Contexte et enjeux")
            fillerParagraphs(2, 60)
            h(2, "Diagnostic")
            fillerParagraphs(2, 60, 2)
            table()
            h(2, "Recommandations")
            li("Regrouper les commandes de trois sites voisins.")
            li("Relire les fiches avant leur envoi.")
            h(2, "Calendrier")
            p(filler(50, 4))
            h(2, "Annexes")
            h(3, "Annexe A")
            p(filler(50, 6))
        }

    fun essay(): DocumentContent =
        doc {
            val argument =
                "Cependant, la liberté ne se réduit pas à l'absence de contrainte. En effet, chaque époque redéfinit ce qu'elle appelle progrès. " +
                    "Ainsi, le débat reste ouvert, et il faut en convenir. Certes, l'argument semble solide ; pourtant il laisse une difficulté entière. " +
                    "Par conséquent, la question de fond demeure, et nous devons la poser autrement. Toutefois, une thèse aussi large appelle des nuances."
            for (chapter in 1..5) {
                h(1, "Chapitre $chapter")
                repeat(18) { p("$argument $argument") }
            }
        }

    fun narrative(): DocumentContent =
        doc {
            for (chapter in 1..4) {
                h(1, "Chapitre $chapter")
                repeat(6) {
                    p("Elle ouvrit la porte et regarda la rue vide. Le vent soufflait sur les toits, et personne ne passait plus depuis longtemps.")
                    p("— Tu viens ? demanda-t-il en se retournant.")
                    p("— Non, répondit-elle en souriant. Pas ce soir.")
                    p("Il haussa les épaules, sortit sans un mot et disparut au coin de la rue.")
                    p("— Alors à demain, dit-il enfin.")
                }
            }
        }
}
