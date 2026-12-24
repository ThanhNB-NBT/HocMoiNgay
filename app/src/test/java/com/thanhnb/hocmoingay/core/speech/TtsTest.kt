package com.thanhnb.hocmoingay.core.speech

import android.speech.tts.TextToSpeech
import org.junit.Assert.assertEquals
import org.junit.Test

class TtsTest {
    @Test fun mucDoTtsTheoKetQuaSetLanguage() {
        assertEquals(Tts.Status.READY, ttsStatusOf(TextToSpeech.SUCCESS, TextToSpeech.LANG_COUNTRY_AVAILABLE))
        assertEquals(Tts.Status.MISSING_DATA, ttsStatusOf(TextToSpeech.SUCCESS, TextToSpeech.LANG_MISSING_DATA))
        assertEquals(Tts.Status.UNAVAILABLE, ttsStatusOf(TextToSpeech.SUCCESS, TextToSpeech.LANG_NOT_SUPPORTED))
        assertEquals(Tts.Status.UNAVAILABLE, ttsStatusOf(TextToSpeech.ERROR, 0)) // máy không có bộ đọc
    }

    @Test fun nhanGiongDanhSoTheoTungNuoc() {
        val got = voiceChoices(listOf("en-gb-x-b" to "GB", "en-us-x-b" to "US", "en-ng-x-a" to "NG", "en-us-x-a" to "US", "en-x" to ""))
        assertEquals(listOf("en-us-x-a" to "Mỹ 1", "en-us-x-b" to "Mỹ 2", "en-gb-x-b" to "Anh 1"), got.take(3).map { it.id to it.label })
        assertEquals("Khác 1", got.single { it.id == "en-x" }.label)
        assertEquals(5, got.size)
    }

    @Test fun mayKhongCoGiongThiDungGiongDongSan() {
        val heart = BUILT_IN_VOICES.first()
        assertEquals(null, builtInFor(null, Tts.Status.READY, ok = true)) // chưa chọn: giữ giọng của máy
        assertEquals(null, builtInFor(null, Tts.Status.LOADING, ok = true))
        assertEquals(heart, builtInFor(null, Tts.Status.MISSING_DATA, ok = true))
        assertEquals(heart, builtInFor("en-us-x-a", Tts.Status.UNAVAILABLE, ok = true))
        assertEquals("bm_lewis", builtInFor("chotu:bm_lewis", Tts.Status.READY, ok = true)?.file)
        assertEquals(heart, builtInFor("chotu:da-bo", Tts.Status.READY, ok = true))
        assertEquals(null, builtInFor("chotu:bm_lewis", Tts.Status.READY, ok = false)) // lỗi thì lùi về giọng của máy
    }

    @Test fun hoiThoaiXenKeNamNuKhongTrungGiong() {
        for (base in BUILT_IN_VOICES) {
            val cast = (0 until 8).map { castVoice(base, it) }
            assertEquals(base, cast[0])
            assertEquals(!base.male, cast[1].male)
            assertEquals(8, cast.distinctBy { it.name }.size) // hai Heart cùng chất giọng, không được đóng hai vai
        }
    }

    @Test fun mesmDocTungCauVaKhongBiCat() {
        assertEquals(listOf("mˈɪstəɹ smˈɪθ.", "jˈɛs!", "“OkˈA?” ʃi ˈæskt."), sentences("mˈɪstəɹ smˈɪθ. jˈɛs! “OkˈA?” ʃi ˈæskt. "))
        assertEquals(emptyList<String>(), sentences("  "))
        for (long in listOf("ab cd, ".repeat(200), "abc ".repeat(400), "a".repeat(1300))) {
            val parts = sentences(long)
            assertEquals(true, parts.all { it.length in 1..500 })
            assertEquals(long.filter { it != ' ' }, parts.joinToString("").filter { it != ' ' }) // cắt nhưng không mất âm
        }
        val y = level(floatArrayOf(0f, 0.5f, 1.2f, -1.2f))
        assertEquals(0.659f, y[1], 0.001f)
        assertEquals(true, y[2] in 0.9f..1f && y[3] == -y[2])
    }

    @Test fun chiaKhucDuMoiAmVaKhongVuotCau() {
        assertEquals(longArrayOf(0, 7, 9, 0).toList(), phonemeIds("a?b", mapOf("a" to 7, "b" to 9)).toList())
        for (n in listOf(1, 16, 17, 49, 300)) {
            val c = chunks(n)
            assertEquals(n, c.sumOf { it.second })
            c.forEach { (from, commit, body) -> assertEquals(true, body in commit..commit + 8 && from + body <= n) }
        }
    }
}
