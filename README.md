# ComboReader

基于 [ComboLite](https://github.com/lnzz123/ComboLite) 插件化架构的 Android 阅读器：宿主进程里只有插件装载和共享 API，界面、语音、阅读器全部是插件。

## 结构

| 模块 | 作用 |
| --- | --- |
| `:app` | 宿主。**不含任何界面代码**，负责装插件、装配共享类 |
| `:ui-api` | 共享 UI 契约：`PageScaffold`、`PageTopBar`、`ScreenProvider`、`ReaderProvider`、`ShelfSyncProvider`、设置面板入口图标 |
| `:tts-api` | 共享语音契约：`TtsEngine`、`TtsEngineRegistry`、`TtsConfigStore` |
| `:book-api` | 书库与解析契约：`BookFormatParser` / `BookFormatRegistry`、`BookContent` 门面、`ReaderStyle`、内置 `NanoHTTPD` 服务 |
| `:patch-api` | 插件 mixin 注册、运行时 mixin 引擎、插件间补丁与宿主自重启接口 |
| `:capability-api` | 插件能力声明、依赖解析与按序加载 |
| `:mixin-api` | 插件 mixin 注解（`@Mixin` / `@Inject` / `@Overwrite`） |
| `:update-api` | 插件独立更新的宿主版本记录（`PluginUpdateStore`），宿主和检查更新插件共用 |
| `:plugins:main-ui` | 主页 / 书架 / 收藏 / 设置四栏 + 书籍详情 |
| `:plugins:format-parser` | 内置格式解析器：一个插件同时负责 epub 和 txt 的元数据、章节、正文片段与样式、资源读取 |
| `:plugins:reader` | 阅读器：WebView 渲染，分页逻辑在页面脚本里 |
| `:plugins:system-tts`、`:plugins:qwen-tp` | 语音引擎插件 |
| `:plugins:patch-manager` | 插件补丁管理：最先加载，支持插件间 mixin 与宿主补丁 |
| `:plugins:debug` | 调试：运行时动态 mixin 测试插件，默认停用；启用后提供调试面板 |
| `:plugins:sync` | 书架同步：通过 WebDAV / FTP / SFTP 在设备之间同步书籍文件、封面、阅读进度、收藏、阅读设置和朗读断点；同步时在通知栏显示进度；在设置首页注册「书架同步」面板 |
| `:plugins:update` | 检查更新：读取 GitHub 最新 Release 的 `plugin-updates.json`，宿主和每个插件都是独立 APK；只需要更新某个插件时不用下载宿主大包 |

## 插件能力与依赖

插件在 AndroidManifest 的 `<application>` 下用 meta-data 声明能力：

| meta-data | 含义 |
| --- | --- |
| `plugin.provides` | 这个插件提供的能力（逗号分隔） |
| `plugin.requires` | 硬依赖；加载前必须至少有一个已启用的提供者 |
| `plugin.optionalRequires` | 软依赖；有提供者就排在它后面加载，没有也能启动 |
| `plugin.loadPriority` | 加载优先级（整数，越大越先；同优先级按插件 id） |

当前的声明：

- `patch-manager`：提供 `patch.manager`，`loadPriority=10000`，最先加载
- `main-ui`：提供 `ui.main`，可选依赖 `reader`、`tts.engine`、`book.parser`
- `format-parser`：提供 `book.parser`，同时声明 `epub`、`txt` 两种格式
- `reader`：提供 `reader`，可选依赖 `book.parser`
- `system-tts`：提供 `tts.engine`、`tts.engine.system`
- `qwen-tp`：提供 `tts.engine`、`tts.engine.qwen`
- `debug`（显示名「调试」）：提供 `debug.tools`，`loadPriority=500`，默认停用
- `sync`（显示名「书架同步」）：提供 `sync`，在设置首页注册「书架同步」面板
- `update`（显示名「检查更新」）：提供 `update.checker`，在设置首页注册「检查更新」面板

宿主在启动、安装或手动启动插件时通过 `PluginCapabilityManager`（`:capability-api`）读取声明、解析依赖，再按「提供者先于消费者」的顺序逐个调用 `PluginManager.launchPlugin`。缺少硬依赖的插件不会加载，原因写入日志并显示在插件管理页；停止唯一提供者前也会检查是否还有已加载的硬依赖方。

内置插件（debug assets）只在**没安装**或 **assets 里的 APK 与已安装 APK 的 SHA-256 不同**时覆盖安装；内容相同直接跳过，也不会改动用户设置的启用 / 停用状态。如果某个插件是在当前宿主版本下从 Release 单独更新（或手动装的）的，宿主会在 `files/plugin-updates.json` 里记一笔；宿主版本没变时，启动同步会保留这个插件，等宿主升级后恢复由 assets 接管。插件加载仍然每次冷启动做一遍（进程内实例不跨进程存活）。

`patch-manager` 和 `main-ui` 的 mixin 类直接编在各自插件的 `classes.dex` 里。插件 `onLoad` 调 `PatchHost.ensure` 时，宿主从插件 APK 的 `classes*.dex` 中提取带 `@Mixin` 的类，重新打成补丁 dex 放进 `files/mixins`（旧的 `assets/mixin.dex` 仍兼容）。下一次启动时，`patch-manager` 的 mixin 织入 `com.combo.core.runtime.lifecycle.PluginLifecycleManager.instantiatePlugin`，在插件入口类加载前通过 `PluginPatchHooks` 通知补丁管理插件。

### 插件之间的 mixin

一个插件里的 `@Mixin` 如果目标类属于**另一个插件**，就属于插件间 mixin。宿主在解析能力声明时会扫描各插件 APK 的类归属和 `@Mixin` 目标，自动得到 `mixinTargets`（不需要写 manifest meta-data）：

- 源插件的 `plugin.loadPriority` 必须**高于**目标插件，否则源插件被阻止并记录原因；目标插件仍会加载，只是不会打补丁。
- 合法的源插件会被排在目标插件之前；提供 `patch.manager` 的补丁管理插件固定在所有其他插件之前加载。
- 目标插件实例化前，补丁管理插件从已加载的源插件 APK 里提取对应的 `@Mixin`，生成只作用于目标插件的补丁 dex，并把目标插件的 `PluginClassLoader` 换成 `dexPath = 补丁 dex + 原 APK` 的实例。目标插件入口类第一次加载就是补丁后的版本。
- 插件间补丁在冷启动时直接生效，**不需要重启 App**。只有宿主类补丁（`PatchHost.ensure` 登记的）才走 `files/mixins` 和下一次启动/重启流程；`PatchHost` 提取宿主补丁时会自动排除目标是插件类的 mixin。

手动启动目标插件时，如果还有启用的 mixin 源插件没加载，设置页会拒绝并提示先启动源插件。

## 调试插件与手动启动重启提示

`:plugins:debug` 是内置调试插件，第一次从 debug assets 安装时宿主会把它设为停用；之后每次启动保留用户在插件管理页里的选择。启用后它做两件事：

- 一个宿主 hook：`PluginLifecycleManager.instantiatePlugin`；
- 一个插件间 hook：`system-tts.PluginEntryClass.onLoad`。因为它是 mixin 源，`loadPriority=500`，高于 `system-tts` 的 0，冷启动时会先于目标加载。

它在 `onLoad` 里向 `SettingsPanelRegistry` 注册「调试面板」，所以只有运行中时设置首页才会出现这个入口；面板显示宿主 mixin 状态、目标插件状态和插件间补丁是否已经应用，并可刷新或立即重启。插件停用后入口自动消失。

插件管理页手动启动插件后，如果该插件登记了宿主 mixin 但本次进程还没生效（`PatchHost.requiresRestart`），宿主会取消 5 秒兜底自动重启，弹窗询问「立即重启 / 稍后」。选「稍后」不会自动重启，补丁留到下次冷启动生效。

冷启动加载完插件后，如果这一批加载登记了需要重启才能生效的补丁，宿主会先弹一条 Toast，再切到独立进程的重启界面（`:relaunch`），停留片刻后结束旧主进程并重新拉起主界面。

## 系统兼容

- `minSdk = 24`（Android 7.0），`targetSdk = 36`、`compileSdk = 36`（Android 16）。
- Android 9+ 的宿主补丁链路走 `android:appComponentFactory`：进程启动前生成 runtime patch dex，由 `PatchFactory` 返回的新 `DexClassLoader` 先加载补丁类。
- Android 7.0–8.1 没有 `appComponentFactory`，改由 `HostApp.attachBaseContext` 调 `LegacyPatchInstaller`：生成同样的补丁 dex，再反射把补丁 `dexElements` 前置到 App 自己的 `BaseDexClassLoader`。这套方式只能影响注入后首次加载的类；`Application`、`BaseHostApplication` 这类在注入前已经加载的类无法替换（例如 main-ui 针对 `BaseHostApplication.onCreate` 的演示 mixin 在 Android 7/8 上不会生效）。`PluginLifecycleManager` 在注入时尚未加载，插件间 mixin 可以继续工作。
- Android 7/8 的 `PathClassLoader` 注入依赖反射内部字段（`pathList` / `dexElements`），只在这些没有 hidden API 限制的版本上使用；从 Android 9 起仍走 `appComponentFactory`。
- 真机在 Android 16 上验证过正常路径；也在 Android 16 上临时去掉 `appComponentFactory`，验证了反射前置补丁 dex 后 `PluginLifecycleManager` 钩子能生效。Android 7.0–15 未逐版本实测。

## 阅读管线

Kotlin 通过 `BookFormatRegistry` 找到对应格式的解析器插件（内置 `format-parser` 同时负责 epub / txt）。阅读页的静态外壳放在阅读器插件自己的 `plugins/reader/src/main/assets/reader/`（`index.html` / `reader.css` / `reader.js` / `jquery-3.7.1.min.js`），随插件 APK 一起打包；阅读器 `onLoad` 时把读取器注册给宿主的 `BookServer`（`BookServer.registerPageAssets`），宿主只提供 HTTP 路由（只监听 `127.0.0.1`、随机端口），不占这份资源：

- `/reader/*`：阅读页的静态 HTML / CSS / JS
- `/book/{id}/chapter/{index}?设置参数`：返回静态 HTML 外壳，设置和落点在查询串里
- `/book/{id}/chapter/{index}/data?...`：这一话的 JSON —— 正文 HTML 片段、原书样式表、阅读设置、上下留白和落点
- `/book/{id}/res?p=...`：epub 内的图片 / 字体等原始字节

页面脚本（`reader.js`）启动后自己取 `/data`，把正文渲染进 `#yg-text`、把原书 CSS 插进 `<head>`、按设置写 `#yg-live-style`，再调 `YGBridge.ready()` 通知 Kotlin。页面底部有常驻页脚：左侧电量图标（经 `YGBridge.batteryLevel()` 取当前电量）和时间，右侧当前话号 / 总话数与全书百分比。改页面结构 / 样式 / 脚本只动阅读器插件 assets 里的文件，不用改 Kotlin；解析器只负责交正文片段和样式表，不再拼整页 HTML。

新增格式只需要写一个实现 `BookFormatParser` 的插件并注册进 `BookFormatRegistry`，`formats` 可以一次声明多个扩展名；书籍导入的元数据、章节列表、正文数据（`chapterContent`）和图片资源都会自动走这个解析器，宿主和阅读器不用改。

分页：每章一页，章与章之间不拼接。文本与 HTML 边界各留一段按屏幕百分比计算的空白（`ReaderStyle.topBlankVh` / `endBlankVh`），页面脚本检测到「滚到的是 HTML 的边，而不是文字的边」时通过 `YGBridge.edge(±1)` 通知 Kotlin 换章；往回翻落在该章末尾，往后翻落在第一个有效内容（文字块或插图）的顶部。

阅读页界面：点正文显隐顶栏和底栏。顶栏有退出、加/删书签、全书搜索、阅读设置；底栏有上一话/下一话、话内进度滑杆、目录 / 书签 / 朗读三个图文按钮和全书进度。目录、书签、全文搜索、朗读、阅读设置放在同一个原生 `ModalBottomSheet` 里，按应用自己的 Material 主题绘制。面板对 Material3 1.3.2 的两个已知单击问题做了兜底：`ReaderPanels.kt` 里检测 sheet 动画卡死并重置，`ReaderSheetGuard.kt` 里识别并补回 fling 后 no-op settle 吞掉的第一下点击。

- 朗读：底栏的「朗读」按钮打开朗读面板。面板中间是歌词式列表：当前话正文按句和长句断点切成行，整话可上下滑动，当前行自动居中放大高亮、其余行变淡；点某一行会跳朗读起点并让正文滚到这一句（正在朗读时从该句重读）。**一句话合成一段音频、单独播放**，合成协程会往前预取 3 句；`MediaPlayer` 的句内进度更新系统媒体播放器的进度条。系统 TTS 的 wav 播完即删，系统 TTS 插件另外会清理超过 10 分钟的遗留 wav。面板里有「音源选择」按钮，进入新页面选朗读引擎和音色（选择记在 `reader_tts` 偏好里）；「阅读设置」按钮打开弹窗，调语速（0.5–2.0 倍）、音调（0.5–2.0 倍）和句间停顿（0–3000 ms，存 `reader_tts_settings`）。换书或换话会停。纯符号的段落（`***`、`……` 这类分隔）不进朗读队列，免得交给引擎后报错；朗读时正文页会跟着当前句滚动并把该句高亮（CSS `::highlight`，不支持时退回半透明色块）；退出阅读页后后台朗读仍继续，重新进来会落回当前句。朗读断点按书保存（`reader_tts_progress`，记话号、行号和那一行文本），进程重启后打开朗读面板会落回上次停下的那一行，「开始朗读」从那里接着读；书库进度也跟着朗读位置更新。
- 媒体播放：朗读引擎放到进程共享的 `ReaderTtsHub`，朗读时由阅读器插件的前台服务 `ReaderPlaybackService`（宿主 `HostPluginService` 代理）挂上 `MediaSession` 和媒体通知，通知栏 / 锁屏 / 系统媒体控制里显示书名与当前话，可播放 / 暂停 / 停止，耳机与蓝牙媒体键走 `MediaSession.Callback`；同时申请音频焦点。离开阅读页继续播放，换书或换话才停止。

- 阅读页全屏：进入阅读页隐藏状态栏和导航栏，边缘滑动只临时唤出，退出阅读页恢复；正文铺满屏幕，只避开刘海 / 挖孔（`WindowInsets.displayCutout`）。
- 阅读设置全局保存：主题（跟随应用 / 预设 / 自定义底色与文字色）、字号、行距、页边距、首行缩进、字体、音量键翻页（默认关；打开后音量上键上一页、音量下键下一页，面板开着时音量键照常调音量）、标点与数字着色（默认关；打开后阅读页脚本给括号、引号、常见标点和数字套强调色，颜色随阅读底色自动取）、引号与括号内文字着色（默认关；打开后给引号、括号、书名号等括起来的整段文字上色，颜色随阅读底色自动取）。改字号或主题时通过页面脚本原地更新 CSS，不重载章节，位置按比例保留。
- 书签记录「话号 + 话内比例」，存在 `SharedPreferences`，从列表点回跳到原位置。
- 全文搜索逐章取纯文本，结果按章分组并带命中片段；点结果后用 DOM 文本节点定位到命中位置。
- 目录 / 书签 / 搜索点中某一话时，当前话直接滚动，别的章节加载到指定落点。

## 设置

分类拆成二级页：**朗读**（引擎音色、密钥、试听）、**插件管理**（逐个插件启动／停止，带依赖警告）、**安装插件**、**关于**。

插件还可以在设置首页注册扩展面板（`SettingsPanelRegistry`，如「调试面板」「书架同步」「检查更新」），插件停用后入口自动消失。面板同时实现可选接口 `SettingsPanelIconProvider` 就能给入口指定图标（`SettingsPanelIcons.update` / `.sync` / `.debug`）；没实现的旧插件继续用默认的扳手图标。图标是 24dp 单色矢量图，颜色跟着设置首页统一着色，不使用插件 APK 里的彩色方图。

## 书架同步

`sync` 插件在设置首页注册「书架同步」面板，用 WebDAV / FTP / SFTP 在设备之间、多个备份目标之间同步书架：

- 配置项：可以添加多个备份目标（WebDAV / FTP / SFTP 任选），每个目标填名称（可选）、服务器地址、端口（FTP / SFTP 可选，默认 21 / 22）、账号、密码 / 应用密码、远程目录（默认 `ComboReader`）；面板用目标卡片列表管理，点一张卡片在下面编辑，添加 / 删除都在列表里。应用启动时自动同步是全局开关（默认开）。面板里可以「测试连接」（逐个目标测，结果直接显示在对应卡片上，会真的写一个探针文件再删掉，FTP 数据通道有问题时不会再误报成功）「立即同步」。
- 多目标同步：每次先读所有已配置目标的 `shelf.json`，取 `updatedAt` 最新的那个作为基准（主目标），把本地和它按原来的规则合并；合并完再把最终清单和缺的书 / 封面补传到其余目标，并清掉墓碑对应的旧文件。删除按基准目标的清单和本地快照判断；某个目标连不上只记一条未完成，其它目标照常同步。**只要至少有一个目标完成了这一轮同步，整轮就算同步成功**，不能因为某个目标长期不可用就把整轮报成失败；全部连不上才报错。同步摘要会写明「基准：目标 N（协议）」、更新了几个备份目标，以及还有几项未完成。
- 主页顶栏原来的刷新按钮现在是同步按钮（`ShelfSyncRegistry`）：已经配置好至少一个目标就直接触发一次同步并 Toast「正在同步书架…」；还没配置就切到设置页并直接打开「书架同步」面板（同步插件没加载时落在设置首页）。设置页按 `SettingsTab(requestPanelId = ...)` 接收这个跳转请求。
- 同步进度通知：同步期间由 `SyncService` 前台服务（宿主 `HostPluginService` 代理，类型 `dataSync`）在通知栏显示当前步骤和当前文件上传百分比，切到后台 / 锁屏时进程不会因为失去前台而被冻结；同步结束后进度通知换成「同步成功 / 同步失败」的结果通知，点开回到 App。同步成功（至少一个目标完成）时结果通知显示约 2.5 秒后自动收起；失败通知保留，点开能回到 App 看原因。Android 13+ 需要通知权限，面板里点「立即同步」时会先请求授权，面板上也会给出「开启通知」的入口。
- 传输：WebDAV 复用宿主经 ComboLite → Coil 带进来的 OkHttp 4.12.0（MKCOL / GET / PUT / DELETE，写清单带 ETag 条件请求）；FTP 用宿主带的 Apache Commons Net 3.8.0（明文 FTP、二进制传输，建目录后切到远程目录根；连接后自动探测数据连接方式，依次试 EPSV / PASV，两个被动命令都不支持时退回主动模式，域名有 IPv4 时优先 IPv4；上传按远端 `SIZE` 断点续传，失败会断开重连并重试，清单写入失败也会重连重试，避免一次传输中断后控制连接错位、后续命令收到 `500 Unknown command`）；SFTP 用宿主带的 JSch 2.28.10（密码登录，sftp 通道）。这两个库加在宿主 `app` 的 `implementation` 里，插件只 `compileOnly` 引用。
- SFTP 首次连接用 TOFU：按主机 SHA-256 记住主机密钥（`combo_sync_hostkeys` 偏好），以后对不上就报错，面板里可以「清空已信任的 SFTP 主机密钥」；FTP / SFTP 没有条件写，并发同步时是后写覆盖（WebDAV 有 ETag 会重试合并）。
- 阅读设置与朗读断点：同步目录根上的 `settings.json` 保存阅读显示（字号 / 行距 / 字体 / 边距 / 主题色 / 音量键翻页 / 标点与引号内文字着色）、朗读语速音调和引擎 / 音色，以及每本书的朗读断点（按书内容 sha256 索引）。阅读设置以最后一次修改时间（`combo_reader_settings_meta`）为准，新的覆盖旧的；朗读断点每本按自己的 `updatedAt` 合并。合并结果写回本机，再覆盖到所有能读到设置文件的目标；阅读页和朗读引擎监听本机偏好，远端的显示 / 朗读设置合入后不需要重启就会生效。TTS API Key 和各同步目标的账号密码仍只存本机，不进这个文件。`settings.json` 是整体覆盖写，不走断点续传。
- 远端目录结构：`shelf.json`（书清单 + 删除墓碑）、`settings.json`（阅读设置 + 朗读断点）、`books/<sha256>.<ext>`（书文件）、`covers/<sha256>.img`（封面）。三种后端共用这套目录结构。
- 书的身份是书文件内容的 sha256，两台设备各自导入同一个文件也能对上；加书、删书、阅读进度、收藏、最后打开时间都会同步。删书时写墓碑（`deleted`），另一台设备同步时删掉本地书并清理远端文件；之后重新导入同一本（`addedAt` 晚于墓碑）会撤掉墓碑再重新上传。
- 进度按「上次同步快照」做三方合并：只一边改了就用那一边，两边都改时 `lastOpenedAt` 新的胜；收藏首次同步取并集，之后只一边改了用那一边，两边都改本地优先。`BookLibrary` 为此新增了 `adoptSynced`（把下载的文件收进书库）和 `applySynced`（写回合并后的进度 / 收藏，不刷新 `lastOpenedAt`）。
- 首次同步会把本机全部书文件上传；别台设备缺的书会下载，封面也一起传。远端清单里缺条目而没有墓碑时不删本地，只当作清单缺项重新上传，避免清单丢失时误删书。
- 配置与同步状态分别在 `combo_sync_settings` / `combo_sync_state` 偏好里；多目标存成 `targets` JSON 数组，旧版单目标字段会在第一次读取时自动迁成第一个目标；书的哈希按路径 + 大小 + 修改时间缓存，避免每次同步重算。

## 检查更新与插件级发布

`update` 插件在设置首页注册「检查更新」面板，直接请求 `https://github.com/<owner>/<repo>/releases/latest/download/plugin-updates.json`，再按清单里的 tag 拼出各附件地址。这条下载链路不经过 GitHub REST API，不会撞上匿名 API 每小时 60 次的限流，也不需要 token：

- 清单列出宿主和每个插件的 `versionCode` / `versionName`、附件名、大小和 SHA-256。宿主和插件都按 `versionCode` 判断有没有新版，SHA-256 只用于下载校验。**发布时只有改动过的插件才需要上调 `plugins/<模块>/src/main/AndroidManifest.xml` 里的 `versionCode` / `versionName`**；没改的插件保持原版本，不会让所有设备都提示更新。
- 应用每次冷启动后会自动检查一次（每个进程一次）：宿主或已安装插件有更高 `versionCode` 时弹窗提示，点「查看更新」会切到设置页并打开「检查更新」面板，点「稍后」本次进程不再弹。未安装的插件不在启动弹窗里提醒，只显示在面板里；自动检查失败时安静跳过，面板里手动检查才会给出错误。
- 发现某个插件有新版本时，只下载这个插件自己的 APK，交给 `PluginManager.installerManager.installPlugin(..., forceOverwrite = true)` 覆盖安装。安装完成后提示重启，重启后加载新版本；不会下载宿主大包。插件未安装时也会显示为可安装。
- 宿主更新仍需要下载宿主 APK：写到 `files/updates`，用 `FileProvider` 交给系统安装器，宿主清单声明了 `REQUEST_INSTALL_PACKAGES`。下载后校验包名、`versionCode` 和 SHA-256。
- 插件更新/手动安装会写 `files/plugin-updates.json`（`PluginUpdateStore`）。同一宿主版本下，启动时的内置插件同步会跳过这些插件，避免被 assets 里的旧版本盖回去；宿主升级后自动交还给内置插件。
- Release 附件上传由 `tools/prepare_release.py` 和 `tools/publish_release.mjs` 完成，App 不保存任何 GitHub token。

## 构建与发布

```bash
./gradlew :app:assembleDebug
```

插件用 `aar2apk` 打成 APK 后由宿主在运行时用 `DexClassLoader` 装载，只出 debug 包。

发布 GitHub Release 时同时上传宿主和每个插件：

```bash
# 1) 上调改动过的插件版本（见上一节），然后构建
./gradlew :app:assembleDebug

# 2) 整理发布目录：宿主 APK + 每个插件 APK + plugin-updates.json
python3 tools/prepare_release.py --tag v0.2.3

# 3) 创建/更新 Release 并上传全部附件（同名旧附件会先删掉再传）
GITHUB_TOKEN=... node tools/publish_release.mjs --staging dist/release/v0.2.3
```

发布前先提交代码并给当前提交打 tag（例如 `git tag v0.2.3 && git push origin main --tags`），保证 Release 的 tag 和附件来自同一个提交。`publish_release.mjs` 也可以用 `--body-file release-notes.md` 指定 Release 正文；不指定时会自动生成包含全部插件附件的说明。发布目录里必须同时有宿主、全部插件的 APK 和 `plugin-updates.json`，脚本会在上传前逐个核对大小与 SHA-256。
