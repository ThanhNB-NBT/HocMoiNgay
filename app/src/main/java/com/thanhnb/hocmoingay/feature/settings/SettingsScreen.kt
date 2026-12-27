package com.thanhnb.hocmoingay.feature.settings

import com.thanhnb.hocmoingay.core.ui.PillTabs
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thanhnb.hocmoingay.core.auth.ChangePasswordDialog
import com.thanhnb.hocmoingay.core.speech.BUILT_IN_VOICES
import com.thanhnb.hocmoingay.core.speech.LocalTts
import com.thanhnb.hocmoingay.core.speech.Tts
import com.thanhnb.hocmoingay.core.theme.ThemeMode
import com.thanhnb.hocmoingay.core.theme.ThemeStyle
import com.thanhnb.hocmoingay.core.ui.PushButton
import com.thanhnb.hocmoingay.core.update.UpdateCheck
import com.thanhnb.hocmoingay.core.ui.Pushable
import com.thanhnb.hocmoingay.feature.Placeholder
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(private val repo: SettingsRepo) : ViewModel() {
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())
    val loaded = repo.loaded.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    private fun edit(f: (AppSettings) -> AppSettings) {
        viewModelScope.launch { repo.update(f) }
    }

    fun setTheme(t: ThemeStyle) = edit { it.withTheme(t) }
    fun setMode(m: ThemeMode) = edit { it.copy(mode = m) }
    fun setMinutes(m: Int) = edit { it.copy(dailyMinutes = m) }
    fun addTime(t: String) = edit { it.copy(reminders = addReminder(it.reminders, t)) }
    fun removeTime(t: String) = edit { it.copy(reminders = it.reminders - t) }
    fun setMascot(on: Boolean) = edit { it.copy(mascot = on) }
    fun setLanguage(l: String) = edit { it.copy(preferredLanguage = l) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    vm: SettingsViewModel, onBack: () -> Unit, onPlacement: () -> Unit,
    email: String?, changePassword: suspend (old: String, new: String) -> Unit,
) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    var addingTime by rememberSaveable { mutableStateOf(false) }
    var changingPw by rememberSaveable { mutableStateOf(false) }
    var pwDone by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cài đặt", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") } },
            )
        },
    ) { pad ->
        if (!loaded) {
            // Máy mới/cài lại: chưa kéo cài đặt trên server về thì chưa cho sửa (SettingsRepo cũng chặn ghi)
            Placeholder("Đang tải cài đặt", "Cài đặt của bạn được tải về khi có mạng.", Modifier.padding(pad))
            return@Scaffold
        }
        Column(
            Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Section("Kiểu giao diện") {
                Segmented(
                    listOf(ThemeStyle.TWO_TONE to "Hai sắc", ThemeStyle.WALLPAPER to "Hình nền", ThemeStyle.IDE to "IDE"),
                    selected = s.theme, onSelect = vm::setTheme,
                    enabled = { it != ThemeStyle.WALLPAPER || Build.VERSION.SDK_INT >= 31 },
                )
                if (Build.VERSION.SDK_INT < 31) Hint("Màu theo hình nền cần Android 12 trở lên.")
            }

            Section("Sáng hay tối") {
                Segmented(
                    listOf(ThemeMode.SYSTEM to "Hệ thống", ThemeMode.LIGHT to "Sáng", ThemeMode.DARK to "Tối"),
                    selected = s.mode, onSelect = vm::setMode,
                )
            }

            Section("Linh vật mặt trời") {
                Hint("Mặt trời đổi nét mặt theo việc học của bạn ở Hôm nay, khi trả lời và khi xong bài.")
                Segmented(listOf(true to "Hiện", false to "Ẩn"), selected = s.mascot, onSelect = vm::setMascot)
            }

            Section("Thời lượng mỗi ngày") {
                Segmented(listOf(10 to "10 phút", 20 to "20 phút", 30 to "30 phút"), selected = s.dailyMinutes, onSelect = vm::setMinutes)
            }

            Section("Giờ nhắc học") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    s.reminders.forEach { t ->
                        InputChip(
                            selected = false, onClick = { vm.removeTime(t) }, label = { Text(t) },
                            trailingIcon = { Icon(Icons.Filled.Close, "Xoá giờ nhắc $t", Modifier.size(18.dp)) },
                        )
                    }
                    AssistChip(
                        onClick = { addingTime = true }, label = { Text("Thêm giờ") },
                        leadingIcon = { Icon(Icons.Filled.Add, null, Modifier.size(18.dp)) },
                    )
            }
            if (s.reminders.isEmpty()) Hint("Chưa có giờ nhắc nào, app sẽ không nhắc học.")
            }

            Section("Ngôn ngữ lập trình ưa thích") {
                Hint("Bài có nhiều ngôn ngữ sẽ mở sẵn ngôn ngữ này.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LANGUAGES.forEach { (k, label) ->
                        FilterChip(selected = s.preferredLanguage == k, onClick = { vm.setLanguage(k) }, label = { Text(label) })
                    }
            }
            }
            Section("Tiếng Anh") {
                Hint(s.englishLevel?.let { "Trình độ hiện tại: $it." } ?: "Bạn chưa làm bài xếp lớp.")
                PushButton(if (s.englishLevel == null) "Làm bài xếp lớp" else "Làm lại bài xếp lớp", onPlacement, Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,)
            }
            LocalTts.current?.let { VoiceSection(it) }
            Section("Tài khoản") {
                Hint(email ?: "Chưa đăng nhập")
                PushButton("Đổi mật khẩu", { pwDone = null; changingPw = true }, Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,)
                pwDone?.let { Hint(it) }
            }
            Section("Phiên bản") { UpdateCheck() }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (changingPw) ChangePasswordDialog(changePassword) { pwDone = it; changingPw = false }
    if (addingTime) TimeDialog(onDismiss = { addingTime = false }, onPick = { vm.addTime(it); addingTime = false })
}

/** Một nhóm cài đặt trong thẻ bo góc. */
@Composable
private fun Section(text: String, content: @Composable () -> Unit) =
    Pushable(
        null, MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(16.dp), Modifier.fillMaxWidth(),
        edge = MaterialTheme.colorScheme.outlineVariant, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }

/** Chọn giọng đọc tiếng Anh: giọng đóng sẵn trong app hoặc giọng máy đã cài; chạm vào là đọc thử luôn. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceSection(tts: Tts) {
    val system by tts.system.collectAsStateWithLifecycle()
    val voices by tts.voices.collectAsStateWithLifecycle()
    val voice by tts.voice.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val owner = remember { Any() }
    LifecycleResumeEffect(system) { tts.refreshVoices(); onPauseOrDispose { tts.stop(owner) } }
    Section("Giọng đọc tiếng Anh") {
        Hint("Chạm vào một giọng để nghe thử. Bài hội thoại vẫn có nhiều giọng, giọng này dành cho người nói đầu tiên.")
        val pick = { id: String? -> tts.setVoice(id); tts.speak(VOICE_SAMPLE, owner) }
        if (tts.hasBuiltIn) {
            Text("Có sẵn trong app", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BUILT_IN_VOICES.forEach { v -> FilterChip(selected = voice == v.id, onClick = { pick(v.id) }, label = { Text(v.label) }) }
            }
        }
        Text("Giọng của máy", style = MaterialTheme.typography.labelLarge)
        if (system == Tts.Status.UNAVAILABLE) {
            Hint("Máy này không có bộ đọc tiếng Anh.")
            return@Section
        }
        if (system == Tts.Status.MISSING_DATA) Hint("Máy chưa có giọng đọc tiếng Anh.")
        if (system == Tts.Status.READY) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = voice == null, onClick = { pick(null) }, label = { Text("Mặc định") })
            voices.forEach { v -> FilterChip(selected = voice == v.id, onClick = { pick(v.id) }, label = { Text(v.label) }) }
        }
        PushButton("Tải thêm giọng", { tts.installVoice(ctx) }, Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,)
    }
}

private const val VOICE_SAMPLE = "Hello! Nice to meet you. What time is it now?"

@Composable
private fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun <T> Segmented(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, enabled: (T) -> Boolean = { true }) =
    PillTabs(options.map { it.second }, options.indexOfFirst { it.first == selected }, { onSelect(options[it].first) }, enabled = { enabled(options[it].first) })

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val st = rememberTimePickerState(initialHour = 20, initialMinute = 0, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onPick("%02d:%02d".format(st.hour, st.minute)) }) { Text("Thêm") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Huỷ") } },
        text = { TimePicker(st) },
    )
}
