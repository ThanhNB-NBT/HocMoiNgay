package com.thanhnb.hocmoingay.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MascotTest {
    @Test fun netMatHomNayTheoSoPhutDaHoc() {
        assertEquals(Mood.SLEEP, todayMood(0, 20))
        assertEquals(Mood.HELLO, todayMood(1, 20))
        assertEquals(Mood.HELLO, todayMood(19, 20))
        assertEquals(Mood.DONE, todayMood(20, 20))
        assertEquals(Mood.DONE, todayMood(45, 20))
    }
}
