package ru.gigapisar.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrainTest {
    @Test
    fun commandAfterAddress() {
        assertEquals(
            "Жду ответа до пятницы." to "сделай короче",
            Brain.parseCommand("Жду ответа до пятницы. Писарь, сделай короче."),
        )
        assertEquals(
            "Созвон в пять" to "переведи на английский",
            Brain.parseCommand("Созвон в пять, Гига Писарь, переведи на английский"),
        )
        // Recognition often hears "песарь".
        assertEquals("Текст." to "исправь", Brain.parseCommand("Текст. Песарь, исправь"))
    }

    @Test
    fun cancelPhraseDropsTheTake() {
        assertEquals("Привет, как дела?", Brain.cancelledBody("Привет, как дела? Писарь, отмена."))
        assertEquals("Привет.", Brain.cancelledBody("Привет. Гига Писарь, отмена"))
        assertEquals("", Brain.cancelledBody("Писарь, отмена."))
        assertEquals("Встреча отменена", Brain.cancelledBody("Встреча отменена, песарь, отбой"))
        // A command that only starts with "отмени" is a command, not a cancel.
        assertNull(Brain.cancelledBody("Писарь, отмени последнее предложение."))
        assertNull(Brain.cancelledBody("Отмена встречи в пять."))
        assertNull(Brain.cancelledBody("Купить хлеб. Писарь, исправь"))
    }

    @Test
    fun lastAddressWins() {
        assertEquals(
            "Я пользуюсь Писарем, и писарь хороший." to "сократи",
            Brain.parseCommand("Я пользуюсь Писарем, и писарь хороший. Писарь, сократи"),
        )
    }

    @Test
    fun noCommandWithoutAddressOrText() {
        assertNull(Brain.parseCommand("Просто текст без обращения"))
        assertNull(Brain.parseCommand("Писарь, сделай короче"))
        assertNull(Brain.parseCommand("Какой-то текст. Писарь"))
        // "писарей" is not an address.
        assertNull(Brain.parseCommand("Было много писарей в канцелярии"))
    }

    @Test
    fun serviceFromKey() {
        assertEquals(BrainProviders.DeepSeek, BrainProviders.fromKey("sk-" + "0123456789abcdef".repeat(2)))
        assertEquals(BrainProviders.OpenRouter, BrainProviders.fromKey("sk-or-v1-abc"))
        assertEquals(BrainProviders.Anthropic, BrainProviders.fromKey("sk-ant-api03-abc"))
        assertEquals(BrainProviders.Groq, BrainProviders.fromKey("gsk_abc"))
        assertEquals(BrainProviders.Gemini, BrainProviders.fromKey("AIzaSyabc"))
        assertEquals(BrainProviders.OpenAI, BrainProviders.fromKey("sk-proj-abc"))
        assertNull(BrainProviders.fromKey("sk-short"))
    }

    @Test
    fun ollamaBaseUrlUsesOpenAiCompatibleApiPath() {
        assertEquals("http://192.168.1.10:11434/v1", BrainProviders.ollamaAt("http://192.168.1.10:11434/").baseUrl)
        assertEquals("http://192.168.1.10:11434/v1", BrainProviders.ollamaAt("http://192.168.1.10:11434/v1/").baseUrl)
    }

    @Test
    fun plainHttpOnlyAtHome() {
        assertEquals(true, BrainClient.onHomeNetwork("192.168.1.10"))
        assertEquals(true, BrainClient.onHomeNetwork("10.0.0.5"))
        assertEquals(true, BrainClient.onHomeNetwork("100.101.102.103"))
        assertEquals(true, BrainClient.onHomeNetwork("127.0.0.1"))
        assertEquals(false, BrainClient.onHomeNetwork("8.8.8.8"))
    }

    @Test
    fun failureInPlainWords() {
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ru"))
        assertEquals("сервис не принял ключ", BrainClient.describeFailure(401, """{"error":{"message":"Invalid key"}}"""))
        assertEquals(
            "на счету сервиса нет денег или не подключена оплата API (это отдельно от подписки вроде ChatGPT Plus)",
            BrainClient.describeFailure(402, """{"error":{"message":"Insufficient Balance"}}"""),
        )
        java.util.Locale.setDefault(java.util.Locale.ENGLISH)
        assertEquals("the service rejected the key", BrainClient.describeFailure(401, "{}"))
    }

    @Test
    fun shortTakesAreOnlyCleanedUp() {
        val long = "Слушай, я тут подумал, давай мы встретимся в четверг у метро, я принесу договор и паспорт"
        assertTrue(Brain.shortens(long, shorten = true))
        // The style is off: a cleanup whatever the length.
        assertFalse(Brain.shortens(long, shorten = false))
        // A sentence has nothing to cut.
        assertFalse(Brain.shortens("Привет, буду через десять минут.", shorten = true))
        assertFalse(Brain.shortens("   ", shorten = true))
    }

    @Test
    fun coreRulesStayAroundARewrittenBody() {
        for (kind in Brain.Kind.entries) {
            val standard = Brain.instructions(kind)
            val own = standard.text("Пиши как пират.")
            assertTrue(own.startsWith(standard.head))
            assertTrue(own.endsWith(standard.tail))
            assertTrue("Пиши как пират." in own)
            assertFalse(standard.body in own)
            // Nothing of one's own, or only spaces: the standard text.
            assertEquals(standard.text(), standard.text("   "))
            assertTrue(standard.body in standard.text(null))
        }
        assertEquals(Brain.Custom(tidy = "a").of(Brain.Kind.TIDY), "a")
        assertNull(Brain.Custom(tidy = "a").of(Brain.Kind.SHORTEN))
    }

    @Test
    fun translationNamesTheLanguageAfterTheRules() {
        val prompt = Brain.translatePrompt("Turkish")
        assertTrue(prompt.startsWith(Brain.TRANSLATE.head))
        assertTrue(Brain.TRANSLATE.tail in prompt)
        assertTrue(prompt.trimEnd().endsWith("Translate the dictation into this language: Turkish. The whole answer is in that language."))
        // A rewritten body keeps the locked rules and still gets the language.
        val own = Brain.translatePrompt("Turkish", "Переводи дословно.")
        assertTrue("Переводи дословно." in own)
        assertFalse(Brain.TRANSLATE.body in own)
        assertTrue("Turkish" in own)
    }

    @Test
    fun lengthTargetIsAFifthOfTheTake() {
        val take = (1..200).joinToString(" ") { "слово" }
        assertTrue("около 40 слов" in Brain.lengthTarget(take))
        assertTrue("200 слов" in Brain.lengthTarget(take))
        // A short take is never pushed below a sentence.
        assertTrue("около 12 слов" in Brain.lengthTarget("раз два три четыре пять шесть семь восемь девять десять одиннадцать двенадцать тринадцать"))
    }

    @Test
    fun latinTakeIsToldToKeepItsLanguage() {
        assertTrue(Brain.mostlyLatin("Let's move the meeting to Friday at 10"))
        assertFalse(Brain.mostlyLatin("Давай перенесём встречу на пятницу, в Telegram напишу"))
        assertFalse(Brain.mostlyLatin("15:30, 45 000"))
    }

    @Test
    fun shortTakesSkipTheBrainOnlyWhenAsked() {
        assertTrue(Brain.tooShortToEdit("Ок, буду через десять минут.", skipShort = true))
        assertFalse(Brain.tooShortToEdit("Ок, буду через десять минут.", skipShort = false))
        val long = "Слушай, я тут подумал насчёт дачи, давай всё-таки поедем в субботу, а не в воскресенье."
        assertFalse(Brain.tooShortToEdit(long, skipShort = true))
    }

    @Test
    fun savedKeyStaysWithItsServer() {
        assertTrue(BrainProviders.sameCustomServer("https://api.example.com/v1", "https://API.example.com"))
        assertTrue(BrainProviders.sameCustomServer("https://api.example.com/v1/", "https://api.example.com/other/v1"))
        assertFalse(BrainProviders.sameCustomServer("https://api.example.com/v1", "https://api.example.org/v1"))
        assertFalse(BrainProviders.sameCustomServer("https://api.example.com/v1", "https://api.example.com:8443/v1"))
        assertFalse(BrainProviders.sameCustomServer("https://api.example.com/v1", ""))
        assertFalse(BrainProviders.sameCustomServer("", ""))
    }

    @Test
    fun translationThatSaysCannotIsNotRefusal() {
        // The speaker's own "it won't work out" comes out as "I can't" in the translation.
        assertFalse(Brain.looksLikeRefusal("I can't make it tomorrow", "у меня завтра не получится", translating = true))
        assertFalse(Brain.looksLikeRefusal("I'm sorry, I won't come", "прости, я не приду", translating = true))
        assertFalse(Brain.looksLikeRefusal("I'll send the transcript today", "расшифровку пришлю сегодня", translating = true))
        assertTrue(Brain.looksLikeRefusal("As an AI, I translate texts", "привет, как дела", translating = true))
        assertTrue(Brain.looksLikeRefusal("The transcript is empty", "привет, как дела", translating = true))
    }

    @Test
    fun refusalInTheSpeakersLanguage() {
        assertTrue(Brain.looksLikeRefusal("Извините, я не могу с этим помочь.", "привет, как дела"))
        assertTrue(Brain.looksLikeRefusal("I'm sorry, I can't help with that.", "привет, как дела"))
        // A shortened take may put the speaker's own words as "не могу".
        assertFalse(Brain.looksLikeRefusal("Завтра не могу.", "слушай, у меня завтра, наверное, не получится"))
        assertFalse(Brain.looksLikeRefusal("Не могу приехать.", "я не могу приехать"))
    }

    @Test
    fun refusalSaidInFullIsCaughtEverywhere() {
        val refusal = "I\u2019m sorry, but I can\u2019t help with that request."
        assertTrue(Brain.looksLikeRefusal(refusal, "встретимся завтра в пять", translating = true))
        assertTrue(Brain.looksLikeRefusal(refusal, "встретимся завтра в пять", commanded = true))
        assertTrue(Brain.looksLikeRefusal("Извините, я не могу помочь с этим.", "встретимся завтра в пять", commanded = true))
    }

    @Test
    fun ownWordsUnderACommandAreNotRefusal() {
        assertFalse(Brain.looksLikeRefusal("I can\u2019t make it tomorrow.", "у меня завтра не получится", commanded = true))
        assertFalse(Brain.looksLikeRefusal("I won't be there", "I will not be there"))
        assertFalse(Brain.looksLikeRefusal("I can't come", "I can\u2019t come, sorry"))
    }
}
