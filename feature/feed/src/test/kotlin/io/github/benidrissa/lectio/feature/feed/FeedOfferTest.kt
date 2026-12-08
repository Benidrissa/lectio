package io.github.benidrissa.lectio.feature.feed

import io.github.benidrissa.lectio.model.AiEngineKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedOfferTest {
    @Test
    fun nothingIsSaidWhileTheFeederChecks() = assertNull(offerOf(FeederState.Checking))

    @Test
    fun nothingReadMeansNothingToOffer() = assertEquals(false, offerOf(FeederState.NothingToOffer))

    @Test
    fun aReadDocumentIsOffered() = assertEquals(true, offerOf(FeederState.Ready("Titre", AiEngineKind.RULES)))

    @Test
    fun anUnusableDocumentWithAnotherLeftStillOffers() =
        assertEquals(true, offerOf(FeederState.Unusable("Un", FeederState.Why.NO_TEXT, "Deux", AiEngineKind.RULES)))

    @Test
    fun whenTheLastDocumentIsUnusableNothingIsOfferedAnyMore() {
        assertEquals(false, offerOf(FeederState.Unusable("Un", FeederState.Why.NO_TEXT, null, AiEngineKind.RULES)))
        assertEquals(false, offerOf(FeederState.Unusable("Un", FeederState.Why.MISSING, null, null)))
    }

    @Test
    fun aDocumentThatGaveNothingNewOffersTheNextOneOrNothing() {
        assertEquals(true, offerOf(FeederState.NothingNew("Un", "Deux", AiEngineKind.RULES)))
        assertEquals(false, offerOf(FeederState.NothingNew("Un", null, AiEngineKind.RULES)))
    }
}
