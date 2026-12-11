package app.gumpaper.ink

/**
 * The ink pipeline lives here: front-buffered wet ink, brushes from immutable brush-style
 * snapshots, the shared grain renderer for pencil and wax, byte-bounded mesh and tile caches,
 * and the CPU tile renderer with its optional per-tile layer (ENG-12). See the architecture
 * proposal; built after the owner agrees it.
 */
internal object InkModule
