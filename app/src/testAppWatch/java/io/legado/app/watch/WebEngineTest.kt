package io.legado.app.watch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebEngineTest {

    /** 1.2（3）起的浏览器会清登录并答复，更早的不会 */
    @Test
    fun oldBrowserWaitsForUpdateOnlyWhenLoginsMustBeCleared() {
        val cleared = listOf("a.com")
        assertTrue(mustUpdate(1, cleared, "https://a.com/x"))
        // 不知道网页会跳到哪里，别的网站也要等
        assertTrue(mustUpdate(2, cleared, "https://b.com"))
        assertTrue(mustUpdate(2, cleared, ""))
        assertFalse(mustUpdate(3, cleared, "https://a.com/x"))
        assertFalse(mustUpdate(1, emptyList(), "https://a.com/x"))
        assertFalse(mustUpdate(1, cleared, "http://127.0.0.1:8080/page/1"))
    }
}
