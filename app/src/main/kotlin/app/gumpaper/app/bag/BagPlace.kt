package app.gumpaper.app.bag

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents

/** Where the bag lies open (BAG-05): its divider, and the holder open on it, if any. */
class BagPlace(val divider: Id?, val holder: Id? = null) {
    /** As far as [bag] still has it: on a divider that is gone, the pens' one, and nothing open that isn't there. */
    fun within(bag: BagContents): BagPlace {
        val dividers = bag.liveDividers
        val on = divider?.takeIf { d -> dividers.any { it.id == d } } ?: (dividers.getOrNull(2) ?: dividers.firstOrNull())?.id
        return BagPlace(on, holder?.takeIf { h -> on != null && bag.containersOn(on).any { it.container.id == h && it.container.kind.opens } })
    }
}
