package app.gumpaper.core.input

// Spec: TOOL-10, AC-49, PERF-12

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PenSteadyTest {
    private val light = 0.25f

    /** Where a hand is at a time in ms, in mm. */
    private fun interface Hand { fun at(t: Double): Pair<Double, Double> }
    private fun straight(mmPerS: Double) = Hand { t -> 10 + mmPerS * t / 1000 * 0.8 to 20 + mmPerS * t / 1000 * 0.6 }
    /** Joined-up loops [high] mm high, at the speed of quick small writing. */
    private fun loops(high: Double, turnsPerS: Double = 5.0) = Hand { t ->
        val a = 2 * PI * turnsPerS * t / 1000
        10 + 10 * t / 1000 + high / 2 * sin(a) to 20 + high / 2 * cos(a)
    }

    private class Run(val raw: List<PenSample>, val out: List<PenSample>, val tips: List<Pair<Double, Double>>, val dropped: Int, val longestWait: Long, val held: Int)

    /** Writes for [ms] with a pen that reports every [every] ms, trembles by [noise] mm, and is changed by [glitch]. */
    private fun write(hand: Hand, amount: Float, ms: Int = 1500, every: Double = 1000 / 240.0, noise: Double = 0.0, glitch: (Int, PenSample) -> PenSample = { _, s -> s }): Run {
        val r = Random(7); val steady = PenSteady(amount)
        val raw = ArrayList<PenSample>(); val out = ArrayList<PenSample>(); val tips = ArrayList<Pair<Double, Double>>()
        var wait = 0L; var held = 0
        val n = (ms / every).toInt()
        for (i in 0..n) {
            val (x, y) = hand.at((i * every).toLong().toDouble())
            val s = glitch(i, PenSample((x + r.nextGaussian() * noise).toFloat(), (y + r.nextGaussian() * noise).toFloat(), 0.5f, (i * every).toLong()))
            raw += s
            when (i) { 0 -> out += steady.down(s); n -> steady.up(s) { out += it; wait = maxOf(wait, s.timeMs - it.timeMs) }
                else -> steady.move(s) { out += it; wait = maxOf(wait, s.timeMs - it.timeMs); if (it.timeMs < s.timeMs) held++ } }
            tips += out.last().x.toDouble() + steady.leadX to out.last().y.toDouble() + steady.leadY
        }
        return Run(raw, out, tips, steady.dropped, wait, held)
    }

    private fun rms(v: List<Double>) = sqrt(v.sumOf { it * it } / v.size)
    /** How far each point is off the line that [straight] draws. */
    private fun offLine(p: List<PenSample>) = p.drop(20).map { (it.x - 10) * -0.6 + (it.y - 20) * 0.8 }
    /** How much the line's direction shakes from point to point, which is what the eye sees as jitter. */
    private fun kinks(p: List<PenSample>) = rms(offLine(p).zipWithNext { a, b -> b - a })
    /** How far each point is from the nearest place on the hand's own path. */
    private fun offPath(run: Run, hand: Hand): List<Double> {
        val path = (0..run.raw.last().timeMs.toInt() * 4).map { hand.at(it / 4.0) }
        return run.out.drop(5).dropLast(1).map { s -> val i = (s.timeMs * 4).toInt(); path.subList(maxOf(0, i - 160), minOf(path.size, i + 40)).minOf { hypot(it.first - s.x, it.second - s.y) } }
    }

    private fun farthest(p: List<PenSample>, hand: Hand) = p.maxOf { s -> val (x, y) = hand.at(s.timeMs.toDouble()); hypot(s.x - x, s.y - y) }

    @Test fun noneLeavesEveryPointAlone() {
        val r = write(straight(30.0), 0f, noise = 0.08) { i, s -> if (i == 100) PenSample(s.x + 40, s.y, s.pressure, s.timeMs) else s }
        assertEquals(r.raw, r.out, "the very same points, jumps too")
    }

    @Test fun lightSmoothingCalmsATremblingLine() {
        for ((speed, share) in listOf(10.0 to 0.25, 30.0 to 0.4, 80.0 to 0.6)) {
            val before = write(straight(speed), 0f, noise = 0.08); val after = write(straight(speed), light, noise = 0.08)
            assertTrue(kinks(after.out) < share * kinks(before.out), "at $speed mm/s: ${kinks(after.out)} of ${kinks(before.out)}")
        }
    }

    @Test fun moreSmoothingIsCalmer() {
        val shakes = listOf(0f, 0.1f, 0.25f, 0.5f, 1f).map { kinks(write(straight(30.0), it, noise = 0.08).out) }
        assertEquals(shakes.sortedDescending(), shakes)
    }

    @Test fun smallLettersKeepTheirShape() {
        for (high in listOf(1.5, 2.5, 5.0)) {
            val hand = loops(high); val off = offPath(write(hand, light), hand).max()
            assertTrue(off < 0.07, "loops $high mm high are $off mm off")
        }
    }

    @Test fun theInkReachesThePenAtEverySpeed() {
        for (amount in listOf(0.1f, light, 0.5f, 1f)) for (speed in listOf(5.0, 30.0, 150.0, 400.0)) {
            val r = write(straight(speed), amount)
            for (i in r.raw.size / 2 until r.raw.size) assertTrue(hypot(r.raw[i].x - r.tips[i].first, r.raw[i].y - r.tips[i].second) < 0.05, "at $speed mm/s and $amount")
        }
        val r = write(loops(2.5), light)
        assertTrue(r.raw.indices.drop(20).all { hypot(r.raw[it].x - r.tips[it].first, r.raw[it].y - r.tips[it].second) < 0.06 }, "in small letters too")
    }

    @Test fun theLineNeverTrailsFarBehind() {
        // A trembling pen that starts, stops and turns suddenly.
        val hand = Hand { t -> val k = (t / 150).toInt(); 10 + abs(t / 150 % 2 - 1) * 20 to 20.0 + k }
        for (amount in listOf(light, 1f)) {
            val r = write(hand, amount, ms = 1450, noise = 0.05)
            assertEquals(r.raw.size, r.out.size)
            for (i in r.raw.indices) assertTrue(hypot(r.raw[i].x - r.out[i].x, r.raw[i].y - r.out[i].y) <= PenSteady.STRONG_MM * amount * PenSteady.LEASH + 0.001f)
        }
    }

    @Test fun aLineEndsWhereThePenLifts() {
        val r = write(straight(150.0), 1f)
        assertEquals(r.raw.last().x, r.out.last().x); assertEquals(r.raw.last().y, r.out.last().y)
    }

    @Test fun aStrayJumpIsDropped() {
        for (hand in listOf(straight(10.0), straight(150.0), loops(3.0))) for (far in listOf(6f, 15f, 80f)) for (long in 1..3) {
            // Up to three points in a row far away, as a faulty pen or digitizer reports.
            val r = write(hand, light, noise = 0.03) { i, s -> if (i in 150 until 150 + long && (far > 14 || long == 1)) PenSample(s.x + far, s.y - far, s.pressure, s.timeMs) else s }
            assertTrue(farthest(r.out, hand) < 0.6, "$far mm for $long points leaves ${farthest(r.out, hand)}")
        }
    }

    @Test fun aJumpJustBeforeThePenLiftsIsDropped() {
        val hand = straight(40.0)
        val r = write(hand, light) { i, s -> if (i >= 359) PenSample(s.x + 30, s.y, s.pressure, s.timeMs) else s }
        assertTrue(farthest(r.out, hand) < 0.6)
    }

    /** As Dillon's tablet does: a millimetre or so off, with or before the report whose pressure collapses, and the lift in the same place. */
    @Test fun theHookATabletAddsAsThePenLiftsIsDropped() {
        for (hand in listOf(straight(10.0), straight(60.0), loops(3.0, 3.0))) for (early in 0..1) for (far in listOf(0.7f, 1.2f)) for (way in 0..3) {
            val a = way * PI / 2; val dx = (far * cos(a)).toFloat(); val dy = (far * sin(a)).toFloat()
            var held: PenSample? = null
            val r = write(hand, light) { i, s -> when {
                i == 359 -> PenSample(s.x + dx, s.y + dy, 0.2f, s.timeMs).also { held = it }
                i == 360 -> held!!.let { PenSample(it.x, it.y, it.pressure, s.timeMs) }
                i == 358 && early == 1 -> PenSample(s.x + dx, s.y + dy, 0.47f, s.timeMs)
                else -> s
            } }
            val off = r.out.takeLast(4).maxOf { p -> (1300..1540).minOf { t -> val (x, y) = hand.at(t.toDouble()); hypot(x - p.x, y - p.y) } }
            assertTrue(off < 0.15, "$far mm off, $early early, way $way leaves $off")
        }
    }

    /** As recorded: nearly at rest, then a dead straight run of a few reports, a millimetre each, with the pressure unchanged, and a lift. */
    @Test fun aDashMadeUpAsThePenLiftsIsDropped() {
        for (hand in listOf(Hand { 10.0 to 20.0 }, straight(10.0), straight(50.0))) for (long in 2..5) for (first in listOf(1f, 2f)) {
            val r = write(hand, light, noise = 0.01) { i, s -> (i - 360 + long).let { k -> if (k >= 0) PenSample(s.x - first - 0.8f * k, s.y - 0.7f * (first + 0.8f * k), s.pressure, s.timeMs) else s } }
            assertTrue(farthest(r.out, hand) < 1.3, "$long reports, $first mm at first, leave ${farthest(r.out, hand)}")
        }
    }

    @Test fun aPenThatPressesLessButWritesOnLosesNothing() {
        val r = write(straight(60.0), light) { i, s -> PenSample(s.x, s.y, if (i >= 100) 0.1f else 0.6f, s.timeMs) }
        assertEquals(0, r.dropped); assertEquals(r.raw.size, r.out.size)
        assertEquals(r.raw.last().x, r.out.last().x)
    }

    @Test fun ordinaryWritingIsNeverLostAndHardlyEverHeldBack() {
        for (every in listOf(1000 / 360.0, 1000 / 240.0, 1000 / 120.0)) for (hand in listOf(straight(30.0), straight(500.0), loops(2.0), loops(8.0), loops(15.0, 6.0))) {
            val r = write(hand, light, every = every, noise = 0.05)
            val which = "every $every ms, ${hand.at(100.0)}"
            assertEquals(0, r.dropped, which); assertTrue(r.held <= 3 && r.longestWait <= every + 1, "$which: ${r.held} waited, ${r.longestWait} ms"); assertEquals(r.raw.size, r.out.size)
        }
    }

    @Test fun aRealFlickIsBelievedOnceItLasts() {
        // The pen rests, then shoots off at 1.5 metres a second.
        val hand = Hand { t -> (if (t < 500) 10.0 else 10 + (t - 500) * 1.5) to 20.0 }
        val r = write(hand, light, ms = 580)
        assertEquals(0, r.dropped); assertEquals(r.raw.size, r.out.size)
        assertTrue(r.longestWait <= 30, "waited ${r.longestWait} ms")
    }

    @Test fun aPenThatReallyIsElsewhereIsFollowed() {
        val r = write(straight(20.0), light) { i, s -> if (i >= 100) PenSample(s.x + 60, s.y, s.pressure, s.timeMs) else s }
        assertEquals(r.raw.size, r.out.size, "nothing is lost once the jump lasts")
        assertTrue(hypot(r.raw[150].x - r.out[150].x, r.raw[150].y - r.out[150].y) < 0.5)
    }

    @Test fun aRestingPenStaysPut() {
        val r = write(Hand { 10.0 to 20.0 }, light, noise = 0.05)
        assertTrue(rms(r.out.drop(20).dropLast(1).map { it.x - 10.0 }) < 0.025)
    }

    @Test fun aQuickBackAndForthTremorIsHalvedAtLeast() {
        // As the emulator's SmoothingTest writes it: 50 mm/s, every other point 0.12 mm up or down, one far away.
        val r = write(Hand { t -> 10 + t * 0.05 to 20.0 }, light, ms = 320, every = 4.0) { i, s ->
            val shake = if (i % 2 == 0) 0.12f else -0.12f
            if (i == 40) PenSample(s.x + 25, s.y + 25, s.pressure, s.timeMs) else PenSample(s.x, s.y + shake, s.pressure, s.timeMs) }
        val off = r.out.drop(10).dropLast(2).map { it.y - 20.0 }
        assertTrue(rms(off) < 0.06 && off.maxOf(::abs) < 0.13, "shakes by ${rms(off)}, at most ${off.maxOf(::abs)}")
    }
}
