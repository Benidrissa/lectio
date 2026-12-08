package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Surprise
import io.github.benidrissa.lectio.model.SurpriseContext
import io.github.benidrissa.lectio.model.SurprisePolicy

/** The policy the service uses: it answers exactly what [SurpriseDraw.draw] answers. */
object DefaultSurprisePolicy : SurprisePolicy {
    override fun draw(seed: Long, ctx: SurpriseContext): Surprise? = SurpriseDraw.draw(seed, ctx)
}
