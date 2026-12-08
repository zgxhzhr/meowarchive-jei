# NOTICE — MeowArchive fork of Just Enough Items

Fork of [mezz/JustEnoughItems](https://github.com/mezz/JustEnoughItems), branch `1.21.1`
(upstream commit `ad3a87f`). Upstream is MIT licensed — see `LICENSE.txt`, kept unchanged.

## Changes in this fork

Recipe image export support (used by the MeowArchive exporter mod):

- `Library/.../library/export/RecipeExportSupport.java` — new. Global switch that makes
  slot rendering skip ingredients / candidate badges / hover highlight, plus collection
  of slot rectangles during a render pass.
- `Library/.../library/export/RecipeExportRenderer.java` — new. Renders one recipe layout
  offscreen into a `TextureTarget` and returns the cropped image together with slot bounds.
  Slot coordinates are converted with two bases, because JEI categories mix layout-relative
  and hard-coded slot positions.
- `Library/.../library/gui/ingredients/RecipeSlot.java` — `draw(...)` records the slot rect
  and returns early when the export switch is active (background is still drawn).
- `NeoForge/.../neoforge/export/RecipeDumpTrigger.java` — new, development aid
  (`jei_dump.txt` trigger, per-tick progress bar, per-recipe logging). Intended to be
  removed once the exporter mod drives the API directly.
- `NeoForge/.../neoforge/JustEnoughItems.java` — registers the debug trigger listeners.

Upstream behaviour is unchanged when no export is running.
