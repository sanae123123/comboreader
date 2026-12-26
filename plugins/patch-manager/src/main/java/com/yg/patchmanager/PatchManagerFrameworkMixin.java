package com.yg.patchmanager;

import com.combo.core.model.LoadedPluginInfo;
import com.combo.core.model.PluginInfo;
import com.yg.mixin.Inject;
import com.yg.mixin.Mixin;

/**
 * 插件补丁管理插件自带的框架管理器 mixin，直接编进插件自己的 classes.dex。
 *
 * 织入 com.combo.core.runtime.lifecycle.PluginLifecycleManager.instantiatePlugin 的头部：
 * 此时插件 ClassLoader 已经创建、入口类还没加载，补丁管理器可以先拿到 pluginId / APK
 * 路径，为后续给插件注入补丁 dex 留出时机。
 *
 * 回调通过反射调用宿主 patch-api 里的 PluginPatchHooks，避免 mixin dex 依赖 API 包。
 */
@Mixin(target = "com.combo.core.runtime.lifecycle.PluginLifecycleManager")
public final class PatchManagerFrameworkMixin {

    @Inject(
            method = "instantiatePlugin",
            desc = "(Lcom/combo/core/model/LoadedPluginInfo;)Lcom/combo/core/api/IPluginEntryClass;"
    )
    public static void patchManagerBeforeInstantiate(LoadedPluginInfo info) {
        try {
            PluginInfo plugin = info.getPluginInfo();
            Class<?> hooks = Class.forName("com.yg.comboreader.patch.api.PluginPatchHooks");
            hooks.getMethod("beforePluginInstantiate", String.class, String.class, ClassLoader.class)
                    .invoke(null, plugin.getId(), plugin.getPath(), info.getClassLoader());
        } catch (Throwable ignored) {
            // 钩子不可用不能影响框架正常加载插件。
        }
    }
}
