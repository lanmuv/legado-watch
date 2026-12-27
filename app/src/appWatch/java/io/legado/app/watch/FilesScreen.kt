package io.legado.app.watch

import android.app.Activity
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.wear.compose.foundation.lazy.items
import io.legado.app.constant.AppConst
import io.legado.app.utils.openFileUri
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 文件管理：一个文件夹一页，右滑回到上一级。不传 [folder] 时从应用自己的目录开始 */
@Composable
internal fun FilesScreen(folder: File? = null, onChanged: () -> Unit = {}) {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val dir = remember(folder) { folder ?: activity.getExternalFilesDir(null)?.parentFile }
    var version by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<FileRow>?>(null) }

    LaunchedEffect(dir, version) { files = withContext(IO) { fileRows(dir) } }

    fun open(file: File) = runCatching {
        activity.openFileUri(FileProvider.getUriForFile(activity, AppConst.authority, file))
    }.onFailure { activity.toastOnUi("手表上没有能打开它的应用") }

    fun askDelete(row: FileRow) = overlays.confirm("删除「${row.file.name}」？删掉后找不回来。", "删除", danger = true) {
        if (row.file.delete()) onChanged() else activity.toastOnUi(if (row.isFolder) "只能删空文件夹" else "删不掉这个文件")
        version++
    }

    fun menu(row: FileRow) = overlays.menu(
        row.file.name,
        listOfNotNull(
            MenuEntry("打开") { open(row.file) }.takeIf { !row.isFolder },
            MenuEntry("删除", danger = true) { askDelete(row) },
        ),
    )

    Page(if (folder == null) "文件管理" else dir?.name) {
        val all = files
        val shown = all?.filter { it.file.name.contains(filter, ignoreCase = true) }
        when {
            all == null -> item { Hint("正在读取…") }
            all.isEmpty() -> item { Hint("空文件夹") }
        }
        if (shown != null && shown.isEmpty() && filter.isNotEmpty()) item { Hint("没有名字里带「$filter」的文件") }
        items(shown.orEmpty(), key = { it.file.path }) { row ->
            ItemCard(row.file.name, row.detail(activity), trailing = if (row.isFolder) "›" else null, onLongClick = { menu(row) }) {
                if (row.isFolder) overlays.push { FilesScreen(row.file) { version++ } } else menu(row)
            }
        }
        if (all != null && all.size > FILTER_FROM) {
            item {
                ItemCard("按名字查找", filter.ifEmpty { "共 ${all.size} 项" }, titleColor = WColors.accent) {
                    overlays.input(TextRequest("按名字查找", filter, hint = "留空显示全部") { filter = it.trim() })
                }
            }
        }
        if (!all.isNullOrEmpty()) item { Hint("长按可以删除") }
    }
}

/** 东西少的时候一眼能看完，不用查找 */
private const val FILTER_FROM = 8

internal class FileRow(val file: File, val isFolder: Boolean, val count: Int, val size: Long, val time: Long) {
    fun detail(activity: Activity): String = if (isFolder) {
        if (count == 0) "空文件夹" else "$count 项"
    } else {
        "${Formatter.formatShortFileSize(activity, size)} · ${SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(time))}"
    }
}

/** 文件夹在前，同类按名字排。大小和数量先读好，滚动时不再碰磁盘 */
internal fun fileRows(dir: File?): List<FileRow> = dir?.listFiles().orEmpty()
    .map { file ->
        val isFolder = file.isDirectory
        FileRow(file, isFolder, if (isFolder) file.list()?.size ?: 0 else 0, file.length(), file.lastModified())
    }
    .sortedWith(compareBy({ !it.isFolder }, { it.file.name.lowercase() }))
