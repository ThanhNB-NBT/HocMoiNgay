package com.thanhnb.hocmoingay.core.speech

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

fun ttsStatusOf(init: Int, lang: Int): Tts.Status = when {
    init != TextToSpeech.SUCCESS -> Tts.Status.UNAVAILABLE
    lang == TextToSpeech.LANG_MISSING_DATA -> Tts.Status.MISSING_DATA
    lang == TextToSpeech.LANG_NOT_SUPPORTED -> Tts.Status.UNAVAILABLE
    else -> Tts.Status.READY
}

/**
 * Bộ đọc cho cả app: giọng của máy (TextToSpeech, `Locale.US`) hoặc giọng đóng sẵn trong app ([OfflineVoice]).
 * Máy không có giọng tiếng Anh thì tự dùng giọng đóng sẵn, giọng đóng sẵn lỗi thì lùi về giọng của máy.
 * Tốc độ chọn một lần dùng cho mọi thẻ, nhớ qua lần mở app. Tạo và gọi trên main thread.
 */
class Tts(ctx: Context) {
    enum class Status { LOADING, READY, MISSING_DATA, UNAVAILABLE }

    /** Riêng bộ đọc của máy; [status] tính cả giọng đóng sẵn. */
    private val _system = MutableStateFlow(Status.LOADING)
    val system = _system.asStateFlow()
    private val _status = MutableStateFlow(Status.LOADING)
    val status = _status.asStateFlow()
    private val _speaking = MutableStateFlow(false)
    val speaking = _speaking.asStateFlow()
    /** Ai đang phát: thẻ bị huỷ (pager bỏ trang cũ) chỉ được dừng tiếng của chính nó. */
    private var owner: Any? = null
    private lateinit var engine: TextToSpeech
    private val prefs = ctx.applicationContext.getSharedPreferences("tts", Context.MODE_PRIVATE)
    private val _rate = MutableStateFlow(prefs.getFloat("rate", DEFAULT_RATE))
    val rate = _rate.asStateFlow()
    private val offline = OfflineVoice(ctx)
    /** Giọng đóng sẵn vừa lỗi: không thử lại trong lần mở app này. */
    private var offlineOk = offline.supported
    val hasBuiltIn get() = offlineOk
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var job: Job? = null
    /** Giọng đang thật sự dùng; null = mặc định của máy. Lựa chọn lưu theo máy, không đồng bộ: mỗi máy cài giọng khác nhau. */
    private val _voice = MutableStateFlow<String?>(null)
    val voice = _voice.asStateFlow()
    private val _voices = MutableStateFlow(emptyList<VoiceChoice>())
    val voices = _voices.asStateFlow()

    init {
        engine = TextToSpeech(ctx.applicationContext) { code ->
            _system.value = ttsStatusOf(code, if (code == TextToSpeech.SUCCESS) engine.setLanguage(Locale.US) else 0)
            applyVoice()
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            // Báo trễ của câu vừa bị ngắt không được đè lên trạng thái của giọng đóng sẵn đang đọc
            private fun set(on: Boolean) { if (job == null) _speaking.value = on }
            override fun onStart(utteranceId: String?) = set(true)
            override fun onDone(utteranceId: String?) = set(false)
            @Deprecated("bắt buộc override") override fun onError(utteranceId: String?) = set(false)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = set(false)
        })
        applyVoice()
    }

    fun setRate(r: Float) {
        _rate.value = r
        prefs.edit().putFloat("rate", r).apply()
    }

    fun setVoice(id: String?) {
        prefs.edit().putString("voice", id).apply()
        applyVoice()
    }

    /** Đọc lại trạng thái và danh sách giọng: gọi khi vào Cài đặt, kể cả lúc vừa cài thêm giọng xong quay lại. */
    fun refreshVoices() {
        if (_system.value != Status.READY && _system.value != Status.MISSING_DATA) return
        _system.value = ttsStatusOf(TextToSpeech.SUCCESS, engine.setLanguage(Locale.US))
        if (_system.value == Status.READY) _voices.value = voiceChoices(localVoices().map { it.name to it.locale.country })
        applyVoice()
    }

    /** Tính lại giọng sẽ dùng: giọng đã chọn không còn trên máy thì dùng giọng mặc định. */
    private fun applyVoice() {
        val saved = prefs.getString("voice", null)
        val builtIn = builtInFor(saved, _system.value, offlineOk)
        _status.value = if (builtIn != null) Status.READY else _system.value
        val v = if (builtIn != null || _system.value != Status.READY) null else localVoices().firstOrNull { it.name == saved }
        if (_system.value == Status.READY) { if (v != null) engine.voice = v else engine.setLanguage(Locale.US) }
        _voice.value = builtIn?.id ?: v?.name
    }

    private fun builtIn() = BUILT_IN_VOICES.firstOrNull { it.id == _voice.value }

    private fun sayBuiltIn(lines: List<Pair<BuiltInVoice, String>>, orElse: () -> Unit) {
        engine.stop()
        job?.cancel()
        // LAZY: gán job trước khi chạy, để lúc xong còn biết mình có phải lượt đọc mới nhất không
        val j = scope.launch(start = CoroutineStart.LAZY) {
            val ok = offline.say(lines, _rate.value)
            job = null
            _speaking.value = false
            if (!ok) { offlineOk = false; applyVoice(); orElse() }
        }
        job = j
        _speaking.value = true
        j.start()
    }

    private fun stopBuiltIn() {
        job?.cancel() ?: return
        job = null
        _speaking.value = false
    }

    /** Giọng tiếng Anh đã cài, chạy không cần mạng. Bỏ "…-language": Google TTS dùng tên này trỏ lại giọng mặc định, sẽ trùng. */
    private fun localVoices(): List<Voice> = runCatching {
        engine.voices.orEmpty().filter {
            it.locale.language == "en" && !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features && !it.name.endsWith("-language")
        }.sortedBy { it.name }
    }.getOrDefault(emptyList())

    fun speak(text: String, owner: Any) {
        if (_status.value != Status.READY || text.isBlank()) return
        this.owner = owner
        builtIn()?.let { return sayBuiltIn(listOf(it to text)) { speak(text, owner) } }
        stopBuiltIn()
        engine.setSpeechRate(_rate.value)
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u${System.nanoTime()}")
    }

    /**
     * Hội thoại nhiều người: mỗi người (theo thứ tự xuất hiện) một giọng tiếng Anh khác và một cao độ khác,
     * nên máy chỉ có một giọng vẫn phân biệt được. Giọng đóng sẵn thì đủ nam nữ, không cần đổi cao độ. Giọng/cao độ được chép vào từng câu lúc xếp hàng, nên trả lại mặc định ngay sau đó.
     */
    fun speakTurns(turns: List<Pair<String, String>>, owner: Any) {
        if (_status.value != Status.READY || turns.isEmpty()) return
        this.owner = owner
        val slots = speakerSlots(turns.map { it.first })
        builtIn()?.let { b -> return sayBuiltIn(turns.mapIndexed { i, t -> castVoice(b, slots[i]) to t.second }) { speakTurns(turns, owner) } }
        stopBuiltIn()
        engine.setSpeechRate(_rate.value)
        val base = engine.voice
        val voices = localVoices().filter { it != base }
        slots.forEachIndexed { i, slot ->
            if (slot == 0 || voices.isEmpty()) base?.let { engine.voice = it } else engine.voice = voices[(slot - 1) % voices.size]
            engine.setPitch(PITCHES[slot % PITCHES.size])
            engine.speak(turns[i].second, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "u${System.nanoTime()}")
        }
        base?.let { engine.voice = it }
        engine.setPitch(1f)
    }

    fun stop(owner: Any) {
        if (this.owner !== owner) return
        stopBuiltIn()
        engine.stop()
        _speaking.value = false
    }

    /** Máy thiếu giọng tiếng Anh: mở màn cài dữ liệu giọng của bộ đọc. */
    fun installVoice(ctx: Context): Boolean = runCatching {
        ctx.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
}

/** Dùng giọng đóng sẵn nào: giọng đã chọn; hoặc giọng đầu tiên khi bộ đọc của máy chắc chắn không đọc được. null = dùng giọng của máy. */
fun builtInFor(saved: String?, system: Tts.Status, ok: Boolean): BuiltInVoice? = when {
    !ok -> null
    saved?.startsWith(BuiltInVoice.PREFIX) == true -> BUILT_IN_VOICES.firstOrNull { it.id == saved } ?: BUILT_IN_VOICES.first()
    system == Tts.Status.MISSING_DATA || system == Tts.Status.UNAVAILABLE -> BUILT_IN_VOICES.first()
    else -> null
}

data class VoiceChoice(val id: String, val label: String)

private val ACCENTS = linkedMapOf("US" to "Mỹ", "GB" to "Anh", "AU" to "Úc", "IN" to "Ấn Độ")

/** (tên giọng, mã nước) → "Mỹ 1", "Mỹ 2", "Anh 1"… Android không cho biết nam hay nữ nên chỉ đánh số trong từng nước. */
fun voiceChoices(voices: List<Pair<String, String>>): List<VoiceChoice> {
    val order = ACCENTS.keys.toList()
    return voices.groupBy({ it.second }, { it.first }).toList()
        .sortedBy { (c, _) -> order.indexOf(c).let { if (it < 0) order.size else it } }
        .flatMap { (c, names) ->
            val accent = ACCENTS[c] ?: Locale("", c).getDisplayCountry(Locale("vi")).ifBlank { "Khác" }
            names.sorted().mapIndexed { i, n -> VoiceChoice(n, "$accent ${i + 1}") }
        }
}

/** Mỗi câu thuộc người thứ mấy (0, 1, 2… theo thứ tự xuất hiện): người 0 dùng giọng mặc định. */
fun speakerSlots(who: List<String>): List<Int> {
    val order = who.distinct()
    return who.map { order.indexOf(it) }
}

private val PITCHES = floatArrayOf(1f, 0.82f, 1.22f, 0.92f)

/** 1,0 của bộ đọc Android nhanh với người mới học; mặc định chậm hơn. */
const val DEFAULT_RATE = 0.75f

val LocalTts = staticCompositionLocalOf<Tts?> { null }
