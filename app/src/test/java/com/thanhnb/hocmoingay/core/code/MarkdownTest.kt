package com.thanhnb.hocmoingay.core.code

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    @Test fun tachKhoi() {
        val md = "# Tiêu đề\nDòng một\ndòng hai\n\n![Một chấm](assets/_sample-code/dot.png)\n\n```python\n# B1\nx = 1\n```\n- a\n2. b"
        assertEquals(
            listOf(
                Md.Heading(1, "Tiêu đề"), Md.Para("Dòng một dòng hai"), Md.Image("Một chấm", "assets/_sample-code/dot.png"),
                Md.Code("python", "# B1\nx = 1"), Md.Bullet("a", null), Md.Bullet("b", 2),
            ),
            parseMd(md),
        )
    }

    @Test fun khoiCodeChuaDongKhongSap() = assertEquals(listOf(Md.Code("", "x")), parseMd("```\nx"))

    @Test fun inlineCodeVaDam() {
        val s = inlineMd("Gán `tong` **trước** vòng lặp", code = SpanStyle(fontWeight = FontWeight.Light), bold = SpanStyle(fontWeight = FontWeight.Bold))
        assertEquals("Gán tong trước vòng lặp", s.text)
        assertEquals(listOf(4 to 8, 9 to 14), s.spanStyles.map { it.start to it.end })
    }

    @Test fun theOnChiDoiCodeGiuDauSao() {
        fun the(t: String) = inlineCode(t, SpanStyle())
        val s = the("Dùng `**kwargs` hay `*args`?")
        assertEquals("Dùng **kwargs hay *args?", s.text)
        assertEquals(listOf(5 to 13, 18 to 23), s.spanStyles.map { it.start to it.end })
        for (t in listOf("hit * (a + b) + miss * (a + 2 * b)", "m & ~(1 << i)", "dấu ` lẻ")) assertEquals(t, the(t).text)
    }

    @Test fun bangBoHangKe() = assertEquals(
        listOf(Md.Para("Bảng:"), Md.Table(listOf(listOf("I", "am"), listOf("he", "is"))), Md.Para("Hết")),
        parseMd("Bảng:\n\n| I | am |\n|---|---|\n| he | is |\nHết"),
    )

    @Test fun nghiengVaGachNgang() {
        val s = inlineMd("~~He go.~~ → *He goes.*", code = SpanStyle(), bold = SpanStyle())
        assertEquals("He go. → He goes.", s.text)
        assertEquals(listOf(0 to 6, 9 to 17), s.spanStyles.map { it.start to it.end })
    }

    @Test fun damLongTrongNghieng() {
        val bold = SpanStyle(fontWeight = FontWeight.Bold)
        fun md(t: String) = inlineMd(t, code = SpanStyle(), bold = bold)
        val a = md("*I **enjoy working** here.*")
        assertEquals("I enjoy working here.", a.text)
        assertEquals(listOf(2 to 15), a.spanStyles.filter { it.item == bold }.map { it.start to it.end })
        assertEquals("Never have I seen it.", md("***Never have I** seen it.*").text)
        assertEquals("two years ago", md("*two years **ago***").text)
        assertEquals("a b c", md("**a** b *c*").text)
    }
}
