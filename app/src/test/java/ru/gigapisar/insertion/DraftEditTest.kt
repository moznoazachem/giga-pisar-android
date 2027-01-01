package ru.gigapisar.insertion

import org.junit.Assert.assertEquals
import org.junit.Test

class DraftEditTest {
    @Test
    fun `new words only add to the end`() = assertEquals(DraftEdit(6, 0), DraftEdit.between("привет", 0, "привет мир", 0))

    @Test
    fun `a corrected ending is retyped`() = assertEquals(DraftEdit(5, 1), DraftEdit.between("приве-", 0, "привет", 0))

    @Test
    fun `words that settle are typed again to lose the grey`() =
        assertEquals(DraftEdit(3, 7), DraftEdit.between("раз два тр", 3, "раз два три", 7))

    @Test
    fun `an emoji is never cut in half`() = assertEquals(DraftEdit(1, 2), DraftEdit.between("а\uD83D\uDE00", 0, "а\uD83D\uDE01", 0))

    @Test
    fun `taking the draft back deletes all of it`() = assertEquals(DraftEdit(0, 6), DraftEdit.between("привет", 6, "", 0))
}

class DraftAtTest {
    @org.junit.Test
    fun `a moved draft is found once and as whole words`() {
        org.junit.Assert.assertEquals(4, draftAt("Ну, приедем завтра вечером", "приедем завтра"))
        org.junit.Assert.assertEquals(-1, draftAt("Привет, как дела", "При"))
        org.junit.Assert.assertEquals(-1, draftAt("приедем завтраком", "приедем завтра"))
        org.junit.Assert.assertEquals(-1, draftAt("приедем завтра, приедем завтра", "приедем завтра"))
    }
}
