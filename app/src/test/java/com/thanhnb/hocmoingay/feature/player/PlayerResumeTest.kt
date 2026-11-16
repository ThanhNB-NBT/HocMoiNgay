package com.thanhnb.hocmoingay.feature.player

import androidx.lifecycle.viewModelScope
import com.thanhnb.hocmoingay.core.db.LessonEntity
import com.thanhnb.hocmoingay.core.db.ProgressEntity
import com.thanhnb.hocmoingay.core.lesson.LessonRepo
import com.thanhnb.hocmoingay.core.net.CodeApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Thoát giữa bài rồi mở lại học tiếp; nộp code đạt ở editor thì trình phát tự sang thẻ sau. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerResumeTest {
    private val d = StandardTestDispatcher()
    private val id = "py/nhap-mon/c1/bai-1"
    private var body = """{"title":"t","cards":[
        {"key":"a","type":"explain","md":"m"},{"key":"b","type":"explain","md":"m"},
        {"key":"c","type":"code","langs":["python"],"tests":[]},{"key":"e","type":"explain","md":"m"}]}"""
    private val progress = mutableMapOf<String, ProgressEntity>()
    private val row = MutableStateFlow<ProgressEntity?>(null)
    private val prefs = mutableMapOf<String, String>()
    private val store = QueueStore({ prefs[it] }, { k, v -> if (v == null) prefs.remove(k) else prefs[k] = v })
    private val repo = LessonRepo(
        lesson = { LessonEntity(id, "py", body = body) }, track = { "code" },
        getProgress = { progress[it] }, putProgress = { progress[it.lessonId] = it; row.value = it },
        cardsByIds = { emptyList() }, putCards = {}, tx = { it() }, userId = { "u1" }, afterWrite = {}, cpu = d,
    )

    @Before fun setUp() = Dispatchers.setMain(d)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open() = PlayerViewModel(id, repo, CodeApi { _, _ -> "{}" }, MutableStateFlow(true), row, this, saved = store)

    @Test fun thoatGiuaBaiMoLaiHocTiepDungThe() = runTest(d) {
        val v = open(); advanceUntilIdle()
        v.start(); v.answer(true, false); v.next(); v.answer(false, true); v.next()
        v.viewModelScope.cancel() // đóng màn
        val again = open(); advanceUntilIdle()
        assertTrue(again.started.value) // bỏ qua màn mở đầu
        assertEquals(2, again.queue.value.pos)
        assertEquals(listOf(0, 1, 2, 3, 1), again.queue.value.order) // thẻ sai vẫn chờ ở cuối
        again.viewModelScope.cancel()
    }

    @Test fun xongBaiThiXoaLuotDo() = runTest(d) {
        val v = open(); advanceUntilIdle()
        v.start(); repeat(4) { v.answer(true, false); v.next() }
        advanceUntilIdle()
        assertNull(prefs[id])
        val again = open(); advanceUntilIdle()
        assertFalse(again.started.value)
        assertEquals(0, again.queue.value.pos)
        listOf(v, again).forEach { it.viewModelScope.cancel() }
    }

    @Test fun deDoiThiBoLuotDo() = runTest(d) {
        val v = open(); advanceUntilIdle()
        v.start(); v.answer(true, false); v.next()
        v.viewModelScope.cancel()
        body = """{"title":"t","cards":[{"key":"x","type":"explain","md":"m"},{"key":"b","type":"explain","md":"m"},{"key":"c","type":"code","langs":["python"],"tests":[]},{"key":"e","type":"explain","md":"m"}]}"""
        val again = open(); advanceUntilIdle()
        assertEquals(0, again.queue.value.pos)
        again.viewModelScope.cancel()
    }

    @Test fun nopCodeDatThiTuSangTheSau() = runTest(d) {
        val v = open(); advanceUntilIdle()
        v.start(); repeat(2) { v.answer(true, false); v.next() }
        assertEquals(2, v.queue.value.pos) // đứng ở thẻ code
        repo.recordSubmit(id, "c", "python", pass = true, hints = 0) // editor nộp đạt
        advanceUntilIdle()
        assertEquals(3, v.queue.value.pos)
        v.viewModelScope.cancel()
    }

    @Test fun lamLaiBaiDaDatKhongNhayCoc() = runTest(d) {
        repo.recordSubmit(id, "c", "python", pass = true, hints = 0) // lượt trước đã đạt
        val v = open(); advanceUntilIdle()
        v.start(); repeat(2) { v.answer(true, false); v.next() }
        repo.useHint(id, 1) // Room phát lại hàng tiến độ, pass vẫn true như cũ
        advanceUntilIdle()
        assertEquals(2, v.queue.value.pos)
        v.viewModelScope.cancel()
    }
}
