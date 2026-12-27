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
- `WebEngine.kt`：很多手表系统没有 WebView，网页交给另外安装的「腕上浏览器」（单独的项目，内置 Firefox 的内核 GeckoView，包名 `com.wristweb`），应用内「设置 → 腕上浏览器」按处理器架构下载。这里绑定它的服务：后台渲染（`BackstageWebView` 在没有 WebView 时走这里）、显示网页、带回源码和 Cookie。
  两边的消息约定分别写在 `WebEngine.kt` 和浏览器项目的 `Protocol.kt`，要一起改；配不上旧包时调高 `MIN_VERSION`；只有新包支持的功能按 `NEW_PROTOCOL` 判断（浏览器 1.2 起能清登录、关网页脚本，订阅源关了脚本而浏览器太旧时会提示更新）。浏览器会核对调用方的包名和签名，自己编译的版本用不了它。
  显示给用户的网页开着时，后台渲染和第二个网页照样能提交（段评网页自己就会要求这么做），所以排队的锁只在打开那几秒占着。
- `WebBridge.kt`：段评、书源设置这类网页要用 `java`、`source`、`cache` 对象，浏览器在另一个应用里，给不了。这里在 127.0.0.1 开一个带随机路径的临时服务，网页里放同名对象，每次调用转成一次请求，由同一个 `WebJsExtensions` 执行；能调用的方法和 WebView 一样，只有标了 `@JavascriptInterface` 的。只给书源自己做的网页用，网站的网页不给。
- `WatchBrowser.kt`、`WatchPages.kt`：书源用 `startBrowserAwait` 打开的设置网页。`WatchPageServer` 是只提供这一个网页的小服务，路径随机，点「保存到手表」后把改过的源代码传回，书源得到的内容与本机浏览器一致。在手表上打开时只监听 127.0.0.1，不用联网；点了「用手机操作」才在局域网地址上另开一个并显示二维码，保存、离开或十分钟没人用就关。它和「网页传书」无关，不要接回 `WebService`，那边能读写整个书架和书源。
- 书源等网页结果时，每次验证有一个编号（`SourceVerificationHelp.EXTRA_REQUEST`），只有带着这个编号的网页能答复。30 秒没打开或者 15 分钟没结果就报错，放开后面的验证。
- `WebCookies.kt`：腕上浏览器自己也存着登录状态。书源清 Cookie 时先记下域名，下次打开网页让浏览器一起清，确认清掉才划掉；网页开着时清过的，它带回来的 Cookie 不要。
- `WatchCaptcha.kt`：图片验证码。和网页验证一样带着编号，页面关掉就答复书源。
- `WatchInput.kt`：文字输入（系统输入法和内置英文键盘）和跳章用的数字键盘 `Overlays.number`。
- `ThemeScreen.kt`：主题。手表界面的颜色都从 `WColors` 取，写在 `highlight` 底色上的小字用 `accentOnHighlight`、`dimOnHighlight`；由 Legado 主题的背景色和强调色推算（`WatchPalette`，保证文字对比度），不要再写死颜色。
- `RssScreens.kt`：订阅源的分类、文章列表和收藏。
- `WatchNotice.kt`：书源的长提示改成可滚动的页面。
- `ShelfTools.kt`、`CacheScreen.kt`、`AloudScreens.kt`：书架排序和分组、离线缓存、朗读控制和引擎选择。

Rhino 的 `Context` 和 `ScriptRuntime` 静态初始化互相依赖，两个线程各从一头开始会永久死锁（冷启动直接进阅读页时正文一直加载不出来）。新增脚本入口时先经过 `RhinoScriptEngine`，不要直接 `ScriptBindings()`；`RhinoInitDeadlockTest` 会检查。

安装包下载用 `WatchUpdater.fetchAll`，支持断点续传；公共的 `okHttpClient` 限定整个请求 60 秒，不能拿来下大文件。

手表系统可能没有 WebView，有的声明了却没装，有的版本太旧。新增打开网页的入口时先问 `WatchMode.opensPage(context, url)`，返回 true 就是已经改由 `WatchBrowserActivity` 用浏览器或二维码打开（没有 WebView，或者用户选了「默认用浏览器打开」）；只是内嵌一小块网页的地方用 `webViewMissing(context)` 判断，否则会闪退。

手机版页面的顶栏图标超过一个时，`WatchMode.trimToolbar` 把多出来的收进「⋮」。列表项里名字被按钮挤没的，在 `app/src/appWatch/res/layout/` 放一份同名布局覆盖，控件编号必须和原布局一致。

## 构建

推送到 `watch` 或 `watch-*` 分支，GitHub Actions（`.github/workflows/watch.yml`）会同时跑单元测试和打混淆过的正式包，约十分钟，不占自己的机器。结果用 `gh run list -R lanmuv/legado-watch` 看。`watch` 分支的包还会签名，产物 `signed` 能直接安装；签名密钥放在只有 `watch` 能用的 `release` 环境里，其他分支的包没有签名，装不了。测试和发布前用脚本把包取到服务器上：

```sh
scripts/watch-sign.sh                                     # 当前提交构建成功后执行；不是 watch 分支的包在服务器上签。放在服务器 /root/legado-watch-out/
```

在自己的电脑上，配好签名参数后运行 `./gradlew :app:assembleAppWatchRelease`；不签名加 `-Punsigned`，只看界面加 `-PwatchFast`（不混淆，不能发布）。

手表版和手机渠道不能写在同一条 Gradle 命令里，会直接报错：测试类型、lint 和拆包是整个模块的设置，混在一起会改掉手机包。`assembleRelease` 这类不带渠道名的任务只构建手机渠道；`-PwatchFast` 只对手表任务起作用。

模拟器仍然在作者的服务器上开（`~/bsh` 是登录服务器执行命令的包装）。它内存小，几个项目共用，要先拿锁：

```sh
scripts/watch-lock.sh take                                # 先拿锁，用完 free
scripts/watch-emulator.sh start                           # 圆屏模拟器，用完 stop
```

版本号在 `watch.properties`，每次发布两个数都要加。签名密钥存了两份：服务器 `/root/legado-watch-signing`，和 GitHub 的 `release` 环境（只有主分支的签名任务能读，存进去就看不到原文）。丢失后无法覆盖安装升级，请自行备份。

## 测试

单元测试在 `app/src/testAppWatch/`。界面在模拟器里测：

```sh
scripts/watch-ui.sh setup                                 # 启动测试网站，装包，导入测试源
scripts/watch-ui.sh tap 设置 s 2 shot a texts             # 点、等、截图、列出文字；全部动作见脚本开头
```

`scripts/watch-test/` 是测试网站和测试源：

- **内核测试**：搜索后读第一章，正文会列出每项结果：取正文、执行脚本、换内容、没有网址、嗅探、跳转、302、禁止脚本的网页、指定 UA、清登录（清掉以后应该是空的，浏览器 1.1 及更早还会带着旧登录）。登录页用来测 Cookie 保存和带回。
- **段评测试**：登录页里有「段评」「坏域名」「空网址」「设置页」「大网页」（4.5 MB）五个按钮，正文里还有一个段评气泡。段评页会依次调用 `java`、`source`、`cache` 的方法并列出结果，最后一项在后台打开同一个网址，两边的内容不能串。
- **订阅测试**：分类、翻页、搜索（搜 `fail` 服务器会出错，不能显示上一次的结果）、文章正文。「订阅无脚本」的文章末尾应该是「脚本没有运行」；「订阅启动页」每打开一次数字加一。
- **边界测试**：搜 `f` 开头的词会断开连接，搜 `n` 开头的没有结果；「缺目录的书」要重试几次才有目录；「四百章的书」测跳章；登录要等五秒，账号填 `ok` 才成功；还有图片验证码（每换一张多一条竖线）和发现页里的网页。
- WebDAV 填 `http://10.0.2.2:8099/dav/`，账号密码随意：能登录但写不进去，用来看备份失败的提示；填 `davok/` 能写入，用来看只备份到云端的提示。

浏览器的 x86 包盖不住模拟器里已有的 arm 包，要先卸载。

发布前要用混淆过的正式包重测段评：`WebBridge` 靠反射和注解找方法，混淆规则不对时只有正式包会出错。改了 `WebEngine`、`WebBridge` 或 `WatchBrowser`，要用线上版本的腕上浏览器测，不能只测它还没发布的新版；两边都改了就新旧各测一遍。

## 发布

1. 提高 `watch.properties` 里的版本号，更新本文的「现状」和「版本记录」。
2. 推到 `watch-` 开头的分支，等 GitHub 构建成功，用 `scripts/watch-sign.sh` 取包，在模拟器里过一遍上面的测试。
3. 合并并推送 `watch` 分支，等它构建成功后再运行一次 `scripts/watch-sign.sh`。仓库是公开的，提交要用 GitHub 的匿名邮箱，不能带服务器地址和密钥。
4. `scripts/watch-release.sh "更新说明"` 先发布到对象存储，再建 GitHub Release（附件是安装包和 `latest.json`，标签打在当前提交上）。脚本会核对包名、版本号、签名、大小，以及两处是不是同一个文件。
5. 应用内「检查更新」先读 GitHub Release，连不上才用对象存储（流量有限，只作备用），所以两处都要发。GitHub 那一步失败时单独重跑 `scripts/watch-github-release.sh`。
6. 从公网把两处都下载一遍，核对 SHA-256；停模拟器，放锁。

## 现状

- 线上：腕上阅读 0.1.9；腕上浏览器见 [watch-web](https://github.com/lanmuv/watch-web)。
- 都只在 466×466 的 Android 11 模拟器上测过，真实手表还没有验证，尤其是腕上浏览器的 arm 版、打开网页的速度，以及弹窗侧滑重影（0.1.4 改过，模拟器上没有重现过原来的弹窗重影）。
- 还是手机版样式的页面都列在「设置 → 更多功能」，能用但不精致。其中「手机版主界面」的底栏是半透明的，会和书架内容叠在一起。
- 从手机恢复备份后，手表会用上手机的主题，可以在「设置 → 主题」改回「腕上橙」。

## 版本记录

- **0.1.9**：更新先走 GitHub，连不上才用对象存储；单独换过强调色后，主题页和设置里显示现在的颜色，点一下主题能还原。
- **0.1.8**：
  - 目录没取到时能重试，不再闪退；目录页停在当前章就能跳转，跳章用数字键盘，阅读菜单长按「目录」直接输入章号。
  - 搜索分清「没有这本书」和「书源没连上」，能看原因、重新搜。
  - 旧版腕上浏览器清不掉登录时不再当作已经清掉。
  - 只备份到云端时不再报失败；恢复用单独的目录，不会动到上次的备份；两个应用的安装包分开存，互不删除。
  - 书架按表盘宽度排按钮，网页传书开着时能看见；设置重新排序，界面文字可以大一号；浅色主题下高亮卡片的小字看得清。
  - 验证码、发现页的网页内容有了手表界面；登录按实际结果显示进度；手机操作到时间会停，能重新连接。
- **0.1.7**：恢复备份固定为合并；备份分别报告打包、本地和云端的结果；书源设置网页不再打开局域网管理服务，离线也能用；验证网页打不开时不再一直卡着；安卓 9 上能打开系统键盘；密码默认遮住，不改首尾空格；缓存章数、订阅搜索、已下载安装包的校验；清掉的登录不会再从浏览器回来（要浏览器 1.2）；中灰背景主题的对比度。
- **0.1.6**：段评和用到 `java`、`source`、`cache` 的书源网页能在腕上浏览器里打开；主题；「默认用浏览器打开」开关，去掉重复的「在手表上打开」；订阅的文章列表和收藏；书源管理、缓存导出等列表能看清名字。
- **0.1.5**：网页内核独立成腕上浏览器，与腕上AI 共用。
- **0.1.4**：弹窗侧滑重影、回到后台后退回书架、正文卡在「加载数据中」；可下载的网页内核；换源、书内搜索、听书等界面。
