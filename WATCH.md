# 腕上阅读（圆屏手表版）

在 [Legado Max](https://github.com/Suml-1/Legado_Max) 基础上增加的 `appWatch` 渠道，按 466×466 圆屏、Android 11 手表设计。沿用原项目的 GPL-3.0 许可证。

## 结构

- `app/src/appWatch/`：手表界面（书架、搜索、详情、目录、导入、书源、设置、阅读页菜单）、表冠、首次启动的默认设置。
- `app/src/main/.../watch/WatchMode.kt`：主工程询问手表界面的唯一入口，其他渠道不受影响。
- `app/src/main/.../page/provider/RoundPageGeometry.kt`：正文每行按所在高度的弦长排版。上下滚动模式没有固定行高位置，改用固定左右边距。
- `LegacyScreenAdapter.kt`：没有重做的手机页面缩小显示、缩进到圆内，并让表冠能滚动。
- `SwipeBack.kt`：手机页面和弹窗的右滑返回。系统自带的右滑关闭在 `Base.AppTheme` 里关掉了，否则会和左右翻页冲突。
- `WatchLogin.kt`：书源登录的圆屏布局。
- `WatchBrowser.kt`、`WatchPages.kt`：书源用 `startBrowserAwait` 打开的设置网页转到手机上操作。手表显示二维码，网页由应用自带的网页服务发出，手机点「保存到手表」后把改过的源代码传回，书源得到的内容与本机浏览器一致。普通网址直接给手机打开。
- `WatchNotice.kt`：书源的长提示改成可滚动的页面。
- `ShelfTools.kt`、`CacheScreen.kt`、`AloudScreens.kt`：书架排序和分组、离线缓存、朗读控制和引擎选择。

手表系统可能没有 WebView。新增打开网页的入口时，先用 `WatchMode.webViewMissing()` 判断，否则会闪退。

## 构建

下面的脚本依赖作者自己的构建服务器（`~/bsh` 是登录服务器执行命令的包装）。在自己的电脑上，配好签名参数后直接运行 `./gradlew :app:assembleAppWatchRelease` 即可。

```sh
scripts/watch-remote.sh                                   # 正式包
scripts/watch-remote.sh :app:testAppWatchReleaseUnitTest --tests '*RoundPageGeometryTest'
scripts/watch-emulator.sh start                           # 圆屏模拟器，用完 stop
scripts/watch-release.sh "更新说明"                       # 发布到对象存储，应用内「检查更新」读取
```

版本号在 `watch.properties`。签名密钥只在构建服务器 `/root/legado-watch-signing`，丢失后无法覆盖安装升级，请自行备份。
