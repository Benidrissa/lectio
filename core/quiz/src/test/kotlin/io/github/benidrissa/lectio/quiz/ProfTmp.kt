package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.partOf
import java.lang.management.ManagementFactory
import org.junit.Test

class ProfTmp {
    private fun cpu() = ManagementFactory.getThreadMXBean().currentThreadCpuTime / 1_000_000
    @Test
    fun prof() {
        val vocabulary = List(1500) { i -> "mot" + Integer.toString(i, 26).map { ('a' + it.digitToInt(26)) }.joinToString("") }
        val random = java.util.Random(7)
        fun sentence(): String {
            val words = List(11 + random.nextInt(8)) { vocabulary[random.nextInt(vocabulary.size)] }
            return "Le " + words.joinToString(" ") + " reste une idée centrale du chapitre."
        }
        val raw = ArrayList<RawBlock>()
        for (chapter in 1..40) {
            raw.add(RawBlock(BlockKind.HEADING, "Chapitre $chapter : sujet ${vocabulary[chapter]}", 1))
            for (section in 1..25) {
                raw.add(RawBlock(BlockKind.HEADING, "$chapter.$section Notion ${vocabulary[chapter * 25 + section]}", 2))
                repeat(40) { raw.add(RawBlock(BlockKind.PARAGRAPH, sentence() + " " + sentence() + " " + sentence())) }
            }
        }
        val content = Articles.content(raw, "fr")
        val section = content.sections.first { it.title.startsWith("Chapitre 21") }
        val part = content.partOf(section.index)
        repeat(2) {
            var t = cpu()
            val index = DocIndex(content, "fr", part.firstBlock, part.lastBlock)
            println("PROF index ${cpu() - t} ms sections=${index.sections.size} sentences=${index.sections.sumOf { it.sentences.size }}")
            t = cpu()
            val scope = Scope.sections(index, io.github.benidrissa.lectio.model.PlanFocus.WHOLE_DOCUMENT)
            println("PROF scope ${cpu() - t}")
            t = cpu()
            val w = RuleQuestionWriter(index)
            val v = Variety()
            val taken = HashSet<String>()
            for (s in scope.take(12)) w.write(s, 1, v, taken)
            println("PROF rules.write x12 ${cpu() - t}")
            t = cpu()
            for (s in scope.take(12)) Centrality.scoreAll(s, index, 45)
            println("PROF scoreAll x12 ${cpu() - t}")
            t = cpu()
            val picker = IdeaPicker(index)
            val target = picker.target(scope)
            println("PROF target ${cpu() - t}")
            t = cpu()
            val shares = picker.allocate(scope, target)
            val chosen = ArrayList<Idea>()
            for ((i, s) in scope.withIndex()) if (shares[i] > 0) chosen.addAll(picker.fromRules(s, shares[i], chosen))
            println("PROF fromRules ${cpu() - t} ideas=${chosen.size}")
        }
    }
}
