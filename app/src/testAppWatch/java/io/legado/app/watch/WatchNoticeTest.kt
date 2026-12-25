package io.legado.app.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchNoticeTest {

    @Test
    fun `去掉表格线和对齐用的空白`() {
        val raw = "\nhttps://a.example\n┏┅┅┅┱┄┄┄┐\n　 🧢昵称 　　　　小明\t\t\t\t\n┣┅┅╉┄┄┤\n🗒️今日阅读　　12\t\t\n┗┅┅┹┄┄┘\n"
        assertEquals("https://a.example\n🧢昵称 小明\n🗒️今日阅读 12", cleanNotice(raw))
    }

    @Test
    fun `短提示仍用普通提示`() = assertFalse(isLongNotice(cleanNotice("\n✅️登录成功")))

    @Test
    fun `多行内容改用页面`() = assertTrue(isLongNotice((1..6).joinToString("\n") { "第 $it 行" }))

    @Test
    fun `保存按钮加在网页末尾`() {
        val page = withSaveBar("<html><body><script>var a='</body>';</script><p>1</p></body></html>")
        assertTrue(page.endsWith("</body></html>"))
        assertTrue(page.indexOf("wrist-save") > page.indexOf("<p>1</p>"))
    }

    @Test
    fun `没有 body 结束标签也能加上按钮`() = assertTrue("wrist-save" in withSaveBar("<p>1</p>"))
}
