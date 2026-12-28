package app.gumpaper.core

/**
 * A number as it was written down earlier, or null. "NaN" and "Infinity" read as numbers too, but
 * a place or a size made of one can't be drawn, and as it is remembered, at no later start either.
 */
fun String.finiteDouble(): Double? = toDoubleOrNull()?.takeIf(Double::isFinite)
fun String.finiteFloat(): Float? = toFloatOrNull()?.takeIf(Float::isFinite)
