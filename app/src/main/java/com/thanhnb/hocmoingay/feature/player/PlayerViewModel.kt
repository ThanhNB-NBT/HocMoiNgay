package com.thanhnb.hocmoingay.feature.player

import com.thanhnb.hocmoingay.core.lesson.CodeTask
import com.thanhnb.hocmoingay.core.log.MinuteMeter
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thanhnb.hocmoingay.core.db.ProgressEntity
import com.thanhnb.hocmoingay.core.lesson.LessonBody
import com.thanhnb.hocmoingay.core.lesson.LessonRepo
import com.thanhnb.hocmoingay.core.lesson.cardStateOf
import com.thanhnb.hocmoingay.core.log.DailyLogRepo
import com.thanhnb.hocmoingay.core.net.CodeApi
import com.thanhnb.hocmoingay.core.review.MINUTE_MS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.thanhnb.hocmoingay.core.lesson.LessonJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

class PlayerViewModel(
    private val lessonId: String,
    private val repo: LessonRepo,
    val api: CodeApi,
    val online: StateFlow<Boolean>,
    progress: Flow<ProgressEntity?>,
    private val writeScope: CoroutineScope,              // graph.scope: ghi xong bài/card không bị huỷ khi đóng màn
    private val log: DailyLogRepo? = null,               // null ở test cũ: không ghi mạch
    private val now: () -> Long = System::currentTimeMillis,
    private val saved: QueueStore? = null,               // null ở test cũ: không nhớ lượt học dở
) : ViewModel() {
    private val _body = MutableStateFlow<LessonBody?>(null)
    val body = _body.asStateFlow()
    private val _track = MutableStateFlow("code")
    /** "code" | "english": màu mảng của trình phát, và bài tiếng Anh mới ghi phút theo mạch. */
    val track = _track.asStateFlow()
    private val _missing = MutableStateFlow(false)
    /** Bài không có trong Room hoặc body hỏng: màn báo lỗi, không quay vòng chờ mãi. */
    val missing = _missing.asStateFlow()
    private val _q = MutableStateFlow(PlayerQueue(0))
    val queue = _q.asStateFlow()
    private val _grammar = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    /** (id, tên) chủ điểm Ngữ pháp liên quan có trên máy: nút "Xem ngữ pháp" ở màn mở đầu. */
    val grammar = _grammar.asStateFlow()
    private val _started = MutableStateFlow(false)
    val started = _started.asStateFlow()
    val cardState: StateFlow<JsonObject> = progress.map { cardStateOf(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, JsonObject(emptyMap()))

    init {
        viewModelScope.launch {
            val l = repo.load(lessonId)
            if (l == null) { _missing.value = true; return@launch }
            _body.value = l.body
            _track.value = l.track
            val sig = l.body.cards.map { it.key }.hashCode()
            val resume = saved?.get(lessonId)?.let { runCatching { LessonJson.decodeFromString<SavedQueue>(it) }.getOrNull() }
                ?.takeIf { it.sig == sig && it.q.total == l.body.cards.size && !it.q.finished && l.body.kind != "mock" }?.q
            _q.value = resume ?: PlayerQueue(l.body.cards.size)
            if (resume != null) start() // học dở: vào thẳng thẻ đang làm, không qua màn mở đầu
            repo.start(lessonId)
            viewModelScope.launch { autoAdvanceOnCodePass(progress) }
            _grammar.value = l.body.grammar.mapNotNull { g -> repo.load(g)?.let { g to it.body.title } }
        }
    }

    private var shownAt = 0L

    fun start() { _started.value = true; shownAt = now() }
    fun answer(ok: Boolean, graded: Boolean) = _q.update { it.answer(ok, graded) }
    private val meter = MinuteMeter { at, m -> log?.let { l -> writeScope.launch { l.add(at) { it.copy(minutes = it.minutes + m) } } } }

    fun next() {
        val t = now()
        val card = _q.value.current?.let { _body.value?.cards?.getOrNull(it) }
        // Quyết định 5 của d: mỗi card tối đa 5 phút để máy treo không cộng vô hạn; card code gồm cả thời gian ở editor
        val spent = minOf(t - shownAt, if (card is CodeTask) 30 * MINUTE_MS else 5 * MINUTE_MS)
        if (card != null) meter.add(t, spent)
        val strand = card?.takeIf { _track.value == "english" }?.let(::strandOf)
        if (strand != null && log != null) writeScope.launch { log.addStrands(t, mapOf(strand to spent / 60_000.0)) }
        shownAt = t
        _q.update { it.next() }
        // chỉ ghi ở "Tiếp": thẻ đã trả lời mà chưa bấm Tiếp thì mở lại làm lại thẻ đó, không kẹt ở trạng thái nửa vời
        saved?.put(lessonId, if (_q.value.finished) null else LessonJson.encodeToString(SavedQueue(_body.value?.cards?.map { it.key }.hashCode(), _q.value)))
        if (_q.value.finished) {
            meter.flush(t)
            writeScope.launch { repo.finish(lessonId, _q.value.score) }
        }
    }

    /** Nộp hết đề thi thử: [score] = % câu đúng; phút học tính cả lượt thi, tối đa tổng thời gian các phần. */
    private var mockDone = false
    fun finishMock(score: Int) {
        if (mockDone) return // màn kết quả dựng lại khi xoay máy
        mockDone = true
        val t = now()
        meter.add(t, minOf(t - shownAt, (_body.value?.parts?.sumOf { it.timeMin } ?: 0) * MINUTE_MS))
        meter.flush(t)
        writeScope.launch { repo.finish(lessonId, score) }
    }

    /**
     * Nộp đạt ở editor: thẻ code đang đứng chuyển `pass` false → true thì tự trả lời và sang thẻ sau.
     * So với lần phát trước (đọc thẳng Room, không qua giá trị rỗng ban đầu của [cardState]) để làm lại bài đã đạt không bị nhảy cóc.
     */
    private suspend fun autoAdvanceOnCodePass(progress: Flow<ProgressEntity?>) {
        var before: Set<String>? = null
        progress.map { cardStateOf(it) }.collect { s ->
            val passed = _body.value?.cards.orEmpty().filter { it is CodeTask && s.passOf(it.key) }.map { it.key }.toSet()
            val card = _q.value.current?.let { _body.value?.cards?.getOrNull(it) }
            if (before != null && card is CodeTask && card.key in passed && card.key !in before!! && _started.value && !_q.value.answered) {
                answer(true, false); next()
            }
            before = passed
        }
    }

    private fun JsonObject.passOf(key: String) = ((this[key] as? JsonObject)?.get("pass") as? JsonPrimitive)?.booleanOrNull == true

    override fun onCleared() = meter.flush(now())
    fun saveCard(key: String, value: JsonObject) { writeScope.launch { repo.updateCard(lessonId, key) { value } } }
}
