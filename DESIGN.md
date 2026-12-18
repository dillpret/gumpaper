# GumPaper design direction

Pinned by the owner on 2026-12-18, after the first visual pass was judged "ok but not great"
next to the prototype and the approved HTML mockups (artifact "GumPaper screens and flow").

## World

Japanese and Korean study stationery is the starting direction: frosted pastel plastics,
rounded ends, tidy grids, small cute details, kraft paper and washi. Two alternative worlds
exist as tool **body looks** in the workshop, never as the base UI:

- **Soft** (default): frosted pastel barrels, dotted soft grips, ink-coloured clickers.
- **Academia**: ink-tinted black lacquer, dark green or wooden barrels, brass bands and nibs.
- **Pop** (dopamine maximalist): bright colour blocks, polka dots, candy stripes, sparkle.

## Rules

- **No perfect points.** Every tip bends in and ends in a round nub; chisels have rounded
  corners; tab and label shapes have soft corners. No hard triangles anywhere.
- **Chrome type is Nunito Bold** (bundled). Scripture uses the binding's own fonts.
- **Light chrome:** Catppuccin Latte text (#4C4F69) and lavender accent (#7287FD) on warm cream
  cards (#FBF6EA, #FFFDF6) over a kraft desk (#E9DCC4). Shadows are warm brown, not grey.
- **Dark chrome:** Catppuccin Mocha. It must look right beside night papers (#232838 and other
  dark blues and greys) with light inks; every dark-mode screenshot set includes one.
- **Shapes:** soft rounded squares (16 dp) for buttons, stitched dashed edges on fabric and
  leather, gentle drop shadows. Avoid capsules with hard outlines and flat grey panels.
- **Lighting:** from the upper left on every drawn object.

## Process

The impeccable skill lives in `.claude/skills/impeccable` (Apache-2.0). Its web launcher is
blocked in our build container, so read this file, PRODUCT.md and the skill's references
(`craft-floor.md`, `android.md`) directly. Check every visual change in CI screenshots, light
and dark, before handing it over.
