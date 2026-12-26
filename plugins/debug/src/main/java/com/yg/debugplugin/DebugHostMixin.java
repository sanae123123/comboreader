package com.yg.debugplugin;

import com.yg.mixin.Inject;
import com.yg.mixin.Mixin;

/**
 * 调试插件自带的宿主 mixin：在每个插件实例化前打一条日志。
 * 用来验证插件在运行时手动启用后、重启应用能真的把宿主 hook 装进去。
 */
@Mixin(target = "com.combo.core.runtime.lifecycle.PluginLifecycleManager")
public final class DebugHostMixin {

    @Inject(
            method = "instantiatePlugin",
            desc = "(Lcom/combo/core/model/LoadedPluginInfo;)Lcom/combo/core/api/IPluginEntryClass;"
    )
    public static void debugBeforeInstantiate() {
        android.util.Log.i("DebugPluginMixin", "[DEBUG MIXIN] PluginLifecycleManager.instantiatePlugin hook active");
    }
}
