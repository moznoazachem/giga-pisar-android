package ru.gigapisar.text

import org.junit.Assert.assertEquals
import org.junit.Test

class DashesTest {
    @Test
    fun longDashGoes() {
        assertEquals("если я ничего не говорю, тишина да", Dashes.removed("если я ничего не говорю — тишина да"))
        assertEquals("Он пришёл, сказала она.", Dashes.removed("Он пришёл, — сказала она."))
        assertEquals("Привет, как дела?", Dashes.removed("— Привет, как дела?"))
        assertEquals("Да. Нет.", Dashes.removed("Да. — Нет."))
        assertEquals("с 5-10 часов", Dashes.removed("с 5—10 часов"))
        assertEquals("слово", Dashes.removed("слово —"))
        assertEquals("А, Б", Dashes.removed("А – Б"))
    }

    @Test
    fun hyphensAndPlainTextStay() {
        assertEquals("что-то - дефис", Dashes.removed("что-то - дефис"))
        assertEquals("Привет, как дела?", Dashes.removed("Привет, как дела?"))
        assertEquals("", Dashes.removed(""))
    }
}
