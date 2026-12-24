package com.thanhnb.hocmoingay.core

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.thanhnb.hocmoingay.core.speech.BUILT_IN_VOICES
import com.thanhnb.hocmoingay.core.speech.OfflineVoice
import com.thanhnb.hocmoingay.core.speech.VOICE_SAMPLE_RATE
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Lib native chạy thật trên máy: mọi giọng phải ra tiếng. Ghi PCM float 24 kHz vào files/voice-test để nghe lại khi cần. */
@RunWith(AndroidJUnit4::class)
class OfflineVoiceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val text = "Hello! My name is Lan. I live in a small house with my family, and I get up at six o'clock every day."

    @Test fun moiGiongDeuRaTieng() {
        val voice = OfflineVoice(ctx)
        assertTrue(voice.supported)
        val dir = File(ctx.filesDir, "voice-test").apply { mkdirs() }
        for (v in BUILT_IN_VOICES) {
            val pcm = ArrayList<FloatArray>()
            val t0 = SystemClock.elapsedRealtime()
            var first = 0L
            voice.synth(v, text) { if (pcm.isEmpty()) first = SystemClock.elapsedRealtime() - t0; pcm += it }
            val all = pcm.flatMap { it.asList() }
            val sec = all.size.toFloat() / VOICE_SAMPLE_RATE
            Log.i("OfflineVoiceTest", "${v.file}: ${sec}s tiếng, sinh ${SystemClock.elapsedRealtime() - t0} ms, khúc đầu $first ms")
            assertTrue("${v.file} dài ${sec}s", sec in 3f..15f)
            assertTrue("${v.file} câm hoặc hỏng", all.all { it.isFinite() } && all.maxOf { abs(it) } in 0.05f..1.5f)
            File(dir, "${v.file}.f32").writeBytes(ByteBuffer.allocate(all.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(all.toFloatArray()) }.array())
        }
    }

    @Test fun phatRaLoaDenHet() = runBlocking {
        val t0 = SystemClock.elapsedRealtime()
        assertTrue(OfflineVoice(ctx).say(listOf(BUILT_IN_VOICES[0] to "Hi.", BUILT_IN_VOICES[1] to "Hello there."), 0.75f))
        assertTrue(SystemClock.elapsedRealtime() - t0 > 1000) // phát thật chứ không trả về ngay
    }
}
