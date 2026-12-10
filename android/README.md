# 墨间

Android 漫画阅读器。输入数字或带 JM 前缀的编号可查看作品封面、标题和章节。点章节名后可上下滑动连续阅读，屏幕附近的内页按需加载。点「缓存本章」可提前缓存整章，完成后可点「打开缓存」断网阅读。

在作品页点「☆ 收藏」会把封面、书名和编号保存在手机上。下次从首页的「我的收藏」点作品即可打开。断网时也能查看收藏卡片，重新获取章节需要联网。点「★ 已收藏」可取消收藏。

## 使用与构建

支持 Android 7.0 及以上，使用系统 WebView，旧设备需更新 Android System WebView。手机直接连接 JM 移动端服务，只请求联网权限。阅读页的「目录」保留本次缓存，「关闭」和系统返回键结束这次阅读。切换应用、旋转屏幕可继续阅读。如果系统直接终止进程，下次启动会先清理遗留目录。

使用 Android Studio 打开本目录，或配置 JDK 17 和 Android SDK 35，在本目录运行以下命令。

```powershell
.\gradlew.bat :app:assembleDebug
```

测试安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。macOS 和 Linux 可运行 `sh gradlew :app:assembleDebug`。

## 从一次阅读看代码

1. [ReaderNode.java](app/src/main/java/app/inkreader/ReaderNode.java) 是功能入口。启动时清理上次会话，装配本地 WebView 和原生接口。网页只加载 APK 内的界面和当前作品的临时图片。
2. [reader.js](app/src/main/assets/reader.js) 将搜索和收藏卡片接入同一作品页。用户点开章节后，[strip.js](app/src/main/assets/strip.js) 按页序保留连续占位，在可见区域附近加载图片，移出后释放画布并保留页高。「缓存本章」和在线阅读共用临时内页。
3. [JmSource.java](app/src/main/java/app/inkreader/JmSource.java) 读取作品与章节元数据，获取图片并计算每页的分条数。目录和图源来自 JM，API 版本、候选节点与请求规则集中在此。显示时由 `reader.js` 的 `pageElement` 按分条数恢复像素行。
4. [ReadingSession.java](app/src/main/java/app/inkreader/ReadingSession.java) 将图片存入应用私有的 `cache/reading/<会话编号>/`，章节索引留在内存。关闭作品先停止任务，再删除整个目录。会话结束后的请求无法重新写入。
5. [FavoriteShelf.java](app/src/main/java/app/inkreader/FavoriteShelf.java) 将收藏编号、名称与 JPEG 封面作为一条记录保存在应用私有 SQLite 数据库中。关闭作品只清理临时阅读内容。

界面布局和配色在 [index.html](app/src/main/assets/index.html) 和 [reader.css](app/src/main/assets/reader.css)。原生适配参考本仓库及 [JMComic-Crawler-Python](https://github.com/hect0x7/JMComic-Crawler-Python) 的移动端数据和图片格式，使用仓库的 MIT 许可。
