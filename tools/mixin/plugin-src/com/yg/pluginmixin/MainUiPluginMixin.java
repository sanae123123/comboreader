package com.yg.pluginmixin;

import com.yg.mixin.Inject;
import com.yg.mixin.Mixin;

/**
 * main-ui 插件随 APK 带的运行时 mixin（assets/mixin.dex）。
 * 插件 onLoad 时通过 PatchHost.ensure 注册；宿主复制到 files/mixins，下次启动时由
 * 应用启动阶段的 RuntimeMixinEngine 应用。
 */
@Mixin(target = "com.combo.core.runtime.app.BaseHostApplication")
public final class MainUiPluginMixin {

    @Inject(method = "onCreate", desc = "()V")
    public static void pluginHead() {
        System.out.println("[PLUGIN MIXIN] main-ui 通过插件注册的 mixin 已生效");
    }
}
