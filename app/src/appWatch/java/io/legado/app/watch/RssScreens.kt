package io.legado.app.watch

import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.foundation.lazy.items
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import io.legado.app.data.appDb
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssSource
import io.legado.app.data.entities.RssStar
import io.legado.app.model.blockrule.BlockRuleStore
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.glide.OkHttpModelLoader
import io.legado.app.help.source.removeSortCache
import io.legado.app.help.source.sortUrls
import io.legado.app.ui.rss.article.RssArticlesViewModel
import io.legado.app.ui.rss.article.RssSortActivity
import io.legado.app.ui.rss.read.ReadRss
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 订阅源的分类；只有一个分类时直接显示文章 */
@Composable
internal fun RssSortScreen(sourceUrl: String, name: String) {
    val activity = LocalContext.current.findActivity() as AppCompatActivity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<RssSource?>(null) }
    var sorts by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var error by remember { mutableStateOf("") }

    suspend fun load(refresh: Boolean) = withContext(IO) {
        val current = appDb.rssSourceDao.getByKey(sourceUrl) ?: return@withContext
        if (refresh) current.removeSortCache()
        runCatching { current.sortUrls() }
            .onSuccess { list ->
                source = current
                sorts = list
                error = ""
            }
            .onFailure { error = it.localizedMessage ?: "分类读取失败" }
    }
    LaunchedEffect(sourceUrl) { load(false) }

    val current = source
    val list = sorts
    if (current != null && list?.size == 1) {
        RssArticlesScreen(current, name, list[0].first, list[0].second)
        return
    }
    Page(name) {
        if (current != null && !current.searchUrl.isNullOrBlank()) item { SearchItem(current, name) }
        when {
            error.isNotEmpty() -> {
                item { Hint(error, WColors.error) }
                item { ItemCard("重试", titleColor = WColors.accent) { scope.launch { load(true) } } }
            }
            list == null || current == null -> item { Hint("读取中…") }
            else -> {
                items(list) { (sort, url) ->
                    ItemCard(sort.ifBlank { "全部" }) { overlays.push { RssArticlesScreen(current, sort.ifBlank { name }, sort, url) } }
                }
                item { ItemCard("刷新分类", titleColor = WColors.dim) { scope.launch { sorts = null; load(true) } } }
            }
        }
        item { PhoneList(activity, sourceUrl) }
    }
}

@Composable
private fun PhoneList(activity: AppCompatActivity, sourceUrl: String) {
    ItemCard("手机版列表", "阅读记录、屏蔽规则等", titleColor = WColors.dim) {
        activity.startActivity(Intent(activity, RssSortActivity::class.java).putExtra("sourceUrl", sourceUrl))
    }
}

@Composable
private fun SearchItem(source: RssSource, name: String) {
    val overlays = LocalOverlays.current
    ItemCard("搜索文章", icon = Icons.Rounded.Search) {
        overlays.input(
            TextRequest("搜索「$name」") { word ->
                val key = word.trim()
                if (key.isNotEmpty()) overlays.push { RssArticlesScreen(source, key, "搜索", source.searchUrl.orEmpty(), key) }
            },
        )
    }
}

@Composable
private fun RssArticlesScreen(source: RssSource, title: String, sort: String, url: String, word: String? = null) {
    val activity = LocalContext.current.findActivity() as AppCompatActivity
    val overlays = LocalOverlays.current
    val vm = pageViewModel<RssArticlesViewModel>()
    val articles by remember {
        appDb.rssArticleDao.flowByOriginSort(source.sourceUrl, sort)
            .map { BlockRuleStore.filterRssArticles(activity, it, source.sourceUrl) }
            .flowOn(IO)
    }.collectAsStateWithLifecycle(null)
    var loading by remember { mutableStateOf(true) }
    var more by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    // 搜索结果和上一次的存在同一个分类里，清掉以前不显示
    var fresh by remember { mutableStateOf(word == null) }
    val scope = rememberCoroutineScope()

    fun refresh() {
        loading = true
        error = ""
        if (word == null) return vm.loadArticles(source)
        // 搜索失败、没有结果时数据库里还是上一个词的文章，所以先清空
        scope.launch {
            withContext(IO) { appDb.rssArticleDao.clearOld(source.sourceUrl, sort, Long.MAX_VALUE) }
            fresh = true
            vm.loadArticles(source)
        }
    }

    DisposableEffect(vm) {
        val onFinish = Observer<Boolean> {
            more = it
            loading = false
        }
        // 「加载更多」成功时只报页码，不报结束
        val onPage = Observer<Int> { if (vm.page > 1) loading = false }
        val onError = Observer<String> { error = it.lineSequence().first().take(200) }
        vm.loadFinallyLiveData.observeForever(onFinish)
        vm.loadErrorLiveData.observeForever(onError)
        vm.pageLiveData.observeForever(onPage)
        vm.init(sort, url, word)
        refresh()
        onDispose {
            vm.loadFinallyLiveData.removeObserver(onFinish)
            vm.loadErrorLiveData.removeObserver(onError)
            vm.pageLiveData.removeObserver(onPage)
        }
    }

    Page(title) {
        if (word == null && !source.searchUrl.isNullOrBlank()) item { SearchItem(source, title) }
        if (loading) item { Hint(if (articles.isNullOrEmpty()) "读取中…" else "正在更新…") }
        if (error.isNotEmpty()) item { Hint(error, WColors.error) }
        val list = articles.orEmpty().takeIf { fresh }.orEmpty()
        items(list, key = { it.link }) { article ->
            ArticleRow(article.title, article.pubDate, article.image, article.origin, article.read, onLongClick = {
                overlays.menu(article.title, listOf(MenuEntry("收藏") { star(activity, article) }))
            }) { read(activity, article) }
        }
        if (!loading) {
            if (list.isEmpty() && error.isEmpty()) item { Hint("这里没有文章") }
            if (more) {
                item {
                    ItemCard("加载更多", titleColor = WColors.accent) {
                        loading = true
                        error = ""
                        vm.loadMore(source)
                    }
                }
            }
            item { ItemCard("刷新", titleColor = WColors.dim, onClick = ::refresh) }
        }
    }
}

private fun star(activity: AppCompatActivity, article: RssArticle) {
    activity.lifecycleScope.launch {
        withContext(IO) { appDb.rssStarDao.insert(article.toStar()) }
        activity.toastOnUi("已收藏")
    }
}

private fun read(activity: AppCompatActivity, article: RssArticle) {
    activity.lifecycleScope.launch {
        val record = article.toRecord()
        withContext(IO) { appDb.rssReadRecordDao.insertRecord(record) }
        ReadRss.readRss(activity, record)
    }
}

@Composable
internal fun RssStarsScreen() {
    val activity = LocalContext.current.findActivity() as AppCompatActivity
    val overlays = LocalOverlays.current
    val stars by remember { appDb.rssStarDao.liveAll().flowOn(IO) }.collectAsStateWithLifecycle(null)
    fun remove(star: RssStar) {
        activity.lifecycleScope.launch(IO) { appDb.rssStarDao.delete(star.origin, star.link) }
    }
    Page("我的收藏") {
        val list = stars
        when {
            list == null -> item { Hint("读取中…") }
            list.isEmpty() -> item { Hint("还没有收藏。在文章列表里长按一篇就能收藏") }
            else -> items(list, key = { it.origin + it.link }) { star ->
                ArticleRow(star.title, star.pubDate, star.image, star.origin, false, onLongClick = {
                    overlays.menu(star.title, listOf(MenuEntry("取消收藏", danger = true) { remove(star) }))
                }) { read(activity, star.toRssArticle()) }
            }
        }
    }
}

@Composable
private fun ArticleRow(
    title: String,
    date: String?,
    image: String?,
    origin: String,
    read: Boolean,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
    Card(onClick = onClick, onLongClick = onLongClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = if (read) WColors.dim else WColors.text,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!date.isNullOrBlank()) {
                    Text(date, color = WColors.dim, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!image.isNullOrBlank()) Thumbnail(image, origin)
        }
    }
}

@Composable
private fun Thumbnail(image: String, origin: String) = key(image) {
    AndroidView(
        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)),
        factory = { context ->
            android.widget.ImageView(context).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                ImageLoader.load(context, image).apply(RequestOptions().set(OkHttpModelLoader.sourceOriginOption, origin)).into(this)
            }
        },
        onRelease = { view ->
            if (view.context.findActivity()?.isDestroyed == false) Glide.with(view.context).clear(view)
        },
    )
}
