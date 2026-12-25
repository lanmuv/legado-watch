# 腕上阅读（圆屏手表版）

在 [Legado Max](https://github.com/Suml-1/Legado_Max) 基础上增加的 `appWatch` 渠道，按 466×466 圆屏、Android 11 手表设计。沿用原项目的 GPL-3.0 许可证。

## 结构

- `app/src/appWatch/`：手表界面（书架、搜索、详情、目录、导入、书源、设置、阅读页菜单）、表冠、首次启动的默认设置。
- `app/src/main/.../watch/WatchMode.kt`：主工程询问手表界面的唯一入口，其他渠道不受影响。
- `app/src/main/.../page/provider/RoundPageGeometry.kt`：正文每行按所在高度的弦长排版。上下滚动模式没有固定行高位置，改用固定左右边距。
- `LegacyScreenAdapter.kt`：没有重做的手机页面缩小显示、缩进到圆内，并让表冠能滚动。
- `SwipeBack.kt`：手机页面和弹窗的右滑返回。系统自带的右滑关闭在 `Base.AppTheme` 里关掉了，否则会和左右翻页冲突。
  弹窗移动的是整个窗口，不能改成移动窗口里的根视图：有的手表不清空移开后的区域，旧画面会一条条留下来。页面移动的是内容，前提是窗口有底色（阅读页会把底色去掉，拖动前要补上）。
- `DialogWindows.kt`：发现应用里弹出的所有弹窗（DialogFragment、直接 `show` 的 Dialog、Compose 弹窗和底部面板），统一收进圆内、接上右滑和表冠。自己做的全屏弹窗要么先接上 `attachCallback`，要么把 `decorView.tag` 设为 `DialogWindows.OWN`，否则会被缩小。
- `ReaderScreens.kt`：换源、书内搜索、阅读设置、TXT 目录规则。`AudioScreen.kt`：盖在手机版听书页上的播放界面，播放逻辑仍由原页面负责。`LogScreen.kt`：运行日志。
- `res/values/dimens.xml`：缩小手机页面顶栏图标的宽度，不然标题会被挤没。
- `WatchLogin.kt`：书源登录的圆屏布局。
- `watch-web/`：网页内核配套包，独立的 Gradle 工程，内置 GeckoView（Firefox 的内核），单独安装，包名 `io.legado.app.watch.web`。
  很多手表系统没有 WebView，应用内「设置 → 网页内核」按处理器架构下载。`WebEngine.kt` 绑定它的服务：后台渲染（`BackstageWebView` 在没有 WebView 时走这里）、显示网页、带回源码和 Cookie。
  两边的消息约定分别写在 `WebEngine.kt` 和 `watch-web` 的 `Protocol.kt`，要一起改；配不上旧包时调高 `MIN_VERSION`。服务和页面用 signature 权限保护，两个包必须用同一个密钥签名。
  不支持书源在网页脚本里调用 `java`、`source`、`cache` 对象（`webJs` 规则的扩展接口）。
- `WatchBrowser.kt`、`WatchPages.kt`：书源用 `startBrowserAwait` 打开的设置网页转到手机上操作。手表显示二维码，网页由应用自带的网页服务发出，手机点「保存到手表」后把改过的源代码传回，书源得到的内容与本机浏览器一致。普通网址直接给手机打开。
- `WatchNotice.kt`：书源的长提示改成可滚动的页面。
- `ShelfTools.kt`、`CacheScreen.kt`、`AloudScreens.kt`：书架排序和分组、离线缓存、朗读控制和引擎选择。

Rhino 的 `Context` 和 `ScriptRuntime` 静态初始化互相依赖，两个线程各从一头开始会永久死锁（冷启动直接进阅读页时正文一直加载不出来）。新增脚本入口时先经过 `RhinoScriptEngine`，不要直接 `ScriptBindings()`；`RhinoInitDeadlockTest` 会检查。

安装包下载用 `WatchUpdater.fetchAll`，支持断点续传；公共的 `okHttpClient` 限定整个请求 60 秒，不能拿来下大文件。

手表系统可能没有 WebView。新增打开网页的入口时，先用 `WatchMode.webViewMissing(context, url)` 判断，否则会闪退；给了网址就改由 `WatchBrowserActivity` 用网页内核或二维码打开。

## 构建

下面的脚本依赖作者自己的构建服务器（`~/bsh` 是登录服务器执行命令的包装）。在自己的电脑上，配好签名参数后直接运行 `./gradlew :app:assembleAppWatchRelease` 即可。

```sh
scripts/watch-remote.sh                                   # 正式包
scripts/watch-remote.sh :app:testAppWatchReleaseUnitTest --tests '*RoundPageGeometryTest'
scripts/watch-emulator.sh start                           # 圆屏模拟器，用完 stop
scripts/watch-release.sh "更新说明"                       # 发布到对象存储，应用内「检查更新」读取
scripts/watch-web.sh                                      # 网页内核配套包（arm64、arm32）；加 X86 给模拟器用
scripts/watch-web-release.sh "更新说明"                   # 发布配套包和 web.json
```

版本号在 `watch.properties`，配套包的在 `watch-web/web.properties`。签名密钥只在构建服务器 `/root/legado-watch-signing`，丢失后无法覆盖安装升级，请自行备份。
