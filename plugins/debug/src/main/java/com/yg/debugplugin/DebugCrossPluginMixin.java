package com.yg.debugplugin;

import com.yg.mixin.Inject;
import com.yg.mixin.Mixin;

/**
 * 调试插件自带的插件间 mixin：目标类在 system-tts 插件里。
 * 调试插件 loadPriority=500，高于 system-tts 的 0，所以冷启动时它先加载，
 * 补丁管理器可以在 system-tts 实例化前把这段 hook 织进去。
 */
@Mixin(target = "com.yg.comboreader.plugin.systemtts.PluginEntryClass")
public final class DebugCrossPluginMixin {

    @Inject(method = "onLoad", desc = "(Lcom/combo/core/model/PluginContext;)V")
    public static void debugSystemTtsOnLoad() {
        android.util.Log.i("DebugPluginMixin", "[DEBUG MIXIN] system-tts PluginEntryClass.onLoad hook active");
    }
}
