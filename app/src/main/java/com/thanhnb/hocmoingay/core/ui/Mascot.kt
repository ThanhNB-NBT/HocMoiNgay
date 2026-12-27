package com.thanhnb.hocmoingay.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Biểu cảm của linh vật; [lift] là độ cao của tâm mặt trời so với chân trời, tính theo bán kính. */
enum class Mood(val lift: Float) { SLEEP(0.1f), THINK(0.6f), HELLO(0.65f), WRONG(0.55f), RIGHT(0.8f), DONE(0.85f) }

/** Người học tắt linh vật trong Cài đặt thì mặt trời trở lại là dấu hiệu của app, không có mặt. */
val LocalMascot = compositionLocalOf { true }

/** Hôm nay chưa học thì còn ngủ, đang học thì chào, đủ mục tiêu thì toả nắng. */
fun todayMood(doneMinutes: Int, dailyMinutes: Int) = when {
    doneMinutes <= 0 -> Mood.SLEEP
    doneMinutes >= dailyMinutes -> Mood.DONE
    else -> Mood.HELLO
}

/**
 * Dấu hiệu của app, lấy từ icon "Bình minh", cũng là linh vật: mặt trời nhô khỏi đường chân trời tới độ cao của [mood].
 * Chỉ động khi hiện ra hoặc đổi biểu cảm rồi đứng yên. Chữ cạnh nó luôn nói đủ ý nên không cần mô tả cho TalkBack.
 */
@Composable
fun Sunrise(
    modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface,
    mood: Mood = Mood.DONE, millis: Int = 700,
) {
    val face = LocalMascot.current
    val lift = remember { Animatable(-1f) }
    LaunchedEffect(mood) { lift.animateTo(mood.lift, tween(millis, easing = Settle)) }
    Canvas(modifier) {
        val w = size.width
        val stroke = w * 0.05f
        val horizon = size.height * 0.76f
        val r = w * 0.32f
        val c = Offset(w / 2, horizon - r * lift.value)
        clipRect(bottom = horizon) {
            if (face && mood == Mood.DONE) rays(c, r)
            drawCircle(SunGold, r, c)
            if (face) face(mood, c, r)
        }
        drawLine(color, Offset(w * 0.1f, horizon + stroke), Offset(w * 0.9f, horizon + stroke), stroke, StrokeCap.Round)
        drawLine(color.copy(alpha = 0.45f), Offset(w * 0.28f, horizon + stroke * 3), Offset(w * 0.72f, horizon + stroke * 3), stroke, StrokeCap.Round)
    }
}

private fun DrawScope.rays(c: Offset, r: Float) = repeat(7) { i ->
    val a = PI * (1 + i / 6.0) // nửa vòng trên, từ trái qua phải
    val d = Offset(cos(a).toFloat(), sin(a).toFloat())
    drawLine(SunGold, c + d * (r * 1.2f), c + d * (r * 1.4f), r * 0.13f, StrokeCap.Round)
}

/** Mắt và miệng, mọi khoảng cách tính theo bán kính [r] nên cỡ nào cũng giữ tỉ lệ. */
private fun DrawScope.face(mood: Mood, c: Offset, r: Float) {
    val line = Stroke(r * 0.11f, cap = StrokeCap.Round)
    fun at(x: Float, y: Float) = c + Offset(x * r, y * r)
    // cung nằm trong ô tâm (x, y), rộng 2*w cao 2*h; up = vòng lên (mắt cười), ngược lại vòng xuống (miệng cười, mắt nhắm)
    fun arc(x: Float, y: Float, w: Float, h: Float, up: Boolean) =
        drawArc(FaceInk, if (up) 180f else 0f, 180f, false, at(x - w, y - h), Size(2 * w * r, 2 * h * r), style = line)
    fun dots(dx: Float, y: Float) = listOf(-0.36f, 0.36f).forEach { drawCircle(FaceInk, r * 0.1f, at(it + dx, y)) }

    when (mood) {
        Mood.SLEEP -> { arc(-0.36f, -0.42f, 0.16f, 0.12f, up = false); arc(0.36f, -0.42f, 0.16f, 0.12f, up = false) }
        Mood.THINK -> { dots(0.1f, -0.3f); drawLine(FaceInk, at(-0.02f, 0.2f), at(0.26f, 0.14f), line.width, StrokeCap.Round) }
        Mood.HELLO -> { dots(0f, -0.18f); arc(0f, 0.12f, 0.24f, 0.18f, up = false) }
        // miệng chữ "ồ": ngạc nhiên chứ không buồn, sai không phải là lỗi
        Mood.WRONG -> { dots(0f, -0.22f); drawCircle(FaceInk, r * 0.11f, at(0f, 0.2f), style = line) }
        Mood.RIGHT -> { dots(0f, -0.18f); mouth(at(-0.28f, -0.08f), r) }
        Mood.DONE -> { arc(-0.36f, -0.14f, 0.15f, 0.15f, up = true); arc(0.36f, -0.14f, 0.15f, 0.15f, up = true); mouth(at(-0.28f, -0.08f), r) }
    }
    if (mood == Mood.HELLO || mood == Mood.RIGHT || mood == Mood.DONE)
        listOf(-0.64f, 0.64f).forEach { drawCircle(Cheek, r * 0.12f, at(it, 0.1f)) }
}

/** Miệng cười mở: nửa hình tròn đặc, [topLeft] là góc ô bao. */
private fun DrawScope.mouth(topLeft: Offset, r: Float) = drawArc(FaceInk, 0f, 180f, true, topLeft, Size(r * 0.56f, r * 0.56f))

private val SunGold = Color(0xFFF2B33D)
private val FaceInk = Color(0xFF4A2C0A)
private val Cheek = Color(0xFFEF8A4A)
