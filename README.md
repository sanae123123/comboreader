# ComboReader

基于 [ComboLite](https://github.com/lnzz123/ComboLite) 插件化架构的 Android 阅读器：宿主进程里只有插件装载和共享 API，界面、语音、阅读器全部是插件。

## 结构

| 模块 | 作用 |
| --- | --- |
| `:app` | 宿主。**不含任何界面代码**，负责装插件、装配共享类 |
| `:ui-api` | 共享 UI 契约：`PageScaffold`、`PageTopBar`、`ScreenProvider`、`ReaderProvider` |
| `:tts-api` | 共享语音契约：`TtsEngine`、`TtsEngineRegistry`、`TtsConfigStore` |
| `:book-api` | 书库与解析契约：`BookFormatParser` / `BookFormatRegistry`、`BookContent` 门面、`ReaderStyle`、内置 `NanoHTTPD` 服务 |
| `:patch-api` | 插件 mixin 注册、运行时 mixin 引擎、插件间补丁与宿主自重启接口 |
| `:capability-api` | 插件能力声明、依赖解析与按序加载 |
| `:mixin-api` | 插件 mixin 注解（`@Mixin` / `@Inject` / `@Overwrite`） |
| `:plugins:main-ui` | 主页 / 书架 / 收藏 / 设置四栏 + 书籍详情 |
| `:plugins:format-parser` | 内置格式解析器：一个插件同时负责 epub 和 txt 的元数据、章节、正文 HTML、资源读取 |
| `:plugins:reader` | 阅读器：WebView 渲染，分页逻辑在页面脚本里 |
| `:plugins:system-tts`、`:plugins:qwen-tp` | 语音引擎插件 |
| `:plugins:patch-manager` | 插件补丁管理：最先加载，支持插件间 mixin 与宿主补丁 |
| `:plugins:debug` | 调试：运行时动态 mixin 测试插件，默认停用；启用后提供调试面板 |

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

宿主在启动、安装或手动启动插件时通过 `PluginCapabilityManager`（`:capability-api`）读取声明、解析依赖，再按「提供者先于消费者」的顺序逐个调用 `PluginManager.launchPlugin`。缺少硬依赖的插件不会加载，原因写入日志并显示在插件管理页；停止唯一提供者前也会检查是否还有已加载的硬依赖方。

内置插件（debug assets）只在**没安装**或 **assets 里的 APK 与已安装 APK 的 SHA-256 不同**时覆盖安装；内容相同直接跳过，也不会改动用户设置的启用 / 停用状态。插件加载仍然每次冷启动做一遍（进程内实例不跨进程存活）。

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

Kotlin 通过 `BookFormatRegistry` 找到对应格式的解析器插件（内置 `format-parser` 同时负责 epub / txt），生成一份自包含 HTML（样式内联、图片走 `http://127.0.0.1:端口/book/{id}/res?p=...`），用内置 HTTP 服务以随机端口喂给 WebView —— 网页只管渲染、滚动、缩放，一个字都不解析。

新增格式只需要写一个实现 `BookFormatParser` 的插件并注册进 `BookFormatRegistry`，`formats` 可以一次声明多个扩展名；书籍导入的元数据、章节列表、正文 HTML 和图片资源都会自动走这个解析器，宿主和阅读器不用改。

分页：每章一页，章与章之间不拼接。文本与 HTML 边界各留一段按屏幕百分比计算的空白（`ReaderStyle.topBlankVh` / `endBlankVh`），页面脚本检测到「滚到的是 HTML 的边，而不是文字的边」时通过 `YGBridge.edge(±1)` 通知 Kotlin 换章；往回翻落在该章末尾，往后翻落在第一个有效内容（文字块或插图）的顶部。

## 设置

分类拆成二级页：**朗读**（引擎音色、密钥、试听）、**插件管理**（逐个插件启动／停止，带依赖警告）、**安装插件**、**关于**。

## 构建

```bash
./gradlew :app:assembleDebug
```

插件用 `aar2apk` 打成 APK 后由宿主在运行时用 `DexClassLoader` 装载，只出 debug 包。
