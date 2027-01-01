package ru.gigapisar.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class StripPlaceTest {
    private fun place(
        field: IntArray?,
        button: IntArray? = null,
        floor: Int = 1500,
    ) = StripPlace.of(field, button, width = 1000, height = 100, ceiling = 60, floor = floor, gap = 10)

    private val chat = intArrayOf(100, 1350, 800, 1450)

    @Test
    fun `above the field of a chat`() = assertEquals(StripPlace.Spot(10, 1240, 980), place(chat))

    @Test
    fun `under a field near the top`() = assertEquals(210, place(intArrayOf(0, 100, 900, 200)).top)

    @Test
    fun `over the last lines of a field as tall as the screen`() = assertEquals(1400, place(intArrayOf(0, 80, 1000, 2000)).top)

    @Test
    fun `ends before a button at the right edge`() =
        assertEquals(StripPlace.Spot(10, 1240, 835), place(chat, intArrayOf(850, 1200, 950, 1300)))

    @Test
    fun `starts after a button at the left edge`() =
        assertEquals(StripPlace.Spot(155, 1240, 835), place(chat, intArrayOf(50, 1200, 150, 1300)))

    @Test
    fun `passes above a button in the middle`() = assertEquals(1090, place(chat, intArrayOf(450, 1200, 550, 1300)).top)

    @Test
    fun `without a field stays above the keyboard`() = assertEquals(1390, place(null).top)

    @Test
    fun `moved by hand it goes with the field and stays on the screen`() {
        fun moved(by: Int) = StripPlace.of(chat, null, 1000, 100, 60, floor = 1500, gap = 10, bottom = 2000, moved = by).top
        assertEquals(1040, moved(-200))
        assertEquals(60, moved(-5000))
        assertEquals(1900, moved(5000))
    }
}
