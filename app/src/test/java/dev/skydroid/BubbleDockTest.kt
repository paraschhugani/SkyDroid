package dev.skydroid

import org.junit.Assert.*
import org.junit.Test

class BubbleDockTest {
    private val portrait = BubbleBounds(400, 850, 56, 8, 0, 34, 0, 28)

    @Test fun startsInThumbReachAboveNavigation() {
        val initial = portrait.position(BubbleDock())
        assertEquals(336, initial.x)
        assertTrue(initial.y in 620..665)
        assertEquals(BubblePoint(8, 42), portrait.clamp(-950, -16))
        assertEquals(BubblePoint(336, 758), portrait.clamp(401, 990))
    }

    @Test fun nearestEdgeAndHeightSurviveRotation() {
        val landscape = BubbleBounds(850, 400, 56, 8, 42, 0, 0, 20)
        val dock = portrait.dock(BubblePoint(98, 400))
        assertEquals(BubbleDock(false, .5f), dock)
        assertEquals(BubblePoint(50, 162), landscape.position(dock))
        assertTrue(portrait.dock(BubblePoint(212, 400)).right)
    }

    @Test fun movesOutOfTheWayOnlyForANearbyTouch() {
        val at = BubblePoint(336, 750)
        assertEquals(at, portrait.avoiding(at, 100f, 746f, 16))
        assertEquals(at, portrait.avoiding(at, -1f, -1f, 16))
        assertEquals(BubblePoint(336, 662), portrait.avoiding(at, 336f, 743f, 16))
        val upper = BubblePoint(8, 46)
        assertEquals(BubblePoint(8, 134), portrait.avoiding(upper, 28f, 82f, 16))
    }

    @Test fun raisedBottomInsetKeepsTheControlAboveTheKeyboard() {
        val position = BubbleDock(false,.87f)
        val withKeyboard = BubbleBounds(400,850,56,8,0,34,0,350)
        val raised = withKeyboard.position(position)
        assertTrue(raised.y + 56 <= 500)
        assertEquals(8, raised.x)
        assertTrue(portrait.position(position).y > raised.y)
    }

    @Test fun fitsShortSurfacesAndSwitchesSidesWhenNeeded() {
        val short = BubbleBounds(400, 88, 56, 8, 0, 4, 0, 4)
        assertEquals(BubblePoint(336, 12), short.avoiding(BubblePoint(8,12), 30f, 53f, 16))
        val tiny = BubbleBounds(48, 40, 56, 8, 0, 30, 0, 20)
        assertEquals(BubblePoint(0, 0), tiny.position(BubbleDock()))
    }
}
