# ComboReader

基于 [ComboLite](https://github.com/lnzz123/ComboLite) 插件化架构的 Android 阅读器：宿主进程里只有插件装载和共享 API，界面、语音、阅读器全部是插件。

## 结构

| 模块 | 作用 |
| --- | --- |
| `:app` | 宿主。**不含任何界面代码**，负责装插件、装配共享类 |
| `:ui-api` | 共享 UI 契约：`PageScaffold`、`PageTopBar`、`ScreenProvider`、`ReaderProvider` |
| `:tts-api` | 共享语音契约：`TtsEngine`、`TtsEngineRegistry`、`TtsConfigStore` |
| `:book-api` | 书库与排版：epub/txt 解析、`BookContent`、内置 `NanoHTTPD` 服务 |
| `:plugins:main-ui` | 主页 / 书架 / 收藏 / 设置四栏 + 书籍详情 |
| `:plugins:reader` | 阅读器：WebView 渲染，分页逻辑在页面脚本里 |
| `:plugins:system-tts`、`:plugins:qwen-tp` | 语音引擎插件 |

## 阅读管线

Kotlin 解析 epub，生成一份自包含 HTML（样式内联、图片走 `http://127.0.0.1:端口/book/{id}/res?p=...`），用内置 HTTP 服务以随机端口喂给 WebView —— 网页只管渲染、滚动、缩放，一个字都不解析。

分页：每章一页，章与章之间不拼接。文本与 HTML 边界各留一段按屏幕百分比计算的空白（`ReaderStyle.topBlankVh` / `endBlankVh`），页面脚本检测到「滚到的是 HTML 的边，而不是文字的边」时通过 `YGBridge.edge(±1)` 通知 Kotlin 换章；往回翻落在该章末尾，往后翻落在第一个有效内容（文字块或插图）的顶部。

## 设置

分类拆成二级页：**朗读**（引擎音色、密钥、试听）、**插件管理**（逐个插件启动／停止，带依赖警告）、**安装插件**、**关于**。

## 构建

```bash
./gradlew :app:assembleDebug
```

插件用 `aar2apk` 打成 APK 后由宿主在运行时用 `DexClassLoader` 装载，只出 debug 包。
