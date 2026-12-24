package com.thanhnb.hocmoingay.core.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.tanh
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** native/hoc_tts.c, dựng bằng native/build.sh. Chỉ gọi từ một luồng tại một thời điểm. */
internal object ChotuNative {
    val loaded = runCatching { System.loadLibrary("hoc_tts") }.isSuccess

    external fun open(weights: ByteArray, packs: Array<ByteArray>): Long
    external fun phonemize(h: Long, text: ByteArray, british: Boolean): ByteArray?
    external fun begin(h: Long, voice: ByteArray): Boolean
    external fun step(h: Long, ids: LongArray, commit: Int): FloatArray?

    external fun mesmOpen(model: ByteArray): Long
    external fun mesmBegin(h: Long, ids: IntArray): Boolean
    /** Rỗng = hết câu, null = lỗi. */
    external fun mesmStep(h: Long, frames: Int): FloatArray?
}

/** [mesm]: đọc bằng model mesm-tts thay cho Chotu. Trùng [name] nghĩa là cùng một chất giọng. */
class BuiltInVoice(val file: String, val name: String, val male: Boolean, val british: Boolean, val mesm: Boolean = false) {
    val id = PREFIX + file
    val label = "$name${if (mesm) " 2" else ""} · ${if (male) "nam" else "nữ"} ${if (british) "Anh" else "Mỹ"}"

    companion object { const val PREFIX = "chotu:" }
}

/** Giọng Chotu-TTS v0.3 và mesm-tts (đều Apache-2.0) đóng sẵn trong app: không cần mạng, máy nào cũng nghe giống nhau. */
val BUILT_IN_VOICES = listOf(
    BuiltInVoice("af_heart", "Heart", male = false, british = false),
    BuiltInVoice("mesm_heart", "Heart", male = false, british = false, mesm = true),
    BuiltInVoice("af_bella", "Bella", male = false, british = false),
    BuiltInVoice("af_nicole", "Nicole", male = false, british = false),
    BuiltInVoice("am_michael", "Michael", male = true, british = false),
    BuiltInVoice("am_adam", "Adam", male = true, british = false),
    BuiltInVoice("am_fenrir", "Fenrir", male = true, british = false),
    BuiltInVoice("bf_emma", "Emma", male = false, british = true),
    BuiltInVoice("bm_lewis", "Lewis", male = true, british = true),
)

/** Người thứ [slot] trong hội thoại dùng giọng nào: người 0 là giọng đã chọn, người sau xen kẽ nam nữ, không trùng khi còn giọng. */
fun castVoice(base: BuiltInVoice, slot: Int): BuiltInVoice {
    val (same, other) = BUILT_IN_VOICES.filter { it.name != base.name }.distinctBy { it.name }.partition { it.male == base.male }
    val cast = listOf(base) + other.zip(same).flatMap { (o, s) -> listOf(o, s) } + other.drop(same.size)
    return cast[slot % cast.size]
}

/** Model nhận mã 0 ở hai đầu; ký hiệu không có trong bảng thì bỏ, giống bản gốc. */
fun phonemeIds(ipa: String, vocab: Map<String, Int>): LongArray =
    longArrayOf(0) + ipa.mapNotNull { vocab[it.toString()]?.toLong() } + 0L

/** Chia câu thành (đầu, số âm đọc, số âm đưa vào): khúc đầu ngắn để có tiếng ngay, mỗi khúc nhìn trước vài âm cho liền giọng. */
fun chunks(n: Int): List<Triple<Int, Int, Int>> = buildList {
    var i = 0
    while (i < n) {
        val commit = min(if (i == 0) FIRST_CHUNK else CHUNK, n - i)
        add(Triple(i, commit, min(commit + LOOKAHEAD, n - i)))
        i += commit
    }
}

/** mesm-tts đọc từng câu một, mỗi lần tối đa 512 mã. Cắt trên chuỗi âm vì ở đó "Mr." đã thành chữ đọc, dấu chấm còn lại là hết câu. */
fun sentences(ipa: String): List<String> = ipa.split(SENTENCE_END).flatMap { s ->
    var rest = s.trim()
    buildList {
        while (rest.length > MAX_SENTENCE) {
            val head = rest.take(MAX_SENTENCE)
            val cut = head.lastIndexOf(", ").takeIf { it > MAX_SENTENCE / 3 } ?: head.lastIndexOf(' ').takeIf { it > 0 } ?: (MAX_SENTENCE - 1)
            add(rest.take(cut + 1).trim())
            rest = rest.drop(cut + 1).trim()
        }
        if (rest.isNotEmpty()) add(rest)
    }
}

/** Mức âm lượng tác giả mesm-tts đặt cho Heart: tăng 2,4 dB, phần vượt 0,9 nén mềm để không vỡ tiếng. */
fun level(pcm: FloatArray): FloatArray = FloatArray(pcm.size) {
    val y = pcm[it] * MESM_GAIN
    if (abs(y) <= 0.9f) y else sign(y) * (0.9f + 0.1f * tanh((abs(y) - 0.9f) / 0.1f))
}

private val SENTENCE_END = Regex("(?<=[.!?]) +")
private const val MAX_SENTENCE = 500
private const val MESM_GAIN = 1.3183f
private const val MESM_FIRST = 16 // khung 12,5 ms: 0,2 giây đầu có ngay, sau đó mỗi lần nửa giây
private const val MESM_CHUNK = 40
private const val FIRST_CHUNK = 16
private const val CHUNK = 32
private const val LOOKAHEAD = 8
const val VOICE_SAMPLE_RATE = 24_000

class OfflineVoice(ctx: Context) {
    private val assets = ctx.applicationContext.assets
    /** Engine giữ trạng thái giữa các khúc nên chỉ một câu được sinh tại một thời điểm. */
    private val lane = Dispatchers.IO.limitedParallelism(1)
    private var handle = 0L
    private var mesm = 0L
    private lateinit var vocab: Map<String, Int>

    val supported get() = ChotuNative.loaded

    private fun asset(name: String) = assets.open("tts/$name").use { it.readBytes() }

    private fun load() {
        if (handle != 0L) return
        vocab = Json.decodeFromString(asset("vocab.json").decodeToString())
        // Gói kokoro-* là từ điển phát âm, gói còn lại đoán cách đọc từ không có trong từ điển
        val packs = listOf("en-us", "en-gb", "kokoro-en-us", "kokoro-en-gb").map { asset("$it.ucd") }
        handle = ChotuNative.open(asset("model.weights"), packs.toTypedArray())
        check(handle != 0L) { "không mở được model" }
    }

    /** Sinh tiếng từng khúc, đưa cho [sink] ngay khi có. */
    internal inline fun synth(voice: BuiltInVoice, text: String, sink: (FloatArray) -> Unit) {
        load()
        val ipa = checkNotNull(ChotuNative.phonemize(handle, text.replace('\u0000', ' ').encodeToByteArray() + 0, voice.british)) { "không đổi được chữ sang âm" }
        if (voice.mesm) {
            if (mesm == 0L) mesm = ChotuNative.mesmOpen(asset("mesm_heart.bin"))
            check(mesm != 0L) { "không mở được model mesm" }
            for (s in sentences(ipa.decodeToString())) {
                val ids = phonemeIds(s, vocab)
                if (ids.size == 2) continue // không có âm nào đọc được
                check(ChotuNative.mesmBegin(mesm, IntArray(ids.size) { ids[it].toInt() })) { "sinh tiếng lỗi" }
                var frames = MESM_FIRST
                while (true) {
                    val pcm = checkNotNull(ChotuNative.mesmStep(mesm, frames)) { "sinh tiếng lỗi" }
                    if (pcm.isEmpty()) break
                    sink(level(pcm))
                    frames = MESM_CHUNK
                }
            }
            return
        }
        val ids = phonemeIds(ipa.decodeToString(), vocab)
        check(ChotuNative.begin(handle, asset("${voice.file}.bin"))) { "file giọng hỏng" }
        for ((from, commit, body) in chunks(ids.size))
            sink(checkNotNull(ChotuNative.step(handle, ids.copyOfRange(from, from + body), commit)) { "sinh tiếng lỗi" })
    }

    /** Đọc lần lượt tới hết; huỷ coroutine = dừng tiếng ngay. false = không đọc được (đã ghi log). */
    suspend fun say(lines: List<Pair<BuiltInVoice, String>>, rate: Float): Boolean = withContext(lane) {
        var track: AudioTrack? = null
        try {
            load()
            val t = newTrack().also { track = it }
            t.playbackParams = t.playbackParams.setSpeed(rate).setPitch(1f)
            t.play()
            var written = 0
            lines.forEachIndexed { i, (voice, text) ->
                if (i > 0) written += t.push(FloatArray(TURN_GAP))
                synth(voice, text) { written += t.push(it) }
            }
            // Đệm im lặng: câu quá ngắn chưa lấp đầy bộ đệm thì loa không chạy tới cuối
            t.push(FloatArray(t.bufferSizeInFrames))
            val end = SystemClock.elapsedRealtime() + (written * 1000L / VOICE_SAMPLE_RATE / rate).toLong() + 2_000
            while (t.playbackHeadPosition < written && SystemClock.elapsedRealtime() < end) delay(30)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("OfflineVoice", "không đọc được", e)
            false
        } finally {
            track?.runCatching { pause(); flush() }
            track?.release()
        }
    }

    private fun newTrack(): AudioTrack {
        val min = AudioTrack.getMinBufferSize(VOICE_SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(VOICE_SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, VOICE_SAMPLE_RATE * Float.SIZE_BYTES)) // 1 giây: máy yếu sinh khúc kế chậm vẫn không hở tiếng
            .build()
    }

    /** Ghi từng đoạn nhỏ để lệnh dừng có tác dụng ngay. */
    private suspend fun AudioTrack.push(pcm: FloatArray): Int {
        var off = 0
        while (off < pcm.size) {
            currentCoroutineContext().ensureActive()
            val n = write(pcm, off, min(2048, pcm.size - off), AudioTrack.WRITE_BLOCKING)
            check(n > 0) { "AudioTrack.write = $n" }
            off += n
        }
        return pcm.size
    }

    private companion object { const val TURN_GAP = VOICE_SAMPLE_RATE / 4 }
}
