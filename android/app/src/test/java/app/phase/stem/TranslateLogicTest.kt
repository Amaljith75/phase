package app.phase.stem

import app.phase.stem.lyrics.LyricsTranslator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslateLogicTest {
    @Test fun detectsIndicScripts() {
        assertEquals("ta", LyricsTranslator.scriptLanguage("நேற்று போனவை எல்லாம் போகட்டும்"))
        assertEquals("ml", LyricsTranslator.scriptLanguage("മലരേ നിന്നെ കാണാതിരുന്നാൽ"))
        assertEquals("te", LyricsTranslator.scriptLanguage("నీ కళ్ళు నీలి సముద్రం"))
        assertEquals("kn", LyricsTranslator.scriptLanguage("ನಿನ್ನ ಕಣ್ಣುಗಳು ಸುಂದರ"))
    }

    @Test fun mixedScriptPicksTheDominantOne() {
        assertEquals("ml", LyricsTranslator.scriptLanguage("Oh baby മലരേ നിന്നെ കാണാതിരുന്നാൽ yeah"))
    }

    @Test fun latinOrTooLittleTextIsLeftToTheDetector() {
        assertNull(LyricsTranslator.scriptLanguage("Netru ponavai ellam pogattum"))
        assertNull(LyricsTranslator.scriptLanguage("ம"))
    }

    @Test fun languageNames() {
        assertEquals("Tamil", LyricsTranslator.languageName("ta"))
        assertEquals("Malayalam", LyricsTranslator.languageName("ml"))
    }
}
