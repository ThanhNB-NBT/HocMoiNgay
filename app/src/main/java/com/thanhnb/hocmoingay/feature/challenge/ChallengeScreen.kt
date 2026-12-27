package com.thanhnb.hocmoingay.feature.challenge

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thanhnb.hocmoingay.core.db.CourseEntity
import com.thanhnb.hocmoingay.core.db.ProgressEntity
import com.thanhnb.hocmoingay.core.lesson.LessonRepo
import com.thanhnb.hocmoingay.core.lesson.isCheckpoint
import com.thanhnb.hocmoingay.core.log.DailyLogRepo
import com.thanhnb.hocmoingay.core.log.MinuteMeter
import com.thanhnb.hocmoingay.core.log.XP_REVIEW
import com.thanhnb.hocmoingay.core.net.CodeApi
import com.thanhnb.hocmoingay.core.review.MINUTE_MS
import com.thanhnb.hocmoingay.core.theme.LocalFun
import com.thanhnb.hocmoingay.core.theme.LocalTrack
import com.thanhnb.hocmoingay.core.theme.ProvideTrack
import com.thanhnb.hocmoingay.core.theme.Track
import com.thanhnb.hocmoingay.core.ui.PillTabs
import com.thanhnb.hocmoingay.core.ui.PushButton
import com.thanhnb.hocmoingay.core.ui.Pushable
import com.thanhnb.hocmoingay.core.ui.Skeleton
import com.thanhnb.hocmoingay.core.ui.ThinProgress
import com.thanhnb.hocmoingay.core.ui.TickUpNumber
import com.thanhnb.hocmoingay.core.ui.rise
import com.thanhnb.hocmoingay.feature.Placeholder
import com.thanhnb.hocmoingay.feature.ScreenHeader
import com.thanhnb.hocmoingay.feature.player.cards.CardCtx
import com.thanhnb.hocmoingay.feature.player.cards.CardView
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** Thử thách: trắc nghiệm trộn từ mọi bài đã học xong. Chỉ cộng XP và phút học, không đụng tiến độ bài hay lịch ôn. */
class ChallengeViewModel(
    progress: Flow<List<ProgressEntity>>,
    courses: Flow<List<CourseEntity>>,
    private val load: suspend (lessonId: String) -> LessonRepo.Loaded?,
    private val writeScope: CoroutineScope, // graph.scope: rời màn vẫn ghi xong XP
    private val log: DailyLogRepo? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
) : ViewModel() {
    /** [results] theo vị trí câu; [items] null = chưa bắt đầu lượt nào. */
    data class Run(val items: List<ChallengeItem>? = null, val pos: Int = 0, val results: List<Boolean> = emptyList()) {
        val answered: Boolean get() = results.size > pos
        val finished: Boolean get() = items != null && pos >= items.size
    }

    /** Id bài đã học xong theo mảng ("code" | "english"); null = đang đọc. */
    val done = combine(progress, courses) { p, cs ->
        val track = cs.associate { it.id to it.track }
        p.filter { it.status == "done" && !it.deleted && !isCheckpoint(it.lessonId) }.map { it.lessonId }
            .filter { it.substringBefore('/') in track }.groupBy { track.getValue(it.substringBefore('/')) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _run = MutableStateFlow(Run())
    val run = _run.asStateFlow()
    private var building = false
    private var shownAt = 0L
    private val meter = MinuteMeter { at, m -> log?.let { l -> writeScope.launch { l.add(at) { it.copy(minutes = it.minutes + m) } } } }

    /** [track] null = trộn cả hai mảng. */
    fun start(track: String?) {
        val ids = done.value?.let { d -> if (track == null) d.values.flatten() else d[track] }.orEmpty()
        if (building) return
        building = true
        viewModelScope.launch {
            _run.value = Run(items = buildChallenge(ids, random, load = load))
            shownAt = now()
            building = false
        }
    }

    fun answer(ok: Boolean) {
        if (_run.value.answered || _run.value.finished) return
        _run.update { it.copy(results = it.results + ok) }
        if (ok) log?.let { l -> val t = now(); writeScope.launch { l.add(t) { it.copy(xp = it.xp + XP_REVIEW) } } }
    }

    fun next() {
        if (!_run.value.answered) return
        val t = now()
        meter.add(t, minOf(t - shownAt, 5 * MINUTE_MS))
        shownAt = t
        _run.update { it.copy(pos = it.pos + 1) }
        if (_run.value.finished) meter.flush(t)
    }

    fun reset() { _run.value = Run() }

    override fun onCleared() = meter.flush(now())
}

private val TRACKS = listOf(null, "code", "english")

@Composable
fun ChallengeScreen(vm: ChallengeViewModel, online: Boolean, api: CodeApi, onBack: () -> Unit, onOpenLesson: (String) -> Unit) {
    val done = vm.done.collectAsStateWithLifecycle().value
    val run = vm.run.collectAsStateWithLifecycle().value
    var pick by rememberSaveable { mutableIntStateOf(0) }
    val items = run.items
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        when {
            done == null -> Skeleton(rows = 2)
            items == null -> {
                Close(onBack)
                if (done.isEmpty()) Placeholder("Chưa có gì để thử", "Học xong bài đầu tiên, câu hỏi của bài đó sẽ vào Thử thách.")
                else Setup(done.mapValues { it.value.size }, pick, { pick = it }) { vm.start(TRACKS[pick]) }
            }
            items.isEmpty() -> {
                Close(onBack)
                Placeholder(
                    "Chưa có câu trắc nghiệm", "Các bài bạn đã xong là bài luyện nghe, đọc hoặc viết code. Học thêm một bài kiến thức rồi quay lại nhé.",
                    action = { PushButton("Chọn mảng khác", vm::reset) },
                )
            }
            run.finished -> Result(items, run.results, onOpenLesson, onAgain = vm::reset, onBack = onBack)
            else -> Session(items, run, vm, online, api, onBack)
        }
    }
}

@Composable
private fun Close(onBack: () -> Unit) = IconButton(onBack, Modifier.padding(start = 4.dp, top = 4.dp)) { Icon(Icons.Filled.Close, "Đóng Thử thách") }

/** Chọn mảng trước lượt làm: cùng kiểu một con số lớn với màn mở đầu của tab Ôn tập. */
@Composable
private fun Setup(count: Map<String, Int>, pick: Int, onPick: (Int) -> Unit, onStart: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val n = TRACKS[pick]?.let { count[it] ?: 0 } ?: count.values.sum()
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            ScreenHeader("Thử thách", inset = 0.dp)
            Text(
                "$n", Modifier.rise(0).semantics { contentDescription = "$n bài đã học xong" },
                style = type.displayLarge.copy(fontSize = 112.sp, lineHeight = 112.sp, letterSpacing = (-5).sp),
                fontWeight = FontWeight.ExtraBold, color = cs.primary,
            )
            Text("bài đã học xong", Modifier.rise(0), style = type.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                "Mỗi lượt trộn tối đa $CHALLENGE_SIZE câu trắc nghiệm từ các bài này. Mỗi câu đúng được $XP_REVIEW XP, lịch ôn tập giữ nguyên.",
                Modifier.padding(top = 4.dp, bottom = 26.dp).rise(0), style = type.bodyMedium, color = cs.onSurfaceVariant,
            )
            PillTabs(
                listOf("Tất cả", "Lập trình", "Tiếng Anh"), pick, onPick, Modifier.padding(horizontal = 2.dp, vertical = 4.dp).rise(1),
                enabled = { i -> TRACKS[i]?.let { it in count } ?: true },
            )
        }
        PushButton("Bắt đầu", onStart, Modifier.fillMaxWidth().padding(vertical = 14.dp), icon = Icons.AutoMirrored.Filled.ArrowForward)
    }
}

@Composable
private fun Session(items: List<ChallengeItem>, run: ChallengeViewModel.Run, vm: ChallengeViewModel, online: Boolean, api: CodeApi, onBack: () -> Unit) {
    val item = items[run.pos]
    val ok = run.results.getOrNull(run.pos)
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(run.pos, ok) { if (ok != null) haptic.performHapticFeedback(if (ok) HapticFeedbackType.Confirm else HapticFeedbackType.Reject) }
    ProvideTrack(if (item.track == "english") Track.ENGLISH else Track.CODE) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 20.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onBack) { Icon(Icons.Filled.Close, "Đóng Thử thách") }
                ThinProgress(run.pos.toFloat() / items.size, LocalTrack.current.accent, Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                Text("${run.pos + 1}/${items.size}", style = MaterialTheme.typography.labelLarge)
            }
            key(run.pos) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
                    Text(item.lessonTitle, Modifier.padding(bottom = 10.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    CardView(
                        item.card,
                        CardCtx(
                            lessonId = item.lessonId, cardKey = item.card.key, seed = "${item.lessonId}#${item.card.key}#${run.pos}",
                            online = online, api = api, state = JsonObject(emptyMap()), save = {}, openEditor = {},
                            answered = ok != null, onAnswer = { right, _ -> vm.answer(right) },
                        ),
                    )
                }
            }
            Feedback(ok, last = run.pos == items.lastIndex, vm::next)
        }
    }
}

/** Luôn giữ chỗ để nội dung không nhảy khi nút hiện ra. */
@Composable
private fun Feedback(ok: Boolean?, last: Boolean, onNext: () -> Unit) {
    val f = LocalFun.current
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(when (ok) { null -> cs.background; true -> f.mintContainer; false -> f.coralContainer })
            .heightIn(min = 108.dp).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (ok == null) return@Column
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (ok) Icons.Filled.Check else Icons.Filled.Close, null, Modifier.size(22.dp), tint = if (ok) f.mint else f.coral)
            Spacer(Modifier.width(8.dp))
            Text(if (ok) "Chính xác" else "Chưa đúng", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = if (ok) cs.onSurface else f.onCoralContainer)
        }
        val label = if (last) "Xem kết quả" else "Tiếp"
        if (ok) PushButton(label, onNext, Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Filled.ArrowForward)
        else PushButton(label, onNext, Modifier.fillMaxWidth(), color = f.coral, contentColor = f.onCoral)
    }
}

/** Điểm, rồi danh sách câu sai: bấm vào để mở lại đúng bài đó. */
@Composable
private fun Result(items: List<ChallengeItem>, results: List<Boolean>, onOpenLesson: (String) -> Unit, onAgain: () -> Unit, onBack: () -> Unit) {
    val f = LocalFun.current
    val cs = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val right = results.count { it }
    val wrong = items.filterIndexed { i, _ -> !results[i] }
    Close(onBack)
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ScreenHeader("Xong lượt này!", inset = 0.dp)
            Pushable(null, f.coralContainer, RoundedCornerShape(18.dp), Modifier.fillMaxWidth(), edge = f.coral) {
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        TickUpNumber(right, type.displayLarge.copy(fontWeight = FontWeight.Bold), f.onCoralContainer)
                        Text("/${items.size}", style = type.headlineMedium, color = f.onCoralContainer)
                    }
                    Text("câu đúng", style = type.bodyLarge, color = f.onCoralContainer)
                }
            }
            if (wrong.isEmpty()) Text("Không sai câu nào.", Modifier.padding(top = 10.dp), style = type.bodyLarge, color = cs.onSurfaceVariant)
            else {
                Text("Xem lại ${wrong.size} câu sai", Modifier.padding(top = 14.dp), style = type.titleLarge, fontWeight = FontWeight.Bold)
                Text("Bấm vào một câu để mở lại bài đó.", style = type.bodyMedium, color = cs.onSurfaceVariant)
                wrong.forEach { w ->
                    Pushable({ onOpenLesson(w.lessonId) }, cs.surfaceContainerLowest, RoundedCornerShape(18.dp), Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(promptLine(w.card), style = type.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(w.lessonTitle, style = type.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Box(Modifier.size(8.dp))
        }
        PushButton("Làm lượt nữa", onAgain, Modifier.fillMaxWidth().padding(vertical = 14.dp))
    }
}
