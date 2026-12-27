package com.thanhnb.hocmoingay.feature.challenge

import com.thanhnb.hocmoingay.core.lesson.Card
import com.thanhnb.hocmoingay.core.lesson.LessonBody
import com.thanhnb.hocmoingay.core.lesson.LessonRepo
import com.thanhnb.hocmoingay.core.lesson.PredictOutput
import com.thanhnb.hocmoingay.core.lesson.Quiz
import com.thanhnb.hocmoingay.core.lesson.Vocab
import kotlin.random.Random

/** Số câu một lượt thử thách. */
const val CHALLENGE_SIZE = 20

data class ChallengeItem(val lessonId: String, val lessonTitle: String, val track: String, val card: Card)

/**
 * Câu trắc nghiệm rút được từ một bài: quiz và đoán kết quả có lựa chọn mang `review: true` (soạn để đứng một mình,
 * không dựa vào thẻ trước), cộng mỗi từ vựng một câu hỏi nghĩa.
 */
fun challengeCards(body: LessonBody, random: Random): List<Card> =
    body.cards.filter { it.review && (it is Quiz || it is PredictOutput && it.choices != null) } + vocabQuizzes(body.cards.filterIsInstance<Vocab>(), random)

/** Đáp án nhiễu là nghĩa của các từ khác cùng bài: cùng chủ đề nên khó đoán mò. Bài ít hơn 4 nghĩa khác nhau thì bỏ. */
private fun vocabQuizzes(words: List<Vocab>, random: Random): List<Quiz> {
    val byMeaning = words.filter { it.meaningVi.isNotBlank() }.distinctBy { it.meaningVi.trim().lowercase() }
    if (byMeaning.size < 4) return emptyList()
    return byMeaning.map { w ->
        val others = byMeaning.filter { it.word != w.word }.shuffled(random).take(3)
        Quiz(
            key = w.key, q = "**${w.word}** nghĩa là gì?", choices = (listOf(w) + others).map { it.meaningVi }, answer = listOf(0),
            why = listOf(w.examples.firstOrNull().orEmpty()) + others.map { "Đây là nghĩa của “${it.word}”." },
        )
    }.filter { it.choices.size == 4 }
}

/**
 * Một lượt thử thách trên các bài đã học xong: xáo bài rồi nạp dần tới khi đủ, nên lịch sử dài cũng chỉ parse vài chục bài.
 * Mỗi bài một câu trước; học còn ít bài thì mới lấy thêm câu thứ hai, thứ ba của cùng bài.
 */
suspend fun buildChallenge(
    lessonIds: Collection<String>, random: Random, size: Int = CHALLENGE_SIZE, load: suspend (String) -> LessonRepo.Loaded?,
): List<ChallengeItem> {
    val pools = mutableListOf<List<ChallengeItem>>()
    for (id in lessonIds.shuffled(random)) {
        if (pools.size == size) break
        val l = load(id) ?: continue
        challengeCards(l.body, random).shuffled(random).map { ChallengeItem(id, l.body.title, l.track, it) }.takeIf { it.isNotEmpty() }?.let { pools += it }
    }
    val rounds = pools.maxOfOrNull { it.size } ?: 0
    return (0 until rounds).flatMap { r -> pools.mapNotNull { it.getOrNull(r) } }.take(size).shuffled(random)
}

/** Một dòng nhắc lại câu hỏi ở danh sách câu sai. Đề có đoạn đọc thì câu hỏi nằm ở dòng cuối. */
fun promptLine(card: Card): String = when (card) {
    is Quiz -> card.q.lineSequence().last { it.isNotBlank() }.replace(Regex("[*`]"), "").trim()
    else -> "Đoán kết quả đoạn code"
}
