package cn.paperforge.app

import cn.paperforge.app.model.*
import org.junit.Assert.*
import org.junit.Test

class SpreadPickTest {
    private fun quad(vararg p: Float) = Quad(List(4) { PointN(p[2 * it], p[2 * it + 1]) })

    /** An open book seen a little from below and the left: the right page further away, the gutter at .5. */
    private val spread = quad(.05f, .25f, .95f, .30f, .92f, .78f, .08f, .80f)

    @Test
    fun unitInvertsTheSquareMap() {
        listOf(PointN(.2f, .3f), PointN(.5f, .5f), PointN(.9f, .1f), PointN(0f, 1f)).forEach { u ->
            val back = SpreadPick.unit(spread, SourceCrop.squareToQuad(spread, u))!!
            assertEquals(u.x, back.x, 1e-4f)
            assertEquals(u.y, back.y, 1e-4f)
        }
    }

    /** The spread off to the left (the frame centre on its right page) and off to the right. */
    private val toLeft = quad(0f, .25f, .7f, .28f, .68f, .8f, .02f, .78f)
    private val toRight = quad(.3f, .25f, 1f, .28f, .98f, .8f, .32f, .78f)

    @Test
    fun aimedAtThePageTheFrameCentreIsOn() {
        assertEquals(SpreadPick.RIGHT, SpreadPick.of(toLeft, ".5,.5")!!.aimed)
        assertEquals(SpreadPick.LEFT, SpreadPick.of(toRight, ".5,.5")!!.aimed)
    }

    @Test
    fun aimedAtTheGutterKeepsBothPages() {
        val live = SpreadPick.of(spread, ".5,.5")!!
        assertNull(live.aimed)
        assertEquals(SpreadPick.BOTH, SpreadPick.effective(live, null))
        assertEquals(live.spread, SpreadPick.shown(live, null))
        assertNull(SpreadPick.capture(live, null))
        // Asked for one page anyway: the side the centre is on.
        assertEquals(live.centreSide, SpreadPick.effective(live, SpreadPick.PAGE))
    }

    @Test
    fun theChoiceDecidesWhatIsShownAndCaptured() {
        val live = SpreadPick.of(toLeft, ".48,.52")!!
        assertEquals(SpreadPick.RIGHT, SpreadPick.capture(live, null))
        assertEquals(live.right, SpreadPick.shown(live, null))
        assertEquals(SpreadPick.RIGHT, SpreadPick.capture(live, SpreadPick.PAGE))
        assertNull(SpreadPick.capture(live, SpreadPick.BOTH))
        assertEquals(live.spread, SpreadPick.shown(live, SpreadPick.BOTH))
        // The pages meet at the gutter: the right page starts where the left one ends.
        assertEquals(live.left.points[1], live.right.points[0])
        assertEquals(live.left.points[2], live.right.points[3])
    }

    @Test
    fun anOfferedGutterChangesNothingUntilAsked() {
        val live = SpreadPick.of(toLeft, ".5,.5", sure = false)!!
        assertEquals(SpreadPick.RIGHT, live.aimed)
        assertEquals(SpreadPick.BOTH, SpreadPick.effective(live, null))
        assertEquals(live.spread, SpreadPick.shown(live, null))
        assertNull(SpreadPick.capture(live, null))
        assertEquals(SpreadPick.RIGHT, SpreadPick.capture(live, SpreadPick.PAGE))
    }

    @Test
    fun aCentreOutsideTheSpreadIsNotAnAim() {
        val far = Quad(spread.points.map { PointN(it.x * .3f, it.y * .3f) })
        assertNull(SpreadPick.of(far, ".5,.5")!!.aimed)
    }

    @Test
    fun unusableGuttersAreIgnored() {
        assertNull(SpreadPick.of(spread, ""))
        assertNull(SpreadPick.of(spread, "0.5"))
        assertNull(SpreadPick.of(spread, "x,0.5"))
        assertNull(SpreadPick.of(spread, "0.01,0.5"))
    }
}
