package com.thanhnb.hocmoingay.feature.challenge

import com.thanhnb.hocmoingay.core.db.CourseEntity
import com.thanhnb.hocmoingay.core.db.DailyLogEntity
import com.thanhnb.hocmoingay.core.db.LessonEntity
import com.thanhnb.hocmoingay.core.db.ProgressEntity
import com.thanhnb.hocmoingay.core.lesson.LessonRepo
import com.thanhnb.hocmoingay.core.lesson.Quiz
import com.thanhnb.hocmoingay.core.lesson.parseLesson
import com.thanhnb.hocmoingay.core.log.DailyLogRepo
import java.time.ZoneOffset
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChallengeTest {
    private val d = StandardTestDispatcher()
    private val loaded = mutableListOf<String>()

    @Before fun setUp() = Dispatchers.setMain(d)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun quiz(k: String, review: Boolean = true) = """{"key":"$k","type":"quiz","review":$review,"q":"q $k","choices":["a","b"],"answer":[0]}"""
    private fun vocab(k: String, meaning: String) = """{"key":"$k","type":"vocab","word":"$k","meaning_vi":"$meaning","examples":["Ex $k."]}"""
    private fun load(vararg cards: String): suspend (String) -> LessonRepo.Loaded? = { id ->
        loaded += id
        LessonRepo.Loaded(LessonEntity(id, id.substringBefore('/'), body = ""), parseLesson("""{"title":"$id","cards":[${cards.joinToString(",")}]}""")!!, "code")
    }

    @Test fun chiLayCauTracNghiemDungMotMinh() {
        val b = parseLesson(
            """{"title":"t","cards":[{"key":"e","type":"explain","md":"m"},${quiz("a")},${quiz("b", review = false)},
            {"key":"p","type":"predict_output","review":true,"lang":"python","code":"x","answer":"1","choices":["1","2"]},
            {"key":"go","type":"predict_output","review":true,"lang":"python","code":"x","answer":"1"}]}""",
        )!!
        assertEquals(listOf("a", "p"), challengeCards(b, Random(1)).map { it.key })
    }

    @Test fun tuVungThanhCauBonNghiaKhacNhau() {
        val cards = listOf(vocab("v1", "một"), vocab("v2", "hai"), vocab("v3", "ba"), vocab("v4", "bốn"), vocab("v5", "Một"))
        val q = challengeCards(parseLesson("""{"title":"t","cards":[${cards.joinToString(",")}]}""")!!, Random(1)).map { it as Quiz }
        assertEquals(4, q.size) // v5 trùng nghĩa v1: hỏi cả hai thì có hai đáp án đúng
        q.forEach { assertEquals(4, it.choices.toSet().size); assertEquals(4, it.why.size) }
        assertEquals("một", q.first { it.key == "v1" }.let { it.choices[it.answer.single()] })
        assertTrue(challengeCards(parseLesson("""{"title":"t","cards":[${cards.take(3).joinToString(",")}]}""")!!, Random(1)).isEmpty())
    }

    @Test fun cauSaiHienDongCauHoiChuKhongPhaiDoanDoc() {
        assertEquals("What must they do?", promptLine(Quiz(key = "a", q = "**Notice**\nBuy early.\n\nWhat must *they* do?\n", choices = listOf("a", "b"), answer = listOf(0))))
    }

    @Test fun lichSuDaiChiNapDuSoBaiVaMoiBaiMotCau() = runTest(d) {
        val r = buildChallenge((1..500).map { "py/a/b/$it" }, Random(1), load = load(quiz("a"), quiz("b")))
        assertEquals(CHALLENGE_SIZE, r.size)
        assertEquals(CHALLENGE_SIZE, r.map { it.lessonId }.toSet().size)
        assertEquals(CHALLENGE_SIZE, loaded.size)
    }

    @Test fun itBaiThiLayThemCauKhongLap() = runTest(d) {
        val r = buildChallenge(listOf("py/a/b/1", "py/a/b/2"), Random(1), load = load(quiz("a"), quiz("b"), quiz("c")))
        assertEquals(6, r.map { it.lessonId to it.card.key }.toSet().size)
        assertEquals(6, r.size)
        assertTrue(buildChallenge(listOf("py/a/b/1"), Random(1)) { null }.isEmpty()) // bài đã gỡ khỏi giáo trình
    }

    @Test fun chiTinhBaiXongVaCongXpCauDung() = runTest(d) {
        val logs = mutableMapOf<String, DailyLogEntity>()
        fun p(id: String, status: String = "done") = ProgressEntity(lessonId = id, userId = "u", status = status, updatedAt = 0)
        val vm = ChallengeViewModel(
            flowOf(listOf(p("py/a/b/1"), p("py/a/b/2", "started"), p("py/a/b#checkpoint"), p("en/a/b/1"), p("mat/a/b/1"))),
            flowOf(listOf(CourseEntity("py", "code", "Python"), CourseEntity("en", "english", "Anh"))),
            load(quiz("a"), quiz("b")), this,
            DailyLogRepo({ logs[it] }, { logs[it.day] = it }, { it() }, { "u" }, {}, zone = { ZoneOffset.UTC }), now = { 1_000L }, random = Random(1),
        )
        val sub = launch { vm.done.collect {} }
        advanceUntilIdle()
        assertEquals(mapOf("code" to listOf("py/a/b/1"), "english" to listOf("en/a/b/1")), vm.done.value)
        vm.start("code"); advanceUntilIdle()
        assertEquals(listOf("py/a/b/1"), loaded.toList())
        vm.next(); assertEquals(0, vm.run.value.pos) // chưa trả lời thì không qua câu
        vm.answer(true); vm.answer(true); vm.next()
        vm.answer(false); assertFalse(vm.run.value.finished); vm.next()
        advanceUntilIdle()
        assertTrue(vm.run.value.finished)
        assertEquals(listOf(true, false), vm.run.value.results)
        assertEquals(1, logs.getValue("1970-01-01").xp)
        sub.cancel()
    }
}
