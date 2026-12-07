package io.github.benidrissa.lectio.text

/**
 * Function words of French and English: the words that say nothing about what a text is about. The French list is the Snowball list
 * widened with the forms met in real prose (verb forms of être and avoir, elided clitics, common adverbs and prepositions); the English
 * one is the usual Snowball list with the contractions that [Words.tokens] keeps whole.
 */
internal object StopWords {
    val french: Set<String> =
        (
            "a à â abord afin ai aie aient aies ait alors après as assez au aucun aucune auprès auquel aura aurai auraient aurais aurait auras " +
                "aurez auriez aurions aurons auront aussi autant autre autres autrui aux auxquelles auxquels avaient avais avait avant avec " +
                "avez aviez avions avoir avons ayant ayez ayons beaucoup bien c ça car ce ceci cela celle celles celui cependant certain " +
                "certaine certaines certains ces cet cette ceux chaque chez ci comme comment contre d dans de dedans dehors déjà delà depuis " +
                "des desquelles desquels dès dessous dessus devant devrait doit doivent donc dont du duquel durant eh elle elles en encore " +
                "enfin ensuite entre envers es est et étaient étais était étant étiez étions été étée étées étés êtes étaient étant être eu " +
                "eue eues eûmes eurent eus eusse eussent eusses eussiez eussions eut eût eûtes eux faire fais faisaient faisait faisant fait " +
                "faites faut fois font furent fus fusse fussent fusses fussiez fussions fut fût fûmes fûtes grâce hormis hors ici il ils j " +
                "jamais je jusqu jusque l la là laquelle le lequel les lesquelles lesquels leur leurs lors lorsqu lorsque lui m ma mais malgré " +
                "me même mêmes mes mien mienne miennes miens moi moins mon n ne ni non nos notamment notre nôtre nôtres nous on ont ou où oui " +
                "par parce parfois parmi pas pendant peu peut peuvent peux plus plusieurs pour pourquoi pourtant pourrait pourraient pouvoir " +
                "près puis puisqu puisque qu quand quant quasi que quel quelle quelles quelque quelques quels qui quiconque quoi quoique " +
                "quoiqu s sa sans sauf se selon sera serai seraient serais serait seras serez seriez serions serons seront ses si sien sienne " +
                "siennes siens sinon soi soient sois soit sommes son sont sous soyez soyons suis sur t ta tandis tant te tel telle telles tels " +
                "tes toi ton tous tout toute toutes très trop tu un une unes uns vers via voici voilà vos votre vôtre vôtres vous vu y"
        ).split(' ').filter { it.isNotEmpty() }.toSet()

    val english: Set<String> =
        (
            "a about above after again against all also am an and any are aren't as at be because been before being below between both but " +
                "by can can't cannot could couldn't did didn't do does doesn't doing don't down during each either else ever every few for " +
                "from further had hadn't has hasn't have haven't having he he'd he'll he's her here here's hers herself him himself his how " +
                "how's however i i'd i'll i'm i've if in into is isn't it it's its itself just let's may me might more most mustn't my myself " +
                "neither no nor not of off on once one only onto or other ought our ours ourselves out over own same shan't she she'd she'll " +
                "she's should shouldn't so some such than that that's the their theirs them themselves then there there's these they they'd " +
                "they'll they're they've this those though through thus to too under until up upon us very was wasn't we we'd we'll we're " +
                "we've were weren't what what's when when's where where's whether which while who who's whom whose why why's will with " +
                "won't would wouldn't yet you you'd you'll you're you've your yours yourself yourselves s t d ll m re ve"
        ).split(' ').filter { it.isNotEmpty() }.toSet()

    fun isStopword(word: String): Boolean = word in french || word in english
}
