# tts-api 是宿主与插件共享的扩展点契约，插件以 compileOnly 引用，运行时由宿主提供。
-keep class com.yg.comboreader.tts.api.** { *; }