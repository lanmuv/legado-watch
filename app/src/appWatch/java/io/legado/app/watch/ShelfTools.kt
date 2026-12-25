package io.legado.app.watch

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.items
import io.legado.app.data.appDb
import io.legado.app.data.dao.BookShelfDisplay
import io.legado.app.data.entities.BookGroup
import io.legado.app.utils.cnCompare
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ShelfSort(val label: String) {
    READ("最近阅读"),
    UPDATE("最近更新"),
    NAME("书名"),
    AUTHOR("作者"),
    ;

    fun apply(books: List<BookShelfDisplay>): List<BookShelfDisplay> = when (this) {
        READ -> books.sortedByDescending { it.durChapterTime }
        UPDATE -> books.sortedByDescending { it.latestChapterTime }
        NAME -> books.sortedWith { a, b -> a.name.cnCompare(b.name) }
        AUTHOR -> books.sortedWith { a, b -> a.author.cnCompare(b.author) }
    }
}

/** 书架的排序、分组和查找条件；排序和分组会记住，查找词不记 */
internal class ShelfView(private val activity: Activity) {
    private var sortIndex by mutableIntStateOf(WatchPrefs.shelfSort(activity))
    private var groupId by mutableLongStateOf(WatchPrefs.shelfGroup(activity))
    var keyword by mutableStateOf("")

    var sort: ShelfSort
        get() = ShelfSort.entries.getOrElse(sortIndex) { ShelfSort.READ }
        set(value) {
            sortIndex = value.ordinal
            WatchPrefs.setShelfSort(activity, value.ordinal)
        }

    var group: Long
        get() = groupId
        set(value) {
            groupId = value
            WatchPrefs.setShelfGroup(activity, value)
        }
}

internal fun List<BookShelfDisplay>.matching(keyword: String): List<BookShelfDisplay> =
    if (keyword.isEmpty()) this else filter { it.name.contains(keyword, true) || it.author.contains(keyword, true) }

@Composable
internal fun ShelfViewScreen(view: ShelfView, close: () -> Unit) {
    val overlays = LocalOverlays.current
    val groups by remember { appDb.bookGroupDao.show }.watchAsState(emptyList())
    Page("整理书架") {
        item {
            ItemCard(if (view.keyword.isEmpty()) "在书架里查找" else "查找：${view.keyword}") {
                overlays.input(
                    TextRequest("书架查找", view.keyword, hint = "书名或作者，留空显示全部") {
                        view.keyword = it.trim()
                        close()
                    },
                )
            }
        }
        item { SectionTitle("排序") }
        items(ShelfSort.entries, key = { it.name }) { sort ->
            ItemCard(sort.label, selected = view.sort == sort) {
                view.sort = sort
                close()
            }
        }
        item { SectionTitle("分组") }
        items(groups, key = { it.groupId }) { group ->
            ItemCard(group.groupName, selected = view.group == group.groupId) {
                view.group = group.groupId
                close()
            }
        }
        item { ItemCard("管理分组", titleColor = WColors.dim) { overlays.push { GroupManageScreen() } } }
    }
}

private suspend fun createGroup(name: String): Boolean = withContext(IO) {
    val dao = appDb.bookGroupDao
    if (!dao.canAddGroup || dao.getByName(name) != null) return@withContext false
    val id = dao.getUnusedId()
    // 这个编号以前可能被别的分组用过，先把书上的旧标记清掉
    appDb.bookDao.removeGroup(id)
    dao.insert(BookGroup(groupId = id, groupName = name, order = dao.maxOrder + 1, enableRefresh = true))
    true
}

@Composable
private fun GroupManageScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val groups by remember { appDb.bookGroupDao.flowSelect() }.collectAsStateWithLifecycle(emptyList())

    fun menu(group: BookGroup) = overlays.menu(
        group.groupName,
        listOf(
            MenuEntry("改名") {
                overlays.input(
                    TextRequest("分组名", group.groupName) { text ->
                        val name = text.trim()
                        if (name.isNotEmpty()) scope.launch(IO) { appDb.bookGroupDao.update(group.copy(groupName = name)) }
                    },
                )
            },
            MenuEntry("删除分组", danger = true) {
                overlays.confirm("删除分组「${group.groupName}」？里面的书不会删除。", "删除", danger = true) {
                    scope.launch(IO) {
                        appDb.runInTransaction {
                            appDb.bookGroupDao.delete(group)
                            appDb.bookDao.removeGroup(group.groupId)
                        }
                    }
                }
            },
        ),
    )

    Page("分组") {
        item { NewGroupCard() }
        if (groups.isEmpty()) item { Hint("还没有分组。建好以后，长按书架上的书就能放进去") }
        items(groups, key = { it.groupId }) { group -> ItemCard(group.groupName) { menu(group) } }
    }
}

@Composable
private fun NewGroupCard() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    ItemCard("新建分组", titleColor = WColors.accent) {
        overlays.input(
            TextRequest("新分组的名字") { text ->
                val name = text.trim()
                if (name.isNotEmpty()) {
                    scope.launch { if (!createGroup(name)) activity.toastOnUi("已经有同名分组，或者分组太多了") }
                }
            },
        )
    }
}

/** 选择一本书属于哪些分组，可以多选 */
@Composable
internal fun BookGroupScreen(bookUrl: String, name: String) {
    val scope = rememberCoroutineScope()
    val groups by remember { appDb.bookGroupDao.flowSelect() }.collectAsStateWithLifecycle(emptyList())
    val current by remember {
        appDb.bookDao.flowShelfAll().map { list -> list.firstOrNull { it.bookUrl == bookUrl }?.group ?: 0L }
    }.collectAsStateWithLifecycle(0L)
    Page("分组") {
        item { Hint("《$name》放进哪些分组") }
        items(groups, key = { it.groupId }) { group ->
            ToggleCard(group.groupName, current and group.groupId != 0L) { on ->
                scope.launch(IO) {
                    val book = appDb.bookDao.getBook(bookUrl) ?: return@launch
                    book.group = if (on) book.group or group.groupId else book.group and group.groupId.inv()
                    appDb.bookDao.update(book)
                }
            }
        }
        item { NewGroupCard() }
    }
}
