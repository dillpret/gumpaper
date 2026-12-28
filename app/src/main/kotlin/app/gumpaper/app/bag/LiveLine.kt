package app.gumpaper.app.bag

import app.gumpaper.app.surface.WetInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.model.BrushStyle

/** The line under the pen on the bag: [stroke] is the ink it would leave now, in [style], and [wet] draws it without building it all again for each new point. */
class LiveLine(val stroke: LabelInk.Stroke, val style: BrushStyle, val wet: WetInk)
