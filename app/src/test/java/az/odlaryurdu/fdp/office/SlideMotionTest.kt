package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.XmlScanner
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlideMotionTest {
    private val box = floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f)

    private fun node(xml: String) = XmlScanner(xml.byteInputStream()).use { it.tree() }

    /** An effect as PowerPoint writes it. */
    private fun effect(shape: Int, preset: Int, kind: String = "entr", node: String = "clickEffect", sub: Int = 0, delay: Int = 0, inner: String = """<p:animEffect transition="in" filter="fade"><p:cBhvr><p:cTn dur="500"/>TARGET</p:cBhvr></p:animEffect>""", para: Int? = null, more: String = "") = """<p:par><p:cTn presetID="$preset" presetClass="$kind" presetSubtype="$sub" nodeType="$node" $more><p:stCondLst><p:cond delay="$delay"/></p:stCondLst><p:childTnLst><p:set><p:cBhvr><p:cTn dur="1"/>TARGET</p:cBhvr></p:set>$inner</p:childTnLst></p:cTn></p:par>"""
        .replace("TARGET", """<p:tgtEl><p:spTgt spid="$shape">${if (para == null) "" else """<p:txEl><p:pRg st="$para" end="$para"/></p:txEl>"""}</p:spTgt></p:tgtEl>""")
    private fun click(vararg groups: String) = """<p:par><p:cTn><p:stCondLst><p:cond delay="indefinite"/></p:stCondLst><p:childTnLst>${groups.joinToString("")}</p:childTnLst></p:cTn></p:par>"""
    private fun group(delay: Int, vararg effects: String) = """<p:par><p:cTn><p:stCondLst><p:cond delay="$delay"/></p:stCondLst><p:childTnLst>${effects.joinToString("")}</p:childTnLst></p:cTn></p:par>"""
    private fun steps(vararg clicks: String) = SlideMotion.steps(node("""<p:timing><p:tnLst><p:par><p:cTn nodeType="tmRoot"><p:childTnLst><p:seq><p:cTn nodeType="mainSeq"><p:childTnLst>${clicks.joinToString("")}</p:childTnLst></p:cTn></p:seq></p:childTnLst></p:cTn></p:par></p:tnLst></p:timing>"""))

    @Test fun readsSteps() {
        val steps = steps(
            click(group(0, effect(3, 10, node = "afterEffect"))),
            click(group(0, effect(4, 2, sub = 8), effect(5, 22, sub = 4, node = "withEffect", delay = 250)), group(750, effect(6, 1, node = "afterEffect", inner = ""))),
        )
        assertEquals(listOf(listOf(3), listOf(4, 5, 6)), steps.map { s -> s.map { it.shape } })
        assertEquals(listOf(Move.Kind.FLY, Move.Kind.WIPE, Move.Kind.APPEAR), steps[1].map { it.kind })
        assertEquals(listOf(0, 250, 750), steps[1].map { it.begin })
        assertEquals(-1, steps[1][0].dx)
        assertEquals(1, steps[1][1].dy)
        assertEquals(listOf(emptyList<Move>()), SlideMotion.steps(null))
        // Two in a row that need no tap follow each other.
        assertEquals(listOf(0, 500), steps(click(group(0, effect(3, 10, node = "afterEffect"))), click(group(0, effect(4, 10, node = "afterEffect")))).single().map { it.begin })
    }

    @Test fun posesThings() {
        val steps = steps(click(group(0, effect(4, 2, sub = 4))), click(group(0, effect(4, 10, "exit"))))
        val moves = steps.flatMapIndexed { i, s -> s.map { i to it } }
        fun at(step: Int, time: Float) = SlideMotion.pose(moves, step, time, box)
        assertFalse(at(0, 9999f).seen)
        assertTrue(at(1, 0f).seen)
        // It comes from just below the slide.
        assertEquals(0.6f, at(1, 0f).y, 1e-4f)
        assertEquals(0f, at(1, 500f).y, 0f)
        assertEquals(0.5f, at(2, 250f).alpha, 1e-4f)
        assertFalse(at(2, 500f).seen)
        assertTrue(at(1, Float.MAX_VALUE).seen)
    }

    @Test fun stressesAndMovesThings() {
        fun one(inner: String, preset: Int, kind: String, more: String = "") = steps(click(group(0, effect(4, preset, kind, inner = inner, more = more))))
        val spin = one("""<p:animRot by="21600000"><p:cBhvr><p:cTn dur="2000"/>TARGET</p:cBhvr></p:animRot>""", 8, "emph", """repeatCount="indefinite"""")
        fun pose(s: List<List<Move>>, step: Int, time: Float) = SlideMotion.pose(s.flatMapIndexed { i, m -> m.map { i to it } }, step, time, box)
        assertEquals(90f, pose(spin, 1, 500f).turn, 1e-2f)
        assertEquals(90f, pose(spin, 1, 2500f).turn, 1e-2f)
        val grow = one("""<p:animScale><p:cBhvr><p:cTn dur="1000"/>TARGET</p:cBhvr><p:by x="150000" y="150000"/></p:animScale>""", 6, "emph")
        assertEquals(1.5f, pose(grow, 1, 5000f).wide, 1e-4f)
        val path = one("""<p:animMotion path="M 0 0 L 0.25 0 L 0.25 -0.5 E"><p:cBhvr><p:cTn dur="1000"/>TARGET</p:cBhvr></p:animMotion>""", 0, "path")
        assertEquals(0.25f, pose(path, 1, 500f).x, 1e-3f)
        assertEquals(-0.5f, pose(path, 1, 1000f).y, 1e-3f)
        assertTrue(pose(path, 0, 0f).seen)
    }

    @Test fun readsWays() {
        assertArrayEquals(floatArrayOf(0f, 0f, 0.1f, -0.2f, 0f, 0f), SlideMotion.path("M 0,0 l .1 -2e-1 Z"), 1e-5f)
        assertEquals(26, SlideMotion.path("M 0 0 C 0.1 0 0.2 0.1 0.2 0.2")!!.size)
        for (bad in listOf("", "M", "Q 1 2 3", "M 0 0", "L L L", "C 1 2", "M 0 0 L 1")) assertNull(bad, SlideMotion.path(bad))
    }

    @Test fun readsTurns() {
        fun turn(xml: String) = SlideMotion.turn(node(xml))
        assertEquals(Turn.Kind.NONE, SlideMotion.turn(null).kind)
        turn("""<p:transition spd="slow"><p:push dir="u"/></p:transition>""").let { assertEquals(listOf(Turn.Kind.PUSH, 0, 1, 1000), listOf(it.kind, it.dx, it.dy, it.length)) }
        assertEquals(Turn.Kind.FADE, turn("""<p:transition><p:fade/></p:transition>""").kind)
        assertEquals(500, turn("""<p:transition><p:something/></p:transition>""").length)
    }
}
